package com.subfay.sdk

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.util.Date

/** The identified user. [id] is Subfay's customer id, [externalId] your app user id. */
data class Customer(
    val id: String,
    val externalId: String,
    val isNewCustomer: Boolean = false,
    val email: String? = null,
    val displayName: String? = null,
)

data class CustomerProfile(
    val id: String,
    val externalId: String,
    val email: String?,
    val phone: String?,
    val displayName: String?,
    val country: String?,
    val locale: String?,
    val firstSeenAt: Date?,
    val lastSeenAt: Date?,
    val isActive: Boolean?,
)

/** Fields to change on the customer; null leaves a field as it is. */
data class CustomerUpdate(
    val email: String? = null,
    val phone: String? = null,
    val country: String? = null,
    val locale: String? = null,
    val displayName: String? = null,
)

/** An entitlement. [expiresAt] null means it does not expire. */
data class EntitlementInfo(
    val key: String,
    val isActive: Boolean = true,
    val expiresAt: Date? = null,
    val source: String? = null,
)

/** Subfay's verdict on a purchase, after asking Google. */
data class ValidatePurchaseResult(
    val isValid: Boolean,
    val activeEntitlements: List<EntitlementInfo> = emptyList(),
    val errorMessage: String? = null,
)

/** What came of [Subfay.purchase]. */
sealed class PurchaseResult {
    /** Subfay's server confirmed it; entitlements are already refreshed. */
    data class Purchased(val result: ValidatePurchaseResult) : PurchaseResult()
    /** The user closed the Play sheet. */
    object Cancelled : PurchaseResult()
    /** Paid later (cash, bank transfer). It is validated when it completes. */
    object Pending : PurchaseResult()
    /** The server refused it, e.g. Google does not know the token. Nothing was unlocked. */
    data class Rejected(val result: ValidatePurchaseResult) : PurchaseResult()
}

data class RestoreResult(val items: List<Item>, val entitlements: List<String>) {
    val validCount: Int get() = items.count { it.result?.isValid == true }

    data class Item(
        val transactionId: String,
        val productId: String,
        val result: ValidatePurchaseResult?,
        val error: SubfayException?,
    )
}

data class ConsumableBalance(val productId: String, val balance: Long, val updatedAt: Date?)

data class CurrentOffering(
    val currentPlan: CurrentPlanInfo?,
    val plans: List<OfferingPlan>,
    val paywall: PaywallInfo?,
) {
    val storeProductIds: List<String>
        get() = plans.flatMap { p -> p.products.map { it.storeProductId } }.filter { it.isNotEmpty() }.distinct()
}

data class OfferingPlan(
    val identifier: String,
    val displayName: String,
    val planType: String = "",
    val grade: Int = 0,
    val position: Int = 0,
    val promoBadge: String? = null,
    val promoDescription: String? = null,
    val originalDisplayPrice: String? = null,
    val promoEndDate: Date? = null,
    val products: List<OfferingPlanProduct> = emptyList(),
) {
    val storeProductId: String? get() = products.firstOrNull()?.storeProductId
}

data class OfferingPlanProduct(
    val storeProductId: String,
    val name: String = "",
    val description: String? = null,
    /** "subscription", "consumable" or "non_consumable". */
    val type: String = "subscription",
)

data class CurrentPlanInfo(val identifier: String, val displayName: String?, val planType: String?, val grade: Int)

data class PaywallInfo(val template: String?, val config: String?) {
    val parsedConfig: PaywallConfig? get() = PaywallConfig.parse(config)
}

/** A Google Play product with the user's localized price. */
data class StoreProduct(
    val id: String,
    val title: String,
    val description: String,
    /** Formatted by Google Play, e.g. "₺99,99". The recurring price for a subscription. */
    val displayPrice: String,
    val priceMicros: Long,
    val currencyCode: String?,
    val isSubscription: Boolean,
) {
    val price: BigDecimal get() = BigDecimal.valueOf(priceMicros, 6)
}

// MARK: - JSON

internal fun JSONObject.str(name: String): String? =
    if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotEmpty() } else null

internal fun JSONObject.int(name: String, default: Int = 0): Int =
    if (has(name) && !isNull(name)) optInt(name, default) else default

internal fun JSONObject.bool(name: String): Boolean? =
    if (has(name) && !isNull(name)) opt(name).let { it as? Boolean ?: it.toString().toBooleanStrictOrNull() } else null

internal inline fun <T> JSONArray?.mapObjects(transform: (JSONObject) -> T?): List<T> {
    if (this == null) return emptyList()
    val result = ArrayList<T>(length())
    for (i in 0 until length()) {
        val item = optJSONObject(i) ?: continue
        transform(item)?.let(result::add)
    }
    return result
}

internal object Parse {
    fun entitlement(o: JSONObject): EntitlementInfo? {
        val key = o.str("key") ?: return null
        return EntitlementInfo(
            key = key,
            isActive = o.bool("isActive") ?: true,
            expiresAt = SubfayDates.parse(o.str("expiresAt") ?: o.str("activeUntil")),
            source = o.str("source"))
    }

    fun validate(o: JSONObject?): ValidatePurchaseResult {
        if (o == null) return ValidatePurchaseResult(false, errorMessage = "Empty response.")
        return ValidatePurchaseResult(
            isValid = o.bool("isValid") ?: false,
            activeEntitlements = o.optJSONArray("activeEntitlements").mapObjects(::entitlement),
            errorMessage = o.str("errorMessage"))
    }

    fun profile(o: JSONObject) = CustomerProfile(
        id = o.str("id") ?: "",
        externalId = o.str("externalId") ?: "",
        email = o.str("email"),
        phone = o.str("phone"),
        displayName = o.str("displayName"),
        country = o.str("country"),
        locale = o.str("locale"),
        firstSeenAt = SubfayDates.parse(o.str("firstSeenAt")),
        lastSeenAt = SubfayDates.parse(o.str("lastSeenAt")),
        isActive = o.bool("isActive"))

    fun balance(o: JSONObject): ConsumableBalance? {
        val id = o.str("productId") ?: return null
        return ConsumableBalance(id, o.optLong("balance", 0), SubfayDates.parse(o.str("updatedAt")))
    }

    fun offering(o: JSONObject): CurrentOffering {
        val current = o.optJSONObject("currentPlan")?.let { c ->
            c.str("identifier")?.let { CurrentPlanInfo(it, c.str("displayName"), c.str("planType"), c.int("grade")) }
        }
        val plans = o.optJSONArray("plans").mapObjects { p ->
            val identifier = p.str("identifier") ?: return@mapObjects null
            OfferingPlan(
                identifier = identifier,
                displayName = p.str("displayName") ?: identifier,
                planType = p.str("planType") ?: "",
                grade = p.int("grade"),
                position = p.int("position"),
                promoBadge = p.str("promoBadge"),
                promoDescription = p.str("promoDescription"),
                originalDisplayPrice = p.str("originalDisplayPrice"),
                promoEndDate = SubfayDates.parse(p.str("promoEndDate")),
                products = p.optJSONArray("products").mapObjects { pr ->
                    pr.str("storeProductId")?.let {
                        OfferingPlanProduct(it, pr.str("name") ?: "", pr.str("description"), pr.str("type") ?: "subscription")
                    }
                })
        }
        val paywall = o.optJSONObject("paywall")?.let { w ->
            val config = when (val raw = w.opt("config")) {
                is JSONObject -> raw.toString()
                is String -> raw
                else -> null
            }
            PaywallInfo(w.str("template"), config)
        }
        return CurrentOffering(current, plans, paywall)
    }
}
