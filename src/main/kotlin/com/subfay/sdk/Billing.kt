package com.subfay.sdk

/**
 * A Google Play purchase, as Subfay needs it. The server looks it up with
 * Google by [purchaseToken]; nothing else on the device is trusted.
 */
data class StoreTransaction(
    val productId: String,
    val purchaseToken: String,
    val packageName: String,
    val orderId: String? = null,
    val isAcknowledged: Boolean = false,
    val isPending: Boolean = false,
) {
    /** What `POST /iap/validate` takes for Android: package|product|token. */
    val transactionId: String get() = "$packageName|$productId|$purchaseToken"
}

sealed class StorePurchaseOutcome {
    data class Success(val transaction: StoreTransaction) : StorePurchaseOutcome()
    object Cancelled : StorePurchaseOutcome()
    data class Pending(val transaction: StoreTransaction?) : StorePurchaseOutcome()
    /** Play says the user already owns it; the SDK validates that purchase instead. */
    object AlreadyOwned : StorePurchaseOutcome()
}

/** The Google Play side of the SDK. [PlayBillingBridge] is the real one; tests replace it. */
interface BillingBridge {
    suspend fun products(ids: List<String>): List<StoreProduct>

    /**
     * Shows the Play purchase sheet. [activity] is the Android Activity.
     * [accountId] goes into the purchase as obfuscatedAccountId, so Google's
     * notifications name the app user.
     */
    suspend fun purchase(activity: Any, productId: String, accountId: String?): StorePurchaseOutcome

    /** Purchases Google Play holds for this account: active subscriptions and owned products. */
    suspend fun ownedPurchases(): List<StoreTransaction>

    /** Acknowledges a purchase, or consumes it so it can be bought again. */
    suspend fun finish(transaction: StoreTransaction, consume: Boolean)

    /** Called for purchases that complete outside [purchase]: pending ones paid later, renewals bought elsewhere. */
    fun setUpdateListener(listener: ((StoreTransaction) -> Unit)?)
}
