package com.subfay.sdk

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/**
 * Subfay Android SDK
 * Provides seamless entitlement management for Android apps
 */
object Subfay {

    private var configuration: Configuration? = null
    private var apiClient: APIClient? = null
    private var cacheManager: CacheManager? = null
    private var currentCustomer: Customer? = null

    private val _entitlementsFlow = MutableStateFlow<List<String>>(emptyList())

    /**
     * Flow of entitlements for reactive programming
     */
    val entitlementsFlow: StateFlow<List<String>> = _entitlementsFlow.asStateFlow()

    // MARK: - Configuration

    /**
     * Configure the SDK with API credentials
     * @param context Application context
     * @param apiKey Your API key from Subfay dashboard
     * @param environment The environment (PRODUCTION or SANDBOX)
     * @param options Optional configuration options
     */
    fun configure(
        context: Context,
        apiKey: String,
        environment: Environment = Environment.PRODUCTION,
        options: ConfigOptions = ConfigOptions()
    ) {
        val appContext = context.applicationContext
        val config = Configuration(apiKey, environment, options)

        configuration = config
        apiClient = APIClient(config)
        cacheManager = CacheManager(appContext, config)

        SubfayLogger.log("SDK configured for $environment", LogLevel.INFO)
    }

    // MARK: - Customer Management

    /**
     * Identify the current user
     * @param externalUserId Your app's user identifier
     * @return The identified customer
     */
    suspend fun identify(externalUserId: String): Customer {
        ensureConfigured()

        SubfayLogger.log("Identifying user: $externalUserId", LogLevel.DEBUG)

        val customer = authenticate(externalUserId)

        // Fetch entitlements after identification
        syncEntitlements()

        return customer
    }

    /**
     * Get the currently identified customer
     * @return The current customer, or null if not identified
     */
    fun getCurrentCustomer(): Customer? {
        return currentCustomer ?: cacheManager?.loadCustomer()
    }

    /**
     * The value to put into a store purchase so Google's own notifications name
     * the user: `BillingFlowParams.Builder.setObfuscatedAccountId()`. It is the
     * Subfay customer id, a UUID with no personal data.
     * @throws SubfayException.AuthenticationError if no customer is identified
     */
    fun getStoreAccountToken(): String {
        ensureConfigured()

        // Older versions cached a made-up customer id, with no token next to it.
        if (cacheManager?.loadToken() == null) {
            throw SubfayException.AuthenticationError("No customer identified. Call identify() first.")
        }
        return getCurrentCustomer()?.id
            ?: throw SubfayException.AuthenticationError("No customer identified. Call identify() first.")
    }

    /**
     * Logout the current user
     */
    fun logout() {
        currentCustomer = null
        cacheManager?.clearAll()
        _entitlementsFlow.value = emptyList()
        SubfayLogger.log("User logged out", LogLevel.INFO)
    }

    // MARK: - Entitlements

    /**
     * Get all entitlements for the current user
     * @return List of entitlement keys
     */
    suspend fun getEntitlements(): List<String> {
        ensureConfigured()

        val customer = getCurrentCustomer()
            ?: throw SubfayException.AuthenticationError("No customer identified. Call identify() first.")

        // Try cache first
        val cached = cacheManager?.loadEntitlements()
        if (cached != null && cacheManager?.isCacheExpired() == false) {
            SubfayLogger.log("Entitlements loaded from cache", LogLevel.DEBUG)
            return cached
        }

        // Fetch from server
        return fetchEntitlementsFromServer(customer)
    }

    /**
     * Check if user has a specific entitlement
     * @param key The entitlement key to check
     * @return True if user has the entitlement
     */
    suspend fun hasEntitlement(key: String): Boolean {
        val entitlements = getEntitlements()
        return entitlements.contains(key)
    }

    /**
     * Manually sync entitlements from server
     * @return Updated entitlements
     */
    suspend fun syncEntitlements(): List<String> {
        ensureConfigured()

        val customer = getCurrentCustomer()
            ?: throw SubfayException.AuthenticationError("No customer identified")

        return fetchEntitlementsFromServer(customer)
    }

    // MARK: - Private Methods

    private fun ensureConfigured() {
        if (configuration == null) {
            throw SubfayException.InvalidConfiguration(
                "SDK not configured. Call Subfay.configure() first."
            )
        }
    }

    private suspend fun authenticate(externalUserId: String): Customer {
        val client = apiClient
            ?: throw SubfayException.InvalidConfiguration("API client not initialized")
        val cache = cacheManager
            ?: throw SubfayException.InvalidConfiguration("Cache not initialized")

        val (customer, token) = client.identify(externalUserId, cache.deviceId())

        // Another user's entitlements must not leak into this one.
        if (getCurrentCustomer()?.externalId != externalUserId) {
            cache.clearAll()
            _entitlementsFlow.value = emptyList()
        }

        currentCustomer = customer
        cache.saveSession(customer, token)
        return customer
    }

    /** Runs with the cached token; identifies again if it is missing or rejected (it expires). */
    private suspend fun requestEntitlements(client: APIClient, customer: Customer): List<String> {
        val cache = cacheManager
            ?: throw SubfayException.InvalidConfiguration("Cache not initialized")

        cache.loadToken()?.let { token ->
            try {
                return client.fetchEntitlements(token, cache.deviceId())
            } catch (e: SubfayException.ServerError) {
                if (e.statusCode != 401) throw e
            }
        }

        authenticate(customer.externalId)
        val token = cache.loadToken()
            ?: throw SubfayException.AuthenticationError("No customer identified")
        return client.fetchEntitlements(token, cache.deviceId())
    }

    private suspend fun fetchEntitlementsFromServer(customer: Customer): List<String> {
        val client = apiClient
            ?: throw SubfayException.InvalidConfiguration("API client not initialized")

        SubfayLogger.log("Fetching entitlements from server", LogLevel.DEBUG)

        val entitlements = requestEntitlements(client, customer)

        // Update cache
        cacheManager?.saveEntitlements(entitlements)

        // Notify observers
        _entitlementsFlow.value = entitlements

        SubfayLogger.log("Entitlements updated: $entitlements", LogLevel.INFO)

        return entitlements
    }
}

// MARK: - Models

data class Customer(
    val id: String,
    val externalId: String,
    val email: String?,
    val displayName: String?
)

data class Configuration(
    val apiKey: String,
    val environment: Environment,
    val options: ConfigOptions
)

data class ConfigOptions(
    val cacheExpiration: Long = 3600_000L, // 1 hour in milliseconds
    val automaticSync: Boolean = true,
    val logLevel: LogLevel = LogLevel.INFO,
    val timeout: Long = 30_000L, // 30 seconds
    val baseURL: String? = null
)

enum class Environment(val baseURL: String) {
    PRODUCTION("https://api.subfay.com"),
    // Same host: the backend reads the environment from the key (pk_test_ / pk_live_).
    SANDBOX("https://api.subfay.com")
}

enum class LogLevel(val value: Int) {
    VERBOSE(0),
    DEBUG(1),
    INFO(2),
    WARNING(3),
    ERROR(4),
    NONE(5)
}

// MARK: - Exceptions

sealed class SubfayException(message: String) : Exception(message) {
    class NetworkError(message: String) : SubfayException(message)
    class AuthenticationError(message: String) : SubfayException(message)
    class InvalidConfiguration(message: String) : SubfayException(message)
    class ServerError(val statusCode: Int, message: String) : SubfayException(message)
    class CacheError(message: String) : SubfayException(message)
}

// MARK: - API Client

internal class APIClient(private val configuration: Configuration) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(configuration.options.timeout, TimeUnit.MILLISECONDS)
        .readTimeout(configuration.options.timeout, TimeUnit.MILLISECONDS)
        .writeTimeout(configuration.options.timeout, TimeUnit.MILLISECONDS)
        .build()

    /** Returns the backend's customer and the token that authorises their requests. */
    suspend fun identify(externalUserId: String, deviceId: String): Pair<Customer, String> {
        val body = JSONObject()
            .put("externalId", externalUserId)
            .put("deviceId", deviceId)
            .toString()
            .toRequestBody("application/json".toMediaType())

        val data = send(request("/customers/identify", deviceId).post(body)).getJSONObject("data")

        val customer = Customer(
            id = data.getString("customerId"),
            externalId = externalUserId,
            email = null,
            displayName = null
        )
        return customer to data.getString("token")
    }

    suspend fun fetchEntitlements(token: String, deviceId: String): List<String> {
        val entitlements = send(
            request("/customers/me/entitlements", deviceId).addHeader("Authorization", "Bearer $token")
        ).getJSONArray("data")

        return List(entitlements.length()) { entitlements.getJSONObject(it) }
            .filter { it.getBoolean("isActive") }
            .map { it.getString("key") }
            .distinct()
    }

    private fun request(path: String, deviceId: String): Request.Builder {
        val baseURL = configuration.options.baseURL ?: configuration.environment.baseURL
        return Request.Builder()
            .url(baseURL + path)
            .addHeader("X-API-Key", configuration.apiKey)
            .addHeader("X-Device-Id", deviceId)
            .addHeader("User-Agent", "Subfay/Android/1.0.0")
    }

    private suspend fun send(builder: Request.Builder): JSONObject =
        withContext(Dispatchers.IO) {
            val request = builder.build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: "Unknown error"
                throw SubfayException.ServerError(response.code, errorBody)
            }

            val responseBody = response.body?.string()
                ?: throw SubfayException.NetworkError("Empty response body")

            JSONObject(responseBody)
        }
}

// MARK: - Cache Manager

internal class CacheManager(
    context: Context,
    private val configuration: Configuration
) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        "subfay_cache",
        Context.MODE_PRIVATE
    )

    companion object {
        private const val KEY_CUSTOMER = "subfay_customer"
        private const val KEY_TOKEN = "subfay_token"
        private const val KEY_DEVICE_ID = "subfay_device_id"
        private const val KEY_ENTITLEMENTS = "subfay_entitlements"
        private const val KEY_LAST_SYNC = "subfay_last_sync"
    }

    fun saveSession(customer: Customer, token: String) {
        val json = JSONObject().apply {
            put("id", customer.id)
            put("externalId", customer.externalId)
            put("email", customer.email)
            put("displayName", customer.displayName)
        }
        prefs.edit()
            .putString(KEY_CUSTOMER, json.toString())
            .putString(KEY_TOKEN, token)
            .apply()
    }

    fun loadToken(): String? = prefs.getString(KEY_TOKEN, null)

    /** The backend binds the token to a device, so this id outlives logout. */
    @Synchronized
    fun deviceId(): String =
        prefs.getString(KEY_DEVICE_ID, null)
            ?: java.util.UUID.randomUUID().toString().also {
                prefs.edit().putString(KEY_DEVICE_ID, it).apply()
            }

    fun loadCustomer(): Customer? {
        val json = prefs.getString(KEY_CUSTOMER, null) ?: return null
        val obj = JSONObject(json)
        return Customer(
            id = obj.getString("id"),
            externalId = obj.getString("externalId"),
            email = obj.optString("email").takeIf { it.isNotEmpty() },
            displayName = obj.optString("displayName").takeIf { it.isNotEmpty() }
        )
    }

    fun saveEntitlements(entitlements: List<String>) {
        val jsonArray = org.json.JSONArray(entitlements)
        prefs.edit()
            .putString(KEY_ENTITLEMENTS, jsonArray.toString())
            .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
            .apply()
    }

    fun loadEntitlements(): List<String>? {
        val json = prefs.getString(KEY_ENTITLEMENTS, null) ?: return null
        val array = org.json.JSONArray(json)
        return List(array.length()) { index -> array.getString(index) }
    }

    fun isCacheExpired(): Boolean {
        val lastSync = prefs.getLong(KEY_LAST_SYNC, 0)
        if (lastSync == 0L) return true

        val elapsed = System.currentTimeMillis() - lastSync
        return elapsed > configuration.options.cacheExpiration
    }

    fun clearAll() {
        prefs.edit()
            .remove(KEY_CUSTOMER)
            .remove(KEY_TOKEN)
            .remove(KEY_ENTITLEMENTS)
            .remove(KEY_LAST_SYNC)
            .apply()
    }
}

// MARK: - Logger

internal object SubfayLogger {
    private var logLevel = LogLevel.INFO

    fun setLogLevel(level: LogLevel) {
        logLevel = level
    }

    fun log(message: String, level: LogLevel) {
        if (level.value < logLevel.value) return

        val prefix = when (level) {
            LogLevel.VERBOSE -> "💬"
            LogLevel.DEBUG -> "🔍"
            LogLevel.INFO -> "ℹ️"
            LogLevel.WARNING -> "⚠️"
            LogLevel.ERROR -> "❌"
            LogLevel.NONE -> return
        }

        println("$prefix [Subfay] $message")
    }
}

// MARK: - Jetpack Compose Helpers

/**
 * Composable function to get entitlements state
 * Usage: val entitlements by rememberEntitlements()
 */
@androidx.compose.runtime.Composable
fun rememberEntitlements(): androidx.compose.runtime.State<List<String>> {
    return Subfay.entitlementsFlow.collectAsState()
}

/**
 * Composable function to check if user has entitlement
 * Usage: val hasPremium by rememberHasEntitlement("premium_access")
 */
@androidx.compose.runtime.Composable
fun rememberHasEntitlement(key: String): androidx.compose.runtime.State<Boolean> {
    val entitlements by rememberEntitlements()
    return androidx.compose.runtime.derivedStateOf {
        entitlements.contains(key)
    }
}
