package com.subfay.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaywallStateTest {
    private fun plan(id: String, grade: Int, product: String, badge: String? = null) =
        OfferingPlan(id, id.replaceFirstChar { it.uppercase() }, "subscription", grade, grade, badge,
            products = listOf(OfferingPlanProduct(product, type = "subscription")))

    private fun offering(config: String?, current: String? = null, currentGrade: Int = 0) = CurrentOffering(
        current?.let { CurrentPlanInfo(it, null, null, currentGrade) },
        listOf(plan("basic", 1, "basic_m"), plan("pro", 2, "pro_m", "Popular"), plan("max", 3, "max_m")),
        PaywallInfo("comparison", config))

    private val prices = mapOf(
        "basic_m" to StoreProduct("basic_m", "Basic", "", "$1.99", 1_990_000, "USD", true),
        "pro_m" to StoreProduct("pro_m", "Pro", "", "$4.99", 4_990_000, "USD", true))

    private val links = """"footer":{"termsUrl":"https://example.com/terms","privacyUrl":"https://example.com/privacy"}"""

    @Test fun highlightedPlanStartsSelected() {
        val s = PaywallState(offering("""{"version":1,"content":{"highlightPlanIdentifier":"pro",$links}}"""), prices)
        assertEquals("pro", s.selectedPlan?.identifier)
        assertEquals("Popular", s.badge(s.plans[1]))
        assertTrue(s.canPurchase)
        assertEquals("Continue", s.ctaLabel)
        assertEquals("$4.99", s.price(s.plans[1]))
    }

    @Test fun currentPlanCannotBeBought() {
        val s = PaywallState(offering("""{"version":1,"content":{$links}}""", current = "basic", currentGrade = 1), prices)
        assertEquals("pro", s.selectedPlan?.identifier)
        assertEquals(PlanStatus.CURRENT, s.status(s.plans[0]))
        assertEquals(PlanStatus.UPGRADE, s.status(s.plans[1]))
        assertFalse(s.select(s.plans[0]))
        assertEquals("Upgrade", s.ctaLabel)
        assertEquals("pro", s.selecting(s.plans[0]).selectedPlan?.identifier)
    }

    @Test fun noStorePriceMeansNoPurchase() {
        val s = PaywallState(offering("""{"version":1,"content":{$links}}"""), prices).selecting(offering(null).plans[2])
        assertEquals("max", s.selectedPlan?.identifier)
        assertNull(s.price(s.plans[2]))
        assertFalse(s.canPurchase)
    }

    @Test fun legalLinks() {
        assertTrue(PaywallState(offering("""{"version":1,"content":{"showFooter":false}}""")).isMissingLegalLinks)
        val unsafe = PaywallState(offering("""{"version":1,"content":{"footer":{"termsUrl":"javascript:alert(1)","privacyUrl":"https://example.com/p"}}}"""))
        assertNull(unsafe.termsUrl)
        assertTrue(unsafe.isMissingLegalLinks)
        val ok = PaywallState(offering("""{"version":1,"content":{"showFooter":false,$links}}"""))
        assertEquals("https://example.com/terms", ok.termsUrl)
        assertFalse(ok.isMissingLegalLinks)
    }

    @Test fun newerOrBrokenConfigFallsBack() {
        assertNull(PaywallConfig.parse("""{"version":2}"""))
        assertNull(PaywallConfig.parse("not json"))
        assertNull(PaywallConfig.parse(""))
        assertFalse(PaywallState(offering("""{"version":2}""")).hasPaywall)
    }

    @Test fun unknownFieldsAreIgnored() {
        val c = PaywallConfig.parse(
            """{"version":1,"template":"features","future":{"x":1},"theme":{"primaryColor":"#FF0000","cornerRadius":"bad"},"content":{"title":"Go Pro","features":[{"text":"No ads"}],"planOverrides":5}}""")!!
        assertEquals("features", c.template)
        assertEquals("#FF0000", c.theme.primaryColor)
        assertEquals(12.0, c.theme.cornerRadius, 0.0)
        assertEquals("Go Pro", c.content.title)
        assertEquals("No ads", c.content.features.single().text)
    }
}
