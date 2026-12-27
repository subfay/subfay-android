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
    /** True for a subscription, false for a one-time product. */
    val isSubscription: Boolean = false,
) {
    /** What `POST /iap/validate` takes for Android: package|product|token. */
    val transactionId: String get() = "$packageName|$productId|$purchaseToken"
}

/**
 * How Google Play moves the user from the subscription they hold onto the new
 * one. Mirrors Play's `SubscriptionUpdateParams.ReplacementMode`.
 */
enum class ReplacementMode {
    /** Switches now; the unused time of the old plan is credited as time on the new one. No extra charge today. */
    WITH_TIME_PRORATION,
    /** Switches now and charges the price difference for the rest of the period (upgrades only). */
    CHARGE_PRORATED_PRICE,
    /** Switches now and charges the full price of the new plan; the unused time is credited. */
    CHARGE_FULL_PRICE,
    /** Switches now; the new price applies from the next renewal. */
    WITHOUT_PRORATION,
    /** Keeps the old plan until it renews, then switches. */
    DEFERRED,
}

/**
 * What a purchase does with a subscription the user already holds.
 *
 * On Google Play, buying another subscription does not end the one the user
 * has: without a replacement both run and both are charged. Upgrades and
 * downgrades therefore have to name the subscription they replace.
 */
sealed class PlanChange {
    /**
     * The default. When the user holds exactly one other subscription in this
     * app, it is replaced with [mode]; with none, the purchase is a new
     * subscription; with several, the purchase stops and asks for [Replace] or
     * [None]. Apps that sell independent subscriptions side by side pass [None].
     */
    data class Automatic(val mode: ReplacementMode = ReplacementMode.WITH_TIME_PRORATION) : PlanChange()

    /** Buys alongside whatever the user already holds. */
    object None : PlanChange()

    /** Replaces the subscription to [oldProductId]. */
    data class Replace(
        val oldProductId: String,
        val mode: ReplacementMode = ReplacementMode.WITH_TIME_PRORATION,
    ) : PlanChange()
}

/** The subscription a purchase replaces, by its purchase token. */
data class StoreReplacement(val oldPurchaseToken: String, val mode: ReplacementMode)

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
     * notifications name the app user. [replacing] is the subscription this
     * purchase upgrades or downgrades from, so Play ends it instead of running
     * both.
     */
    suspend fun purchase(
        activity: Any,
        productId: String,
        accountId: String?,
        replacing: StoreReplacement? = null,
    ): StorePurchaseOutcome

    /** Purchases Google Play holds for this account: active subscriptions and owned products. */
    suspend fun ownedPurchases(): List<StoreTransaction>

    /** Acknowledges a purchase, or consumes it so it can be bought again. */
    suspend fun finish(transaction: StoreTransaction, consume: Boolean)

    /** Called for purchases that complete outside [purchase]: pending ones paid later, renewals bought elsewhere. */
    fun setUpdateListener(listener: ((StoreTransaction) -> Unit)?)
}
