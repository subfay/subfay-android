package com.subfay.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { SampleApp() }
            }
        }
    }
}

private class SampleFlow(
    val title: String,
    val subtitle: String,
    val available: Boolean = true,
    val screen: @Composable (onConfigured: () -> Unit) -> Unit,
)

private val flows = listOf(
    SampleFlow("1. Configure", "Publishable key and environment") { ConfigureFlow(it) },
    SampleFlow("2. Identify", "Your user id ↔ Subfay customer") { IdentifyFlow() },
    SampleFlow("3. Entitlements", "What this user can access") { EntitlementsFlow() },
    SampleFlow("4. Paywall", "Current offering from the dashboard", available = false) {
        NotYetFlow(
            "4. Paywall",
            "Loads the current offering and draws the paywall designed in the dashboard, with Play store prices.",
            listOf("getCurrentOffering()", "SubfayPaywall composable"),
        )
    },
    SampleFlow("5. Purchase", "Buy a product, server validates", available = false) {
        NotYetFlow(
            "5. Purchase",
            "Opens the Play Billing sheet with the Subfay customer id as obfuscatedAccountId, sends the purchase to " +
                "Subfay, which checks it with Google, and acknowledges it only if it is valid.",
            listOf("purchase(activity, product)", "validatePurchase(receipt)"),
        )
    },
    SampleFlow("6. Restore", "Send Play purchases to Subfay", available = false) {
        NotYetFlow(
            "6. Restore",
            "Reads what Google Play has for this account and sends it to Subfay. Stores expect a Restore button.",
            listOf("restorePurchases()"),
        )
    },
    SampleFlow("7. Balances", "Consumable balances and consume", available = false) {
        NotYetFlow(
            "7. Balances",
            "Shows consumable balances (coins, credits) and spends them with an idempotency key, so a retry does " +
                "not spend twice.",
            listOf("getBalances()", "consume(productId, amount, idempotencyKey)"),
        )
    },
)

/** The list of flows. Each opens its own screen; all but Configure wait until the SDK is configured. */
@OptIn(ExperimentalMaterial3Api::class) // ListItem
@Composable
private fun SampleApp() {
    var open by rememberSaveable { mutableStateOf(-1) }
    var configured by rememberSaveable { mutableStateOf(false) }

    if (open >= 0) {
        BackHandler { open = -1 }
        flows[open].screen { configured = true }
        return
    }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(
            "Subfay Sample\nRun each flow on its own. Start with Configure.",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(16.dp),
        )
        flows.forEachIndexed { index, flow ->
            val enabled = index == 0 || configured
            ListItem(
                headlineContent = { Text(flow.title) },
                supportingContent = { Text(if (flow.available) flow.subtitle else "${flow.subtitle} · not in the SDK yet") },
                modifier = Modifier
                    .alpha(if (enabled) 1f else 0.4f)
                    .clickable(enabled = enabled) { open = index },
            )
        }
    }
}
