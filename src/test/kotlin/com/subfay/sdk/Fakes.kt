package com.subfay.sdk

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI

/** A fake Subfay server: routes answer with a status and JSON; every request is recorded. */
class FakeServer : HttpTransport {
    data class Recorded(val method: String, val path: String, val query: String?, val headers: Map<String, String>, val body: JSONObject?)

    private val routes = HashMap<String, (Recorded) -> HttpResponse>()
    val requests = mutableListOf<Recorded>()
    @Volatile var offline = false

    fun on(method: String, path: String, handler: (Recorded) -> HttpResponse) {
        synchronized(this) { routes["$method $path"] = handler }
    }

    fun on(method: String, path: String, status: Int = 200, data: Any?) =
        on(method, path) { ok(data, status) }

    fun calls(method: String, path: String) = synchronized(this) { requests.filter { it.method == method && it.path == path } }

    override suspend fun send(request: HttpRequest): HttpResponse {
        if (offline) throw IOException("offline")
        val uri = URI(request.url)
        val recorded = Recorded(request.method, uri.rawPath, uri.rawQuery, request.headers, request.body?.let(::JSONObject))
        val handler = synchronized(this) {
            requests += recorded
            routes["${recorded.method} ${recorded.path}"]
        }
        return handler?.invoke(recorded) ?: fail(404, "No route for ${recorded.method} ${recorded.path}")
    }

    fun standard(customerId: String = "6f1c1e1a-1111-4b8e-9a51-0e6c3bfa0001", entitlements: JSONArray = JSONArray()) {
        on("POST", "/customers/identify") { r ->
            val external = r.body?.optString("externalId") ?: ""
            ok(JSONObject()
                .put("customerId", customerId)
                .put("externalId", external)
                .put("token", "token-$external")
                .put("isNewCustomer", false)
                .put("expiresAt", "2099-01-01T00:00:00Z"))
        }
        on("GET", "/customers/me/entitlements", data = entitlements)
    }

    companion object {
        fun ok(data: Any?, status: Int = 200) =
            HttpResponse(status, JSONObject().put("success", status < 400).put("data", data ?: JSONObject.NULL).toString())

        fun fail(status: Int, error: String, code: String? = null, headers: Map<String, String> = emptyMap()) =
            HttpResponse(status, JSONObject().put("success", false).put("error", error).apply { code?.let { put("errorCode", it) } }.toString(), headers)
    }
}

class FakeBilling : BillingBridge {
    var productList = listOf<StoreProduct>()
    var outcome: StorePurchaseOutcome = StorePurchaseOutcome.Cancelled
    var owned = listOf<StoreTransaction>()
    val purchases = mutableListOf<Pair<String, String?>>()
    val replacements = mutableListOf<StoreReplacement?>()
    val finished = mutableListOf<Pair<String, Boolean>>()
    var listener: ((StoreTransaction) -> Unit)? = null

    override suspend fun products(ids: List<String>) = productList.filter { it.id in ids }

    override suspend fun purchase(
        activity: Any,
        productId: String,
        accountId: String?,
        replacing: StoreReplacement?,
    ): StorePurchaseOutcome {
        purchases += productId to accountId
        replacements += replacing
        return outcome
    }

    override suspend fun ownedPurchases() = owned

    override suspend fun finish(transaction: StoreTransaction, consume: Boolean) {
        synchronized(finished) { finished += transaction.purchaseToken to consume }
    }

    override fun setUpdateListener(listener: ((StoreTransaction) -> Unit)?) {
        this.listener = listener
    }
}

fun tx(product: String, token: String, acknowledged: Boolean = false, pending: Boolean = false, subscription: Boolean = false) =
    StoreTransaction(product, token, "com.example.app", null, acknowledged, pending, subscription)

fun sub(product: String) = StoreProduct(product, product, "", "€4.99", 4_990_000, "EUR", isSubscription = true)

internal fun client(
    server: FakeServer,
    billing: BillingBridge? = FakeBilling(),
    storage: SubfayStorage = MemoryStorage(),
    options: ConfigOptions = ConfigOptions(logLevel = LogLevel.NONE),
    flow: MutableStateFlow<List<String>> = MutableStateFlow(emptyList()),
): SubfayClient {
    SubfayLogger.level = LogLevel.NONE
    return SubfayClient("pk_live_test", Environment.PRODUCTION, options, storage, server, billing, flow).also { it.start() }
}
