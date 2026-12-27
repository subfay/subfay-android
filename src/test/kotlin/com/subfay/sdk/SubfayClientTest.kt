package com.subfay.sdk

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SubfayClientTest {
    private val server = FakeServer()
    private val billing = FakeBilling()

    private fun ent(key: String, active: Boolean = true, expires: String? = null) =
        JSONObject().put("key", key).put("isActive", active).apply { expires?.let { put("expiresAt", it) } }

    private fun arr(vararg items: JSONObject) = JSONArray().apply { items.forEach { put(it) } }

    @Test fun refusesSecretAndMismatchedKeys() {
        assertThrows<SubfayException.InvalidConfiguration> { KeyCheck.validate("sk_live_x", Environment.PRODUCTION) }
        assertThrows<SubfayException.InvalidConfiguration> { KeyCheck.validate("pk_test_x", Environment.PRODUCTION) }
        assertThrows<SubfayException.InvalidConfiguration> { KeyCheck.validate("pk_live_x", Environment.SANDBOX) }
        assertThrows<SubfayException.InvalidConfiguration> { KeyCheck.validate("abc", Environment.PRODUCTION) }
        KeyCheck.validate("pk_test_x", Environment.SANDBOX)
        KeyCheck.validate("pk_live_x", Environment.PRODUCTION)
    }

    @Test fun identifyUsesServerAndCustomerRoute() = runBlocking<Unit> {
        server.standard(entitlements = arr(ent("pro", expires = "2099-01-01T00:00:00.0000000Z")))
        val flow = MutableStateFlow<List<String>>(emptyList())
        val c = client(server, billing, flow = flow)

        val customer = c.identify("user-42")
        assertEquals("user-42", customer.externalId)
        assertEquals("6f1c1e1a-1111-4b8e-9a51-0e6c3bfa0001", customer.id)

        val identify = server.calls("POST", "/customers/identify").single()
        assertEquals("pk_live_test", identify.headers["X-API-Key"])
        val deviceId = identify.headers["X-Device-Id"]!!
        assertEquals(deviceId, identify.body!!.getString("deviceId"))
        assertEquals("user-42", identify.body!!.getString("externalId"))
        assertNull(identify.headers["Authorization"])

        val e = server.calls("GET", "/customers/me/entitlements").single()
        assertEquals("Bearer token-user-42", e.headers["Authorization"])
        assertEquals(deviceId, e.headers["X-Device-Id"])
        assertEquals(listOf("pro"), c.entitlementKeys())
        assertEquals(listOf("pro"), flow.value)
        assertTrue(server.requests.none { it.path.startsWith("/entitlements") })
    }

    @Test fun inactiveAndDuplicateEntitlements() = runBlocking<Unit> {
        server.standard(entitlements = arr(
            ent("pro", expires = "2030-01-01T00:00:00Z"),
            ent("pro", expires = "2031-01-01T00:00:00Z"),
            ent("old", active = false, expires = "2020-01-01T00:00:00Z"),
            ent("lifetime")))
        val c = client(server, billing)
        c.identify("u1")
        val details = c.entitlementDetails()
        assertEquals(listOf("pro", "lifetime"), details.map { it.key })
        assertEquals(SubfayDates.parse("2031-01-01T00:00:00Z"), details[0].expiresAt)
        assertNull(details[1].expiresAt)
    }

    @Test fun expiredTokenIdentifiesAgainAndRetries() = runBlocking<Unit> {
        server.standard()
        var calls = 0
        server.on("GET", "/customers/me/entitlements") {
            calls++
            if (calls == 2) FakeServer.fail(401, "expired") else FakeServer.ok(arr(ent("pro")))
        }
        val c = client(server, billing)
        c.identify("u1")
        assertEquals(listOf("pro"), c.syncEntitlements())
        assertEquals(2, server.calls("POST", "/customers/identify").size)
        assertEquals(3, calls)
    }

    @Test fun offlineKeepsCacheAndSessionSurvivesRestart() = runBlocking<Unit> {
        server.standard(entitlements = arr(ent("pro")))
        val storage = MemoryStorage()
        val first = client(server, billing, storage)
        first.identify("u1")
        val deviceId = server.requests[0].headers["X-Device-Id"]

        server.offline = true
        assertEquals(listOf("pro"), first.syncEntitlements())
        assertTrue(first.isStale)

        val flow = MutableStateFlow<List<String>>(emptyList())
        val second = client(server, billing, storage, flow = flow)
        assertEquals("u1", second.currentCustomer?.externalId)
        assertEquals(listOf("pro"), flow.value)
        assertTrue(second.isStale)

        server.offline = false
        second.syncEntitlements()
        assertEquals(deviceId, server.requests.last().headers["X-Device-Id"])
        assertEquals("Bearer token-u1", server.requests.last().headers["Authorization"])
        assertFalse(second.isStale)
    }

    @Test fun switchingUserAndLogout() = runBlocking<Unit> {
        server.standard()
        server.on("GET", "/customers/me/entitlements") { r ->
            FakeServer.ok(if (r.headers["Authorization"] == "Bearer token-a") arr(ent("pro")) else JSONArray())
        }
        val storage = MemoryStorage()
        val c = client(server, billing, storage)
        c.identify("a")
        assertEquals(listOf("pro"), c.entitlementKeys())
        c.identify("b")
        assertEquals(emptyList<String>(), c.entitlementKeys())
        c.logout()
        assertNull(c.currentCustomer)
        assertNull(storage.getString("subfay_session_v2"))
        assertNotNull(storage.getString("subfay_device_id"))
    }

    @Test fun purchaseValidatesThenAcknowledges() = runBlocking<Unit> {
        server.standard()
        var grant = false
        server.on("GET", "/customers/me/entitlements") { FakeServer.ok(if (grant) arr(ent("pro")) else JSONArray()) }
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.outcome = StorePurchaseOutcome.Success(tx("pro_monthly", "tok-1"))
        val c = client(server, billing)
        c.identify("user-42")

        grant = true
        val result = c.purchase(Any(), "pro_monthly", null)
        assertTrue(result is PurchaseResult.Purchased)
        val v = server.calls("POST", "/iap/validate").single().body!!
        assertEquals("android", v.getString("platform"))
        assertEquals("com.example.app|pro_monthly|tok-1", v.getString("transactionId"))
        assertEquals("user-42", v.getString("appUserId"))
        assertFalse(v.has("receiptData"))
        assertEquals(listOf("tok-1" to false), billing.finished)
        assertEquals(listOf("pro_monthly" to "user-42"), billing.purchases)
        assertEquals(listOf("pro"), c.entitlementKeys())
    }

    @Test fun consumableIsConsumed() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.outcome = StorePurchaseOutcome.Success(tx("coins_100", "tok-c"))
        val c = client(server, billing)
        c.identify("u1")
        c.purchase(Any(), "coins_100", consumable = true)
        assertEquals(listOf("tok-c" to true), billing.finished)
    }

    @Test fun rejectedOrServerDownLeavesPurchaseUnacknowledged() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", false).put("errorMessage", "Unknown token"))
        billing.outcome = StorePurchaseOutcome.Success(tx("pro_monthly", "tok-1"))
        val c = client(server, billing)
        c.identify("u1")

        val result = c.purchase(Any(), "pro_monthly", null)
        assertEquals("Unknown token", (result as PurchaseResult.Rejected).result.errorMessage)

        server.on("POST", "/iap/validate") { FakeServer.fail(503, "down") }
        try {
            c.purchase(Any(), "pro_monthly", null)
            fail("expected ServerError")
        } catch (e: SubfayException.ServerError) {
            assertEquals(503, e.statusCode)
        }
        assertTrue(billing.finished.isEmpty())
    }

    @Test fun cancelledAndPendingDoNotValidate() = runBlocking<Unit> {
        server.standard()
        val c = client(server, billing)
        c.identify("u1")
        billing.outcome = StorePurchaseOutcome.Cancelled
        assertEquals(PurchaseResult.Cancelled, c.purchase(Any(), "p", null))
        billing.outcome = StorePurchaseOutcome.Pending(null)
        assertEquals(PurchaseResult.Pending, c.purchase(Any(), "p", null))
        assertTrue(server.calls("POST", "/iap/validate").isEmpty())
    }

    @Test fun alreadyOwnedValidatesTheOwnedPurchase() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.outcome = StorePurchaseOutcome.AlreadyOwned
        billing.owned = listOf(tx("pro_monthly", "tok-old", acknowledged = true))
        val c = client(server, billing)
        c.identify("u1")
        assertTrue(c.purchase(Any(), "pro_monthly", null) is PurchaseResult.Purchased)
        assertEquals("com.example.app|pro_monthly|tok-old",
            server.calls("POST", "/iap/validate").last().body!!.getString("transactionId"))
    }

    @Test fun accountIdFallsBackToCustomerId() = runBlocking<Unit> {
        server.standard()
        val c = client(server, billing)
        c.identify("plain-user")
        assertEquals("plain-user", c.accountId)
        c.identify("ilyas@example.com")
        assertEquals("6f1c1e1a-1111-4b8e-9a51-0e6c3bfa0001", c.accountId)
        c.identify("x".repeat(65))
        assertEquals("6f1c1e1a-1111-4b8e-9a51-0e6c3bfa0001", c.accountId)
    }

    @Test fun restoreValidatesEachPurchase() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate") { r ->
            val good = r.body!!.getString("transactionId").endsWith("|good")
            FakeServer.ok(JSONObject().put("isValid", good))
        }
        billing.owned = listOf(tx("pro_monthly", "good"), tx("pro_yearly", "bad"), tx("pro_monthly", "good"), tx("x", "waiting", pending = true))
        val c = client(server, billing)
        c.identify("u1")
        // Let the post-identify check of unacknowledged purchases finish first.
        repeat(50) { if (server.calls("POST", "/iap/validate").size < 2) delay(20) }
        billing.finished.clear()

        val result = c.restore()
        assertEquals(2, result.items.size)
        assertEquals(1, result.validCount)
        assertEquals(listOf("good" to false), billing.finished)
    }

    @Test fun backgroundPurchaseIsValidatedAfterIdentify() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.owned = listOf(tx("pro_monthly", "late"), tx("old", "done", acknowledged = true))
        val c = client(server, billing)
        c.identify("u1")
        repeat(50) { if (billing.finished.isEmpty()) delay(20) }
        assertEquals(listOf("late" to false), billing.finished)

        billing.listener!!.invoke(tx("pro_yearly", "renewed"))
        repeat(50) { if (billing.finished.size < 2) delay(20) }
        assertEquals("renewed", billing.finished.last().first)
    }

    @Test fun offeringUsesCustomerIdAndMarksConsumables() = runBlocking<Unit> {
        server.standard()
        server.on("GET", "/offerings/current", data = JSONObject(
            """{"currentPlan":null,"plans":[{"identifier":"pro","displayName":"Pro","grade":2,"products":[{"storeProductId":"pro_monthly","type":"subscription"}]},
               {"identifier":"coins","displayName":"Coins","products":[{"storeProductId":"coins_100","type":"consumable"}]}],
               "paywall":{"template":"single","config":"{\"version\":1,\"template\":\"single\"}"}}"""))
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        val c = client(server, billing)
        c.identify("u1")
        val offering = c.currentOffering()!!
        assertEquals("customerId=6f1c1e1a-1111-4b8e-9a51-0e6c3bfa0001", server.calls("GET", "/offerings/current").single().query)
        assertEquals(listOf("pro_monthly", "coins_100"), offering.storeProductIds)
        assertEquals("single", offering.paywall!!.parsedConfig!!.template)

        billing.outcome = StorePurchaseOutcome.Success(tx("coins_100", "tok-c"))
        c.purchase(Any(), "coins_100", null)
        assertEquals(listOf("tok-c" to true), billing.finished)
    }

    @Test fun noCurrentOfferingIsNull() = runBlocking<Unit> {
        server.on("GET", "/offerings/current") { FakeServer.fail(404, "No current offering") }
        val c = client(server, billing)
        assertNull(c.currentOffering())
        assertNull(server.calls("GET", "/offerings/current").single().query)
    }

    @Test fun balancesAndErrorMapping() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/customers/me/balances/coins/consume") { r ->
            if (r.body!!.getLong("amount") > 10) FakeServer.fail(400, "Insufficient balance", "INSUFFICIENT_BALANCE")
            else FakeServer.ok(JSONObject().put("newBalance", 5))
        }
        server.on("GET", "/customers/me/balances") { FakeServer.fail(429, "slow down", headers = mapOf("Retry-After" to "7")) }
        server.on("GET", "/customers/me") { FakeServer.fail(403, "device", "DEVICE_LIMIT") }
        val c = client(server, billing)
        c.identify("u1")

        assertEquals(5L, c.consume("coins", 3, "level-1", null))
        assertEquals("level-1", server.calls("POST", "/customers/me/balances/coins/consume").single().body!!.getString("idempotencyKey"))
        assertThrowsSuspend<SubfayException.InsufficientBalance> { c.consume("coins", 50, "level-2", null) }
        val limited = assertThrowsSuspend<SubfayException.RateLimited> { c.balances() }
        assertEquals(7, limited.retryAfterSeconds)
        val forbidden = assertThrowsSuspend<SubfayException.Forbidden> { c.customerProfile(refresh = true) }
        assertEquals("DEVICE_LIMIT", forbidden.code)
        assertThrowsSuspend<SubfayException.ValidationError> { c.consume("coins", 0, "x", null) }
    }

    @Test fun callsBeforeIdentify() = runBlocking<Unit> {
        val c = client(server, billing)
        assertThrowsSuspend<SubfayException.NotIdentified> { c.syncEntitlements() }
        assertThrowsSuspend<SubfayException.NotIdentified> { c.purchase(Any(), "p", null) }
        assertEquals(emptyList<String>(), c.entitlementKeys())
    }

    @Test fun dotNetDates() {
        assertNotNull(SubfayDates.parse("2026-12-18T10:20:30.1234567Z"))
        assertEquals(SubfayDates.parse("2026-12-18T10:20:30Z"), SubfayDates.parse("2026-12-18T10:20:30"))
        assertEquals(SubfayDates.parse("2026-12-18T07:20:30Z"), SubfayDates.parse("2026-12-18T10:20:30+03:00"))
        val d = SubfayDates.parse("2026-12-18T10:20:30.123Z")!!
        assertEquals(d, SubfayDates.parse(SubfayDates.format(d)))
    }

    // Plan changes: Play runs two subscriptions side by side unless the
    // purchase names the one it replaces.

    @Test fun upgradeReplacesTheOnlyOtherSubscription() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.productList = listOf(sub("pro_monthly"))
        billing.owned = listOf(tx("basic_monthly", "tok-basic", acknowledged = true, subscription = true))
        billing.outcome = StorePurchaseOutcome.Success(tx("pro_monthly", "tok-pro"))
        val c = client(server, billing)
        c.identify("u1")

        assertTrue(c.purchase(Any(), "pro_monthly", null) is PurchaseResult.Purchased)
        assertEquals(listOf<StoreReplacement?>(StoreReplacement("tok-basic", ReplacementMode.WITH_TIME_PRORATION)),
            billing.replacements)
    }

    @Test fun firstSubscriptionAndOneTimeProductsReplaceNothing() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.productList = listOf(sub("pro_monthly"))
        billing.owned = listOf(tx("lifetime", "tok-life", acknowledged = true))
        billing.outcome = StorePurchaseOutcome.Success(tx("pro_monthly", "tok-pro"))
        val c = client(server, billing)
        c.identify("u1")

        c.purchase(Any(), "pro_monthly", null)
        billing.owned = listOf(tx("pro_monthly", "tok-pro", acknowledged = true, subscription = true))
        billing.outcome = StorePurchaseOutcome.Success(tx("coins_100", "tok-c"))
        c.purchase(Any(), "coins_100", consumable = true)

        assertEquals(listOf<StoreReplacement?>(null, null), billing.replacements)
    }

    @Test fun explicitReplacementAndOptOut() = runBlocking<Unit> {
        server.standard()
        server.on("POST", "/iap/validate", data = JSONObject().put("isValid", true))
        billing.productList = listOf(sub("sports"))
        billing.owned = listOf(
            tx("news", "tok-news", acknowledged = true, subscription = true),
            tx("basic", "tok-basic", acknowledged = true, subscription = true))
        billing.outcome = StorePurchaseOutcome.Success(tx("sports", "tok-sports"))
        val c = client(server, billing)
        c.identify("u1")

        // Two others held: the SDK will not guess which one is being changed.
        assertThrowsSuspend<SubfayException.InvalidConfiguration> { c.purchase(Any(), "sports", null) }
        assertTrue(billing.purchases.isEmpty())

        c.purchase(Any(), "sports", null, PlanChange.Replace("basic", ReplacementMode.DEFERRED))
        c.purchase(Any(), "sports", null, PlanChange.None)
        assertEquals(
            listOf<StoreReplacement?>(StoreReplacement("tok-basic", ReplacementMode.DEFERRED), null),
            billing.replacements)
        assertThrowsSuspend<SubfayException.StoreError> {
            c.purchase(Any(), "sports", null, PlanChange.Replace("missing"))
        }
    }
}

inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw AssertionError("Expected ${T::class.simpleName}, got $e", e)
    }
    throw AssertionError("Expected ${T::class.simpleName}, nothing thrown")
}

suspend inline fun <reified T : Throwable> assertThrowsSuspend(block: () -> Unit): T = assertThrows(block)
