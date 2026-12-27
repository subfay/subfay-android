package com.subfay.sdk

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google Play Billing 7. Subscriptions are bought on their base plan (or the
 * first offer when there is no base-plan offer); one-time products as is.
 */
class PlayBillingBridge(context: Context) : BillingBridge, PurchasesUpdatedListener {
    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()
    private val connecting = Mutex()
    private val details = ConcurrentHashMap<String, ProductDetails>()
    private val lock = Any()
    private var pending: Pair<String, CompletableDeferred<StorePurchaseOutcome>>? = null
    @Volatile private var listener: ((StoreTransaction) -> Unit)? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun setUpdateListener(listener: ((StoreTransaction) -> Unit)?) {
        this.listener = listener
        if (listener != null) {
            // Connecting early lets Play deliver purchases that completed while the app was closed.
            scope.launch { runCatching { ready() } }
        }
    }

    private suspend fun ready(): BillingClient = connecting.withLock {
        if (client.isReady) return client
        suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (!done.compareAndSet(false, true)) return
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) cont.resume(client)
                    else cont.resumeWithException(storeError("Google Play Billing is unavailable", result))
                }

                override fun onBillingServiceDisconnected() {
                    if (done.compareAndSet(false, true)) {
                        cont.resumeWithException(SubfayException.StoreError("Google Play Billing disconnected."))
                    }
                }
            })
        }
    }

    override suspend fun products(ids: List<String>): List<StoreProduct> {
        val wanted = ids.filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return emptyList()
        val billing = ready()
        val found = query(billing, wanted, BillingClient.ProductType.SUBS) +
            query(billing, wanted.filter { id -> details[id] == null }, BillingClient.ProductType.INAPP)
        found.forEach { details[it.productId] = it }
        return found.mapNotNull(::map)
    }

    private suspend fun query(billing: BillingClient, ids: List<String>, type: String): List<ProductDetails> {
        if (ids.isEmpty()) return emptyList()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(ids.map { QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(type).build() })
            .build()
        return suspendCancellableCoroutine { cont ->
            billing.queryProductDetailsAsync(params) { result, list ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) cont.resume(list)
                else cont.resumeWithException(storeError("Could not load Google Play products", result))
            }
        }
    }

    override suspend fun purchase(
        activity: Any,
        productId: String,
        accountId: String?,
        replacing: StoreReplacement?,
    ): StorePurchaseOutcome {
        val host = activity as? Activity ?: throw SubfayException.InvalidConfiguration("purchase needs an Activity.")
        val billing = ready()
        val product = details[productId] ?: run {
            products(listOf(productId))
            details[productId]
        } ?: throw SubfayException.StoreError(
            "Google Play has no product '$productId'. Check the product id and that it is active in Play Console.")

        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
        if (product.productType == BillingClient.ProductType.SUBS) {
            val offer = offer(product) ?: throw SubfayException.StoreError("Subscription '$productId' has no active base plan.")
            productParams.setOfferToken(offer.offerToken)
        }
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(productParams.build()))
        accountId?.let { flow.setObfuscatedAccountId(it) }
        if (replacing != null && product.productType == BillingClient.ProductType.SUBS) {
            // Without this Play starts a second subscription next to the old one
            // and charges both. With it Play ends the old one and links the new
            // purchase to it (linkedPurchaseToken), which is how Subfay's server
            // keeps the same customer and moves the entitlement.
            flow.setSubscriptionUpdateParams(
                BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                    .setOldPurchaseToken(replacing.oldPurchaseToken)
                    .setSubscriptionReplacementMode(playMode(replacing.mode))
                    .build())
        }

        val deferred = CompletableDeferred<StorePurchaseOutcome>()
        synchronized(lock) { pending = productId to deferred }
        val result = withContext(Dispatchers.Main) { billing.launchBillingFlow(host, flow.build()) }
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {}
            BillingClient.BillingResponseCode.USER_CANCELED -> complete(StorePurchaseOutcome.Cancelled)
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> complete(StorePurchaseOutcome.AlreadyOwned)
            else -> {
                synchronized(lock) { pending = null }
                throw storeError("The purchase could not start", result)
            }
        }
        return deferred.await()
    }

    private fun playMode(mode: ReplacementMode): Int = when (mode) {
        ReplacementMode.WITH_TIME_PRORATION -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION
        ReplacementMode.CHARGE_PRORATED_PRICE -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_PRORATED_PRICE
        ReplacementMode.CHARGE_FULL_PRICE -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE
        ReplacementMode.WITHOUT_PRORATION -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITHOUT_PRORATION
        ReplacementMode.DEFERRED -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.DEFERRED
    }

    private fun complete(outcome: StorePurchaseOutcome) {
        val waiting = synchronized(lock) { pending.also { pending = null } }
        waiting?.second?.complete(outcome)
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val waitingFor = synchronized(lock) { pending?.first }
                var answered = false
                purchases.orEmpty().forEach { purchase ->
                    if (purchase.purchaseState == Purchase.PurchaseState.UNSPECIFIED_STATE) return@forEach
                    val transaction = map(purchase)
                    if (!answered && waitingFor != null && purchase.products.contains(waitingFor)) {
                        answered = true
                        complete(if (transaction.isPending) StorePurchaseOutcome.Pending(transaction) else StorePurchaseOutcome.Success(transaction))
                    } else if (!transaction.isPending) {
                        listener?.invoke(transaction)
                    }
                }
                if (!answered && waitingFor != null) complete(StorePurchaseOutcome.Cancelled)
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> complete(StorePurchaseOutcome.Cancelled)
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> complete(StorePurchaseOutcome.AlreadyOwned)
            else -> {
                val waiting = synchronized(lock) { pending.also { pending = null } }
                waiting?.second?.completeExceptionally(storeError("The purchase failed", result))
            }
        }
    }

    override suspend fun ownedPurchases(): List<StoreTransaction> {
        val billing = ready()
        return queryPurchases(billing, BillingClient.ProductType.SUBS) + queryPurchases(billing, BillingClient.ProductType.INAPP)
    }

    private suspend fun queryPurchases(billing: BillingClient, type: String): List<StoreTransaction> =
        suspendCancellableCoroutine { cont ->
            billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { result, list ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    cont.resume(list.filter { it.purchaseState != Purchase.PurchaseState.UNSPECIFIED_STATE }
                        .map { map(it, isSubscription = type == BillingClient.ProductType.SUBS) })
                } else {
                    cont.resumeWithException(storeError("Could not read Google Play purchases", result))
                }
            }
        }

    override suspend fun finish(transaction: StoreTransaction, consume: Boolean) {
        val billing = ready()
        val result: BillingResult = suspendCancellableCoroutine { cont ->
            if (consume) {
                billing.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(transaction.purchaseToken).build()) { r, _ -> cont.resume(r) }
            } else {
                billing.acknowledgePurchase(
                    AcknowledgePurchaseParams.newBuilder().setPurchaseToken(transaction.purchaseToken).build()) { r -> cont.resume(r) }
            }
        }
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            throw storeError(if (consume) "Could not consume the purchase" else "Could not acknowledge the purchase", result)
        }
    }

    private fun offer(product: ProductDetails): ProductDetails.SubscriptionOfferDetails? {
        val offers = product.subscriptionOfferDetails.orEmpty()
        return offers.firstOrNull { it.offerId == null } ?: offers.firstOrNull()
    }

    private fun map(product: ProductDetails): StoreProduct? {
        return if (product.productType == BillingClient.ProductType.SUBS) {
            // The recurring price: what the user pays after any trial or intro phase.
            val phase = offer(product)?.pricingPhases?.pricingPhaseList?.lastOrNull() ?: return null
            StoreProduct(product.productId, product.name, product.description, phase.formattedPrice,
                phase.priceAmountMicros, phase.priceCurrencyCode, isSubscription = true)
        } else {
            val one = product.oneTimePurchaseOfferDetails ?: return null
            StoreProduct(product.productId, product.name, product.description, one.formattedPrice,
                one.priceAmountMicros, one.priceCurrencyCode, isSubscription = false)
        }
    }

    private fun map(purchase: Purchase, isSubscription: Boolean = false) = StoreTransaction(
        productId = purchase.products.firstOrNull() ?: "",
        purchaseToken = purchase.purchaseToken,
        packageName = purchase.packageName,
        orderId = purchase.orderId,
        isAcknowledged = purchase.isAcknowledged,
        isPending = purchase.purchaseState == Purchase.PurchaseState.PENDING,
        isSubscription = isSubscription)

    private fun storeError(what: String, result: BillingResult) =
        SubfayException.StoreError("$what (code ${result.responseCode}): ${result.debugMessage}", result.responseCode)
}
