package com.subfay.sdk

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Subfay SDK: customers, entitlements, Google Play purchases, restore,
 * offerings with the dashboard paywall, and consumable balances.
 *
 * The SDK runs the purchase itself with Google Play Billing. Your app passes
 * the API key and the plan the user picked; Subfay's server asks Google
 * whether the purchase is real and decides what it unlocks. Nothing the app
 * or the device says about a purchase is trusted.
 *
 * ```kotlin
 * Subfay.configure(this, "pk_live_…")
 * Subfay.identify(user.id)
 * val result = Subfay.purchase(activity, plan)
 * ```
 */
object Subfay {
    /** The SDK version, also sent in the User-Agent. */
    const val VERSION: String = SDK_VERSION

    private val _entitlements = MutableStateFlow<List<String>>(emptyList())

    /** The active entitlement keys. Starts with the last known set, before the network answers. */
    val entitlementsFlow: StateFlow<List<String>> = _entitlements.asStateFlow()

    @Volatile private var client: SubfayClient? = null

    private fun requireClient(): SubfayClient = client ?: throw SubfayException.NotConfigured()

    // MARK: - Lifecycle

    /**
     * Configures the SDK. Call once in `Application.onCreate`. Restores the
     * previous session, so paid content shows at once, and connects to Google
     * Play to pick up purchases that completed while the app was closed.
     *
     * @param apiKey the publishable key (`pk_live_…` or `pk_test_…`). A secret
     *   `sk_` key is refused: anyone can read it out of an app.
     * @param environment must match the key.
     * @throws SubfayException.InvalidConfiguration for a wrong key.
     */
    @JvmStatic
    @JvmOverloads
    fun configure(
        context: Context,
        apiKey: String,
        environment: Environment = Environment.PRODUCTION,
        options: ConfigOptions = ConfigOptions(),
    ) {
        val app = context.applicationContext
        SubfayLogger.sink = { level, message ->
            when (level) {
                LogLevel.ERROR -> Log.e("Subfay", message)
                LogLevel.WARNING -> Log.w("Subfay", message)
                LogLevel.INFO -> Log.i("Subfay", message)
                else -> Log.d("Subfay", message)
            }
        }
        configure(
            apiKey, environment, options,
            storage = SharedPreferencesStorage(app),
            transport = OkHttpTransport(options.timeoutMillis),
            billing = if (options.handlesStoreTransactions) PlayBillingBridge(app) else null)
    }

    /** Configures the SDK with a custom storage, HTTP layer or store. For tests. */
    fun configure(
        apiKey: String,
        environment: Environment,
        options: ConfigOptions,
        storage: SubfayStorage,
        transport: HttpTransport,
        billing: BillingBridge?,
    ) {
        KeyCheck.validate(apiKey, environment)
        SubfayLogger.level = options.logLevel
        val next = SubfayClient(apiKey, environment, options, storage, transport, billing, _entitlements)
        val previous = client
        client = next
        previous?.shutdown()
        next.start()
    }

    @JvmStatic val isConfigured: Boolean get() = client != null

    /** Clears the customer and cached entitlements. The SDK stays configured. */
    @JvmStatic fun logout() { client?.logout() }

    // MARK: - Customer

    /**
     * Identifies the user with your own user id and fetches their
     * entitlements. Safe to call on every launch: the same id is always the
     * same customer. Purchases are recorded under this id.
     */
    suspend fun identify(appUserId: String): Customer = requireClient().identify(appUserId)

    /** The identified user, or null before [identify]. */
    @JvmStatic fun getCurrentCustomer(): Customer? = client?.currentCustomer

    suspend fun getCustomerProfile(refresh: Boolean = false): CustomerProfile = requireClient().customerProfile(refresh)

    suspend fun updateCustomer(update: CustomerUpdate): CustomerProfile = requireClient().updateCustomer(update)

    /**
     * The value put into every purchase as obfuscatedAccountId, so Google's
     * notifications name the right user: your user id when it is at most 64
     * characters and not an email address, otherwise Subfay's customer id.
     */
    @JvmStatic val accountId: String? get() = client?.accountId

    // MARK: - Entitlements

    /** Active entitlement keys, refreshed first when older than `staleAfterMillis`. Empty before [identify]. */
    suspend fun getEntitlements(): List<String> = requireClient().entitlementKeys()

    suspend fun getEntitlementDetails(): List<EntitlementInfo> = requireClient().entitlementDetails()

    suspend fun hasEntitlement(key: String): Boolean = getEntitlements().contains(key)

    /**
     * Fetches entitlements now. Offline, the cached ones are kept and
     * [isStale] is set instead of throwing: a user who paid keeps access.
     */
    suspend fun syncEntitlements(): List<String> = requireClient().syncEntitlements()

    /** Refreshes when the cache is older than `staleAfterMillis`. Call it in `onResume`. Never throws. */
    suspend fun refreshIfStale() { client?.refreshIfStale() }

    /** True when the entitlements on hand were not confirmed by the server this session. */
    @JvmStatic val isStale: Boolean get() = client?.isStale ?: false

    // MARK: - Purchases

    /**
     * Buys a plan from the current offering: shows the Google Play sheet, has
     * Subfay's server confirm the purchase with Google, then acknowledges it
     * (or consumes a consumable) and refreshes entitlements.
     *
     * [planChange] says what happens to a subscription the user already holds.
     * By default the user's only other subscription is replaced (an upgrade or
     * downgrade), so Play does not charge for both. See [PlanChange].
     */
    suspend fun purchase(
        activity: Activity,
        plan: OfferingPlan,
        planChange: PlanChange = PlanChange.Automatic(),
    ): PurchaseResult {
        val product = plan.products.firstOrNull()?.takeIf { it.storeProductId.isNotEmpty() }
            ?: throw SubfayException.ValidationError("Plan '${plan.identifier}' has no store product.")
        val consumable = product.type.contains("consum", ignoreCase = true) && !product.type.contains("non", ignoreCase = true)
        return requireClient().purchase(activity, product.storeProductId, consumable, planChange)
    }

    /** Buys a Google Play product by id. See [purchase]. */
    suspend fun purchase(
        activity: Activity,
        productId: String,
        planChange: PlanChange = PlanChange.Automatic(),
    ): PurchaseResult = requireClient().purchase(activity, productId, null, planChange)

    /** Restores purchases: has the server check every purchase Google Play holds for this account. */
    suspend fun restorePurchases(): RestoreResult = requireClient().restore()

    /**
     * Validates a purchase your own billing code took. Only needed with
     * `handlesStoreTransactions = false`. [transactionId] is
     * "packageName|productId|purchaseToken".
     */
    suspend fun validatePurchase(transactionId: String): ValidatePurchaseResult = requireClient().validateExternal(transactionId)

    // MARK: - Offerings & paywall

    /** The current offering: plans, the user's plan and the paywall design. Null when none is current. */
    suspend fun getCurrentOffering(): CurrentOffering? = requireClient().currentOffering()

    /** Google Play products by id, with the user's localized prices. */
    suspend fun storeProducts(ids: List<String>): Map<String, StoreProduct> = requireClient().storeProducts(ids)

    /** The current offering with Google Play prices, ready to draw. */
    suspend fun getPaywall(): PaywallState {
        val c = requireClient()
        val offering = c.currentOffering()
        val prices = offering?.let { runCatching { c.storeProducts(it.storeProductIds) }.getOrNull() } ?: emptyMap()
        return PaywallState(offering, prices)
    }

    // MARK: - Balances

    /** Consumable balances (coins, credits). Never cached. */
    suspend fun getBalances(): List<ConsumableBalance> = requireClient().balances()

    /** One product's balance; 0 when there is none. */
    suspend fun getBalance(productId: String): Long = requireClient().balance(productId)

    /**
     * Spends from a balance and returns the new balance. [idempotencyKey]
     * names the action (e.g. "unlock-level-12") so a retry is not charged twice.
     */
    suspend fun consume(productId: String, amount: Long, idempotencyKey: String, reason: String? = null): Long =
        requireClient().consume(productId, amount, idempotencyKey, reason)
}

// MARK: - Compose helpers

/** The active entitlement keys as Compose state. */
@Composable
fun rememberEntitlements(): State<List<String>> = Subfay.entitlementsFlow.collectAsState()

/** Whether [key] is active, as Compose state. */
@Composable
fun rememberHasEntitlement(key: String): State<Boolean> {
    val keys = rememberEntitlements()
    return remember(key) { derivedStateOf { keys.value.contains(key) } }
}
