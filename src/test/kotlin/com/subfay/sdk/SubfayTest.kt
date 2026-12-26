package com.subfay.sdk

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

private const val CUSTOMER_ID = "3f2504e0-4f89-41d3-9a0c-0305e82c3301"

class SubfayTest {
    private val prefs = FakePrefs()
    private val server = MockWebServer()
    private var identifyCount = 0

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/customers/identify" -> {
                    identifyCount++
                    json("""{"customerId":"$CUSTOMER_ID","externalId":"user_1","token":"tok_$identifyCount"}""")
                }
                "/customers/me/entitlements" ->
                    if (request.getHeader("Authorization") == "Bearer tok_$identifyCount") {
                        json("""[{"key":"pro","isActive":true},{"key":"pro","isActive":true},{"key":"old","isActive":false}]""")
                    } else {
                        MockResponse().setResponseCode(401)
                    }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        configure()
        Subfay.logout()
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun identifyUsesTheBackendCustomerId() = runBlocking {
        val customer = Subfay.identify("user_1")

        assertEquals(CUSTOMER_ID, customer.id)
        assertEquals(CUSTOMER_ID, Subfay.getStoreAccountToken())
        assertEquals(listOf("pro"), Subfay.getEntitlements())

        val identify = server.takeRequest()
        val body = JSONObject(identify.body.readUtf8())
        assertEquals("user_1", body.getString("externalId"))
        assertEquals(identify.getHeader("X-Device-Id"), body.getString("deviceId"))
        assertEquals("pk_test_x", identify.getHeader("X-API-Key"))
        assertEquals(identify.getHeader("X-Device-Id"), server.takeRequest().getHeader("X-Device-Id"))
    }

    @Test
    fun identifiesAgainWhenTheTokenIsRejected() = runBlocking {
        Subfay.identify("user_1")
        prefs.edit().putString("subfay_token", "expired").apply()

        assertEquals(listOf("pro"), Subfay.syncEntitlements())
        assertEquals(2, identifyCount)
    }

    @Test
    fun tokenNeedsAnIdentifiedCustomer() = runBlocking {
        assertThrows(SubfayException.AuthenticationError::class.java) { Subfay.getStoreAccountToken() }

        Subfay.identify("user_1")
        Subfay.logout()
        assertThrows(SubfayException.AuthenticationError::class.java) { Subfay.getStoreAccountToken() }
        Unit
    }

    @Test
    fun neverReturnsTheMadeUpIdCachedByOlderVersions() = runBlocking {
        prefs.edit().putString("subfay_customer", """{"id":"made-up","externalId":"user_1"}""").apply()
        assertThrows(SubfayException.AuthenticationError::class.java) { Subfay.getStoreAccountToken() }

        Subfay.syncEntitlements()
        assertEquals(CUSTOMER_ID, Subfay.getStoreAccountToken())
    }

    private fun json(data: String) = MockResponse().setBody("""{"success":true,"data":$data}""")

    private fun configure() = Subfay.configure(
        context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        },
        apiKey = "pk_test_x",
        environment = Environment.SANDBOX,
        options = ConfigOptions(baseURL = server.url("/").toString().trimEnd('/'))
    )
}

private class FakePrefs : SharedPreferences, SharedPreferences.Editor {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll() = values
    override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
    override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String, defValue: Int) = defValue
    override fun getFloat(key: String, defValue: Float) = defValue
    override fun getBoolean(key: String, defValue: Boolean) = defValue
    override fun contains(key: String) = key in values
    override fun edit() = this
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun putString(key: String, value: String?) = apply { values[key] = value }
    override fun putLong(key: String, value: Long) = apply { values[key] = value }
    override fun putStringSet(key: String, value: MutableSet<String>?) = apply { values[key] = value }
    override fun putInt(key: String, value: Int) = apply { values[key] = value }
    override fun putFloat(key: String, value: Float) = apply { values[key] = value }
    override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
    override fun remove(key: String) = apply { values.remove(key) }
    override fun clear() = apply { values.clear() }
    override fun commit() = true
    override fun apply() = Unit
}
