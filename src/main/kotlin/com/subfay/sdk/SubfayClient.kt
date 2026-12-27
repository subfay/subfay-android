package com.subfay.sdk

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Date
import java.util.UUID

internal const val SDK_VERSION = "2.0.0"

/** All of the SDK's work, free of Android types so it can be tested on the JVM. */
internal class SubfayClient(
    apiKey: String,
    val environment: Environment,
    val options: ConfigOptions,
    private val storage: SubfayStorage,
    transport: HttpTransport,
    val billing: BillingBridge?,
    private val entitlements: MutableStateFlow<List<String>>,
) {
    private companion object {
        const val SESSION_KEY = "subfay_session_v2"
        const val DEVICE_ID_KEY = "subfay_device_id"
        val LEGACY_KEYS = listOf("subfay_customer", "subfay_entitlements", "subfay_last_sync")
    }

    val api = ApiClient(apiKey.trim(), options.baseURL ?: environment.baseURL, transport)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var identity: Customer? = null
    private var tokenExpiresAt: Date? = null
    private var profile: CustomerProfile? = null
    private var details: List<EntitlementInfo> = emptyList()
    private var syncedAt: Long = 0
    private var stale = false
    private val purchasing = HashSet<String>()
    private val consumables = HashSet<String>(options.consumableProductIds)
    private var authTask: Pair<String, Deferred<Customer>>? = null

    val currentCustomer: Customer? get() = synchronized(lock) { identity }
    val isStale: Boolean get() = synchronized(lock) { stale }

    fun start() {
        api.deviceId = loadOrCreateDeviceId()
        restoreSession()
        SubfayLogger.log("SDK $SDK_VERSION configured for $environment", LogLevel.INFO)
        billing?.setUpdateListener { transaction -> scope.launch { handleBackground(transaction) } }
    }

    fun shutdown() {
        billing?.setUpdateListener(null)
        scope.cancel()
    }

    /**
     * What goes into a purchase as obfuscatedAccountId: your user id when it
     * fits Google's rules (64 characters, nothing that looks like an email),
     * otherwise Subfay's customer id. The server matches either.
     */
    val accountId: String?
        get() {
            val c = currentCustomer ?: return null
            return if (c.externalId.length <= 64 && !c.externalId.contains('@')) c.externalId else c.id
        }

    // MARK: Customer

    suspend fun identify(appUserId: String): Customer {
        val id = appUserId.trim()
        if (id.isEmpty()) throw SubfayException.ValidationError("A user id is required.")
        SubfayLogger.log("Identifying user $id", LogLevel.DEBUG)

        val sameUser = currentCustomer?.externalId == id
        val customer = authenticate(id)
        if (!sameUser) {
            // Another user's entitlements must not leak into this one.
            synchronized(lock) {
                details = emptyList()
                syncedAt = 0
                profile = null
            }
            entitlements.value = emptyList()
        }
        syncEntitlements()

        // Purchases made while nobody was identified, or whose validation failed.
        billing?.let { store ->
            scope.launch {
                val open = try { store.ownedPurchases() } catch (e: Exception) { emptyList() }
                open.filter { !it.isAcknowledged && !it.isPending }.forEach { handleBackground(it) }
            }
        }
        return customer
    }

    fun logout() {
        synchronized(lock) {
            identity = null
            tokenExpiresAt = null
            profile = null
            details = emptyList()
            syncedAt = 0
            stale = false
        }
        api.token = null
        storage.remove(SESSION_KEY)
        entitlements.value = emptyList()
        SubfayLogger.log("User logged out", LogLevel.INFO)
    }

    suspend fun customerProfile(refresh: Boolean): CustomerProfile {
        requireIdentity()
        if (!refresh) synchronized(lock) { profile }?.let { return it }
        val o = customerCall { api.obj("GET", "/customers/me", customer = true) }
            ?: throw SubfayException.ServerError(200, "Empty profile.")
        return Parse.profile(o).also { synchronized(lock) { profile = it } }
    }

    suspend fun updateCustomer(update: CustomerUpdate): CustomerProfile {
        requireIdentity()
        val body = JSONObject()
        update.email?.let { body.put("email", it) }
        update.phone?.let { body.put("phone", it) }
        update.country?.let { body.put("country", it) }
        update.locale?.let { body.put("locale", it) }
        update.displayName?.let { body.put("displayName", it) }
        val o = customerCall { api.obj("PATCH", "/customers/me", body, customer = true) }
            ?: throw SubfayException.ServerError(200, "Empty profile.")
        return Parse.profile(o).also { synchronized(lock) { profile = it } }
    }

    // MARK: Entitlements

    suspend fun entitlementKeys(): List<String> {
        refreshIfStale()
        return synchronized(lock) { details.map { it.key } }
    }

    suspend fun entitlementDetails(): List<EntitlementInfo> {
        refreshIfStale()
        return synchronized(lock) { details }
    }

    suspend fun syncEntitlements(): List<String> {
        requireIdentity()
        return try {
            val items = customerCall { api.array("GET", "/customers/me/entitlements", customer = true) }
                .mapObjects(Parse::entitlement)
            val active = keepFurthestExpiry(items.filter { it.isActive && it.key.isNotEmpty() })
            synchronized(lock) {
                details = active
                syncedAt = System.currentTimeMillis()
                stale = false
            }
            entitlements.value = active.map { it.key }
            persist()
            active.map { it.key }
        } catch (e: SubfayException) {
            if (!e.isTransient) throw e
            SubfayLogger.log("Entitlement refresh failed, keeping cache: ${e.message}", LogLevel.WARNING)
            synchronized(lock) {
                stale = true
                details.map { it.key }
            }
        }
    }

    suspend fun refreshIfStale() {
        val due = synchronized(lock) {
            identity != null && System.currentTimeMillis() - syncedAt >= options.staleAfterMillis
        }
        if (due) try { syncEntitlements() } catch (e: SubfayException) { }
    }

    // MARK: Purchases

    suspend fun purchase(
        activity: Any,
        productId: String,
        consumable: Boolean?,
        planChange: PlanChange = PlanChange.Automatic(),
    ): PurchaseResult {
        val id = productId.trim()
        val store = billing ?: throw SubfayException.InvalidConfiguration(
            "Purchases are off (handlesStoreTransactions is false). Validate with validatePurchase.")
        val customer = currentCustomer ?: throw SubfayException.NotIdentified()
        if (consumable == true) synchronized(lock) { consumables.add(id) }
        val started = synchronized(lock) { purchasing.add(id) }
        if (!started) throw SubfayException.PurchaseInProgress()
        try {
            SubfayLogger.log("Purchasing $id", LogLevel.DEBUG)
            val replacing = if (consumable == true) null else replacementFor(store, id, planChange)
            val transaction = when (val outcome = store.purchase(activity, id, accountId, replacing)) {
                is StorePurchaseOutcome.Cancelled -> return PurchaseResult.Cancelled
                is StorePurchaseOutcome.Pending -> return PurchaseResult.Pending
                is StorePurchaseOutcome.Success -> outcome.transaction
                is StorePurchaseOutcome.AlreadyOwned ->
                    store.ownedPurchases().firstOrNull { it.productId == id && !it.isPending }
                        ?: throw SubfayException.StoreError("Google Play says this product is already owned, but no purchase was found. Try Restore.")
            }
            val verdict = validate(transaction.transactionId, customer.externalId)
            if (!verdict.isValid) {
                SubfayLogger.log("Server rejected ${transaction.productId}: ${verdict.errorMessage}", LogLevel.WARNING)
                return PurchaseResult.Rejected(verdict)
            }
            finish(store, transaction)
            syncAfterPurchase()
            return PurchaseResult.Purchased(verdict)
        } finally {
            synchronized(lock) { purchasing.remove(id) }
        }
    }

    /**
     * The subscription this purchase replaces on Google Play. Play does not end
     * a subscription when another one is bought, so an upgrade or downgrade
     * without this left the user paying for both.
     */
    private suspend fun replacementFor(store: BillingBridge, productId: String, planChange: PlanChange): StoreReplacement? {
        if (planChange is PlanChange.None) return null
        val others = store.ownedPurchases()
            .filter { it.isSubscription && !it.isPending && it.productId != productId }
            .distinctBy { it.purchaseToken }

        return when (planChange) {
            is PlanChange.Replace -> {
                val old = others.firstOrNull { it.productId == planChange.oldProductId.trim() }
                    ?: throw SubfayException.StoreError(
                        "There is no active Google Play subscription to '${planChange.oldProductId}' to replace.")
                StoreReplacement(old.purchaseToken, planChange.mode)
            }
            is PlanChange.Automatic -> {
                // Only a subscription can replace a subscription.
                val isSubscription = store.products(listOf(productId)).firstOrNull()?.isSubscription == true
                when {
                    !isSubscription || others.isEmpty() -> null
                    others.size == 1 -> StoreReplacement(others.single().purchaseToken, planChange.mode)
                    else -> throw SubfayException.InvalidConfiguration(
                        "The user holds several subscriptions (${others.joinToString { it.productId }}). " +
                            "Pass PlanChange.Replace(oldProductId) to say which one '$productId' replaces, " +
                            "or PlanChange.None to buy it alongside them.")
                }
            }
            PlanChange.None -> null
        }
    }

    suspend fun restore(): RestoreResult {
        val store = billing ?: throw SubfayException.InvalidConfiguration("Purchases are off; restore needs Google Play Billing.")
        val customer = currentCustomer ?: throw SubfayException.NotIdentified()
        val items = ArrayList<RestoreResult.Item>()
        val seen = HashSet<String>()
        for (transaction in store.ownedPurchases()) {
            if (transaction.isPending || !seen.add(transaction.purchaseToken)) continue
            try {
                val verdict = validate(transaction.transactionId, customer.externalId)
                if (verdict.isValid) finish(store, transaction)
                items += RestoreResult.Item(transaction.transactionId, transaction.productId, verdict, null)
            } catch (e: SubfayException) {
                if (e is SubfayException.AuthenticationError) throw e
                items += RestoreResult.Item(transaction.transactionId, transaction.productId, null, e)
            }
        }
        syncAfterPurchase()
        return RestoreResult(items, synchronized(lock) { details.map { it.key } })
    }

    suspend fun validateExternal(transactionId: String): ValidatePurchaseResult {
        val customer = currentCustomer ?: throw SubfayException.NotIdentified()
        val verdict = validate(transactionId, customer.externalId)
        if (verdict.isValid) syncAfterPurchase()
        return verdict
    }

    /**
     * A purchase that arrived outside [purchase]: validate, then acknowledge.
     * Left alone when nobody is identified or the server cannot be reached; it
     * is tried again after the next identify. Google refunds a purchase that
     * stays unacknowledged for three days, so the server acknowledges too.
     */
    suspend fun handleBackground(transaction: StoreTransaction) {
        val customer = currentCustomer ?: return
        val store = billing ?: return
        if (transaction.isPending) return
        if (synchronized(lock) { purchasing.contains(transaction.productId) }) return
        try {
            val verdict = validate(transaction.transactionId, customer.externalId)
            if (verdict.isValid) {
                finish(store, transaction)
                syncAfterPurchase()
            }
        } catch (e: Exception) {
            SubfayLogger.log("Could not validate ${transaction.productId} yet: ${e.message}", LogLevel.WARNING)
        }
    }

    private suspend fun finish(store: BillingBridge, transaction: StoreTransaction) {
        val consume = synchronized(lock) { consumables.contains(transaction.productId) }
        if (transaction.isAcknowledged && !consume) return
        try {
            store.finish(transaction, consume)
        } catch (e: Exception) {
            // The server acknowledges too; a failure here costs nothing.
            SubfayLogger.log("Could not finish ${transaction.productId}: ${e.message}", LogLevel.WARNING)
        }
    }

    private suspend fun validate(transactionId: String, appUserId: String): ValidatePurchaseResult {
        val body = JSONObject()
            .put("platform", "android")
            .put("transactionId", transactionId)
            .put("appUserId", appUserId)
        return Parse.validate(api.obj("POST", "/iap/validate", body, customer = false))
    }

    private suspend fun syncAfterPurchase() {
        if (currentCustomer == null) return
        try {
            syncEntitlements()
        } catch (e: SubfayException) {
            synchronized(lock) { stale = true }
        }
    }

    // MARK: Offerings

    suspend fun currentOffering(): CurrentOffering? {
        var path = "/offerings/current"
        currentCustomer?.id?.let { id ->
            if (runCatching { UUID.fromString(id) }.isSuccess) path += "?customerId=$id"
        }
        val offering = try {
            api.obj("GET", path, customer = false)?.let(Parse::offering)
        } catch (e: SubfayException.NotFound) {
            null
        }
        offering?.plans?.forEach { plan ->
            plan.products.filter { it.type.contains("consum", ignoreCase = true) && !it.type.contains("non", ignoreCase = true) }
                .forEach { synchronized(lock) { consumables.add(it.storeProductId) } }
        }
        return offering
    }

    suspend fun storeProducts(ids: List<String>): Map<String, StoreProduct> {
        val store = billing ?: return emptyMap()
        return store.products(ids).associateBy { it.id }
    }

    // MARK: Balances

    suspend fun balances(): List<ConsumableBalance> {
        requireIdentity()
        return customerCall { api.array("GET", "/customers/me/balances", customer = true) }.mapObjects(Parse::balance)
    }

    suspend fun balance(productId: String): Long {
        requireIdentity()
        val path = "/customers/me/balances/${escape(productId)}"
        return customerCall { api.obj("GET", path, customer = true) }?.optLong("balance", 0) ?: 0
    }

    suspend fun consume(productId: String, amount: Long, idempotencyKey: String, reason: String?): Long {
        requireIdentity()
        if (productId.isBlank()) throw SubfayException.ValidationError("A product id is required.")
        if (amount <= 0) throw SubfayException.ValidationError("Amount must be positive.")
        if (idempotencyKey.isBlank()) throw SubfayException.ValidationError("An idempotency key is required.")
        val body = JSONObject().put("amount", amount).put("idempotencyKey", idempotencyKey)
        reason?.let { body.put("reason", it) }
        val path = "/customers/me/balances/${escape(productId)}/consume"
        return customerCall { api.obj("POST", path, body, customer = true) }?.optLong("newBalance", 0) ?: 0
    }

    // MARK: Internals

    private suspend fun authenticate(externalId: String): Customer {
        // Calls arriving together share one identify request.
        val task = synchronized(lock) {
            authTask?.takeIf { it.first == externalId }?.second ?: scope.async {
                val body = JSONObject().put("externalId", externalId)
                api.deviceId?.let { body.put("deviceId", it) }
                val o = api.obj("POST", "/customers/identify", body, customer = false)
                val token = o?.str("token") ?: throw SubfayException.ServerError(200, "The identify response had no token.")
                o.str("deviceWarning")?.let { SubfayLogger.log("Device warning: $it", LogLevel.WARNING) }
                val customer = Customer(
                    id = o.str("customerId") ?: "",
                    externalId = o.str("externalId") ?: externalId,
                    isNewCustomer = o.bool("isNewCustomer") ?: false)
                api.token = token
                synchronized(lock) {
                    identity = customer
                    tokenExpiresAt = SubfayDates.parse(o.str("expiresAt"))
                }
                persist()
                customer
            }.also { authTask = externalId to it }
        }
        try {
            return task.await()
        } finally {
            synchronized(lock) { if (authTask?.second === task) authTask = null }
        }
    }

    /**
     * Runs a call that needs the customer token. The token lasts 24 hours;
     * when it has run out, or the server rejects it, the same user is
     * identified again and the call retried once.
     */
    private suspend fun <T> customerCall(call: suspend () -> T): T {
        val (externalId, expired) = synchronized(lock) {
            identity?.externalId to (tokenExpiresAt?.let { it.time <= System.currentTimeMillis() + 60_000 } ?: false)
        }
        if (externalId != null && (expired || api.token.isNullOrEmpty())) authenticate(externalId)
        return try {
            call()
        } catch (e: SubfayException.AuthenticationError) {
            if (externalId == null) throw e
            SubfayLogger.log("Customer token rejected; identifying again", LogLevel.DEBUG)
            authenticate(externalId)
            call()
        }
    }

    private fun requireIdentity() {
        if (currentCustomer == null) throw SubfayException.NotIdentified()
    }

    private fun loadOrCreateDeviceId(): String {
        // The server binds the customer token to a device; without a stable id
        // every network change looks like a new device.
        storage.getString(DEVICE_ID_KEY)?.takeIf { it.isNotEmpty() }?.let { return it }
        return UUID.randomUUID().toString().also { storage.putString(DEVICE_ID_KEY, it) }
    }

    private fun restoreSession() {
        // 1.0 kept a customer invented on the device; it never matched the server.
        LEGACY_KEYS.forEach(storage::remove)
        val raw = storage.getString(SESSION_KEY) ?: return
        try {
            val o = JSONObject(raw)
            val token = o.str("token") ?: throw IllegalStateException("no token")
            val c = o.getJSONObject("identity")
            val customer = Customer(c.getString("id"), c.getString("externalId"))
            val saved = o.optJSONArray("entitlements").mapObjects(Parse::entitlement)
            api.token = token
            synchronized(lock) {
                identity = customer
                tokenExpiresAt = SubfayDates.parse(o.str("tokenExpiresAt"))
                details = saved
                syncedAt = o.optLong("syncedAt", 0)
                stale = true
            }
            entitlements.value = saved.map { it.key }
        } catch (e: Exception) {
            storage.remove(SESSION_KEY)
        }
    }

    private fun persist() {
        val o = synchronized(lock) {
            val customer = identity ?: return
            val token = api.token ?: return
            val items = JSONArray()
            details.forEach { e ->
                val item = JSONObject().put("key", e.key).put("isActive", e.isActive)
                e.expiresAt?.let { item.put("expiresAt", SubfayDates.format(it)) }
                e.source?.let { item.put("source", it) }
                items.put(item)
            }
            JSONObject()
                .put("token", token)
                .put("tokenExpiresAt", tokenExpiresAt?.let(SubfayDates::format) ?: JSONObject.NULL)
                .put("identity", JSONObject().put("id", customer.id).put("externalId", customer.externalId))
                .put("entitlements", items)
                .put("syncedAt", syncedAt)
        }
        storage.putString(SESSION_KEY, o.toString())
    }

    private fun escape(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/**
 * A renewal that overlaps the term it replaces arrives as two grants of one
 * key; keep the one that lasts longest (null expiry = lifetime).
 */
internal fun keepFurthestExpiry(items: List<EntitlementInfo>): List<EntitlementInfo> {
    val best = LinkedHashMap<String, EntitlementInfo>()
    for (item in items) {
        val current = best[item.key]
        if (current == null) {
            best[item.key] = item
            continue
        }
        val currentExpiry = current.expiresAt ?: continue
        if (item.expiresAt == null || item.expiresAt.after(currentExpiry)) best[item.key] = item
    }
    return best.values.toList()
}
