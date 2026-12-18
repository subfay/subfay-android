package com.subfay.sdk

import org.json.JSONObject
import java.net.URI

object PaywallTemplate {
    /** One highlighted plan, then features. */
    const val SINGLE = "single"
    /** All plans as selectable cards. */
    const val COMPARISON = "comparison"
    /** Feature list, then all plans. */
    const val FEATURES = "features"
}

data class PaywallTheme(
    val primaryColor: String = "#6366F1",
    val backgroundColor: String = "#FFFFFF",
    val textColor: String = "#0F172A",
    val mutedTextColor: String = "#64748B",
    val cornerRadius: Double = 12.0,
    /** "system" or "rounded". */
    val font: String = "system",
)

data class PaywallFeature(val icon: String = "", val text: String)

data class PaywallFooter(val termsUrl: String? = null, val privacyUrl: String? = null, val disclaimer: String? = null)

data class PaywallContent(
    val title: String = "",
    val subtitle: String = "",
    val heroImageUrl: String? = null,
    val logoUrl: String? = null,
    val features: List<PaywallFeature> = emptyList(),
    val ctaLabel: String = "Continue",
    val highlightPlanIdentifier: String? = null,
    val showRestore: Boolean = true,
    val showCloseButton: Boolean = true,
    /** Hides only the disclaimer. The legal links are always drawn. */
    val showFooter: Boolean = true,
    val showPlanStatus: Boolean = true,
    val footer: PaywallFooter = PaywallFooter(),
)

data class PaywallPlanOverride(val badge: String? = null, val subtitle: String? = null)

/** A paywall designed in the Subfay dashboard (paywall config v1). */
data class PaywallConfig(
    val version: Int = 1,
    val template: String = PaywallTemplate.COMPARISON,
    val theme: PaywallTheme = PaywallTheme(),
    val content: PaywallContent = PaywallContent(),
    val planOverrides: Map<String, PaywallPlanOverride> = emptyMap(),
) {
    companion object {
        /**
         * Parses the dashboard JSON. Null when empty, unreadable or a newer
         * version this SDK does not know, so the app shows its own screen.
         * Unknown fields and wrong types are ignored.
         */
        fun parse(json: String?): PaywallConfig? {
            if (json.isNullOrBlank()) return null
            val o = try { JSONObject(json) } catch (e: Exception) { return null }
            val version = o.optIntOrNull("version") ?: 1
            if (version > 1) return null
            val d = PaywallTheme()
            val t = o.optJSONObject("theme")
            val theme = if (t == null) d else PaywallTheme(
                primaryColor = t.optStr("primaryColor") ?: d.primaryColor,
                backgroundColor = t.optStr("backgroundColor") ?: d.backgroundColor,
                textColor = t.optStr("textColor") ?: d.textColor,
                mutedTextColor = t.optStr("mutedTextColor") ?: d.mutedTextColor,
                cornerRadius = (t.opt("cornerRadius") as? Number)?.toDouble() ?: d.cornerRadius,
                font = t.optStr("font") ?: d.font)
            val dc = PaywallContent()
            val c = o.optJSONObject("content")
            val content = if (c == null) dc else PaywallContent(
                title = c.optStr("title") ?: "",
                subtitle = c.optStr("subtitle") ?: "",
                heroImageUrl = c.optStr("heroImageUrl"),
                logoUrl = c.optStr("logoUrl"),
                features = c.optJSONArray("features").mapObjects { f ->
                    PaywallFeature(f.optStr("icon") ?: "", f.optStr("text") ?: "")
                },
                ctaLabel = c.optStr("ctaLabel") ?: dc.ctaLabel,
                highlightPlanIdentifier = c.optStr("highlightPlanIdentifier"),
                showRestore = c.optBool("showRestore") ?: true,
                showCloseButton = c.optBool("showCloseButton") ?: true,
                showFooter = c.optBool("showFooter") ?: true,
                showPlanStatus = c.optBool("showPlanStatus") ?: true,
                footer = c.optJSONObject("footer")?.let {
                    PaywallFooter(it.optStr("termsUrl"), it.optStr("privacyUrl"), it.optStr("disclaimer"))
                } ?: PaywallFooter())
            val overrides = LinkedHashMap<String, PaywallPlanOverride>()
            o.optJSONObject("planOverrides")?.let { po ->
                po.keys().forEach { key ->
                    po.optJSONObject(key)?.let { overrides[key] = PaywallPlanOverride(it.optStr("badge"), it.optStr("subtitle")) }
                }
            }
            return PaywallConfig(version, o.optStr("template") ?: PaywallTemplate.COMPARISON, theme, content, overrides)
        }

        private fun JSONObject.optStr(name: String): String? = (opt(name) as? String)
        private fun JSONObject.optBool(name: String): Boolean? = opt(name) as? Boolean
        private fun JSONObject.optIntOrNull(name: String): Int? = (opt(name) as? Number)?.toInt()
    }
}

enum class PlanStatus(val label: String) {
    NONE(""), CURRENT("Current plan"), UPGRADE("Upgrade \u2191"), DOWNGRADE("Downgrade \u2193")
}

/**
 * The paywall's behaviour without any UI: the starting selection, which plans
 * can be chosen, Current/Upgrade/Downgrade labels, badges, the button text,
 * and whether the button may be pressed. `SubfayPaywall` draws from this; use
 * it directly for your own screen that behaves the same way.
 */
class PaywallState(
    val offering: CurrentOffering?,
    /** Google Play prices by product id. */
    val prices: Map<String, StoreProduct> = emptyMap(),
    selected: String? = null,
) {
    val config: PaywallConfig? = offering?.paywall?.parsedConfig
    val plans: List<OfferingPlan> = offering?.plans ?: emptyList()
    val currentPlanIdentifier: String? = offering?.currentPlan?.identifier

    var selectedPlanIdentifier: String? = selected ?: initialSelection()
        private set

    val hasPaywall: Boolean get() = config != null
    val template: String get() = config?.template ?: PaywallTemplate.COMPARISON

    val selectedPlan: OfferingPlan?
        get() = plans.firstOrNull { it.identifier == selectedPlanIdentifier }
            ?: plans.firstOrNull { it.identifier != currentPlanIdentifier }
            ?: plans.firstOrNull()

    /** The plan the "single" template shows: the highlighted one, else the first. */
    val highlightPlan: OfferingPlan?
        get() = plans.firstOrNull { it.identifier == config?.content?.highlightPlanIdentifier } ?: plans.firstOrNull()

    private val statusEnabled: Boolean
        get() = config?.content?.showPlanStatus != false && !currentPlanIdentifier.isNullOrEmpty() && offering?.currentPlan != null

    fun status(plan: OfferingPlan): PlanStatus {
        val current = offering?.currentPlan
        if (!statusEnabled || current == null) return PlanStatus.NONE
        return when {
            plan.identifier == currentPlanIdentifier -> PlanStatus.CURRENT
            plan.grade > current.grade -> PlanStatus.UPGRADE
            plan.grade < current.grade -> PlanStatus.DOWNGRADE
            else -> PlanStatus.NONE
        }
    }

    /** The user's current plan cannot be bought again. */
    fun canSelect(plan: OfferingPlan): Boolean = status(plan) != PlanStatus.CURRENT

    fun isSelected(plan: OfferingPlan): Boolean = selectedPlanIdentifier == plan.identifier && status(plan) != PlanStatus.CURRENT

    /** Selects a plan. Returns false, changing nothing, for the current plan. */
    fun select(plan: OfferingPlan): Boolean {
        if (!canSelect(plan) || plans.none { it.identifier == plan.identifier }) return false
        selectedPlanIdentifier = plan.identifier
        return true
    }

    /** A copy with [plan] selected, for Compose state. */
    fun selecting(plan: OfferingPlan): PaywallState =
        if (canSelect(plan)) PaywallState(offering, prices, plan.identifier) else this

    fun withPrices(prices: Map<String, StoreProduct>): PaywallState = PaywallState(offering, prices, selectedPlanIdentifier)

    fun badge(plan: OfferingPlan): String? = override(plan)?.badge.nonEmpty() ?: plan.promoBadge.nonEmpty()

    fun subtitle(plan: OfferingPlan): String? = override(plan)?.subtitle.nonEmpty() ?: plan.promoDescription.nonEmpty()

    /** Google Play's localized price for the plan's first product, or null while unknown. The server never sends a price. */
    fun price(plan: OfferingPlan): String? = plan.storeProductId?.let { prices[it]?.displayPrice }

    /** "Upgrade", "Downgrade", or the designed call to action (default "Continue"). */
    val ctaLabel: String
        get() = when (selectedPlan?.let(::status)) {
            PlanStatus.UPGRADE -> "Upgrade"
            PlanStatus.DOWNGRADE -> "Downgrade"
            else -> config?.content?.ctaLabel.nonEmpty() ?: "Continue"
        }

    /**
     * The purchase button works only when a plan is chosen, it is not the
     * current plan, and Google Play gave its price: nobody should be charged
     * an amount they could not see.
     */
    val canPurchase: Boolean
        get() {
            val plan = selectedPlan ?: return false
            return canSelect(plan) && price(plan) != null
        }

    val termsUrl: String? get() = httpUrl(config?.content?.footer?.termsUrl)
    val privacyUrl: String? get() = httpUrl(config?.content?.footer?.privacyUrl)

    /** A subscription is on sale without both legal links. The paywall warns in debug builds. */
    val isMissingLegalLinks: Boolean
        get() {
            val sellsSubscription = plans.any { p -> p.products.any { it.type.equals("subscription", ignoreCase = true) } }
            return sellsSubscription && (termsUrl == null || privacyUrl == null)
        }

    private fun override(plan: OfferingPlan) = config?.planOverrides?.get(plan.identifier)

    private fun initialSelection(): String? {
        val selectable = plans.filter { it.identifier != currentPlanIdentifier }
        val highlight = config?.content?.highlightPlanIdentifier
        if (!highlight.isNullOrEmpty() && selectable.any { it.identifier == highlight }) return highlight
        return selectable.firstOrNull()?.identifier ?: plans.firstOrNull()?.identifier
    }

    companion object {
        /** Only http and https links with a host; anything else is dropped. */
        fun httpUrl(raw: String?): String? {
            val value = raw?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
            return try {
                val uri = URI(value)
                val scheme = uri.scheme?.lowercase()
                if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()) value else null
            } catch (e: Exception) {
                null
            }
        }

        private fun String?.nonEmpty(): String? = this?.takeIf { it.isNotBlank() }
    }
}
