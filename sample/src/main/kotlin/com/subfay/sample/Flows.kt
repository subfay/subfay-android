package com.subfay.sample

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import com.subfay.sdk.ConfigOptions
import com.subfay.sdk.Environment
import com.subfay.sdk.LogLevel
import com.subfay.sdk.Subfay
import com.subfay.sdk.rememberEntitlements

// Each flow is one composable. Copy the SDK calls inside the ActionButtons.

@OptIn(ExperimentalMaterial3Api::class) // FilterChip
@Composable
fun ConfigureFlow(onConfigured: () -> Unit) {
    val context: Context = LocalContext.current
    var key by remember { mutableStateOf(BuildConfig.SUBFAY_API_KEY) }
    var baseUrl by remember { mutableStateOf(BuildConfig.SUBFAY_BASE_URL) }
    var environment by remember { mutableStateOf(Environment.SANDBOX) }

    FlowScreen(
        "1. Configure",
        "Call once at startup with your publishable key (pk_test_ for Sandbox, pk_live_ for Production). " +
            "Never put an sk_ key in an app: secret keys belong on your server.",
    ) {
        OutlinedTextField(key, { key = it }, label = { Text("Publishable key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row {
            Environment.values().forEach { env ->
                FilterChip(
                    selected = env == environment,
                    onClick = { environment = env },
                    label = { Text(env.name) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
        OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("Base URL (empty = Subfay API)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ActionButton("Configure") {
            val apiKey = key.trim()
            if (!apiKey.startsWith("pk_")) {
                FlowLog.write(LogKind.ERROR, "Use a publishable key (pk_…). An sk_ key in an app can be read by anyone.")
                return@ActionButton
            }
            val done = FlowLog.run("configure($environment)") {
                Subfay.configure(
                    context = context,
                    apiKey = apiKey,
                    environment = environment,
                    options = ConfigOptions(baseURL = baseUrl.trim().ifEmpty { null }, logLevel = LogLevel.DEBUG),
                )
                "configured"
            }
            if (done != null) onConfigured()
        }
    }
}

@Composable
fun IdentifyFlow() {
    var userId by remember { mutableStateOf("") }

    FlowScreen(
        "2. Identify",
        "Pass your own user id after sign-in. The same id on another device or platform is the same customer. " +
            "Identify also loads the user's entitlements.",
    ) {
        OutlinedTextField(userId, { userId = it }, label = { Text("Your user id, e.g. user-42") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ActionButton("Identify") { FlowLog.run("identify(\"${userId.trim()}\")") { Subfay.identify(userId.trim()) } }
        ActionButton("Current customer") { FlowLog.run("getCurrentCustomer()") { Subfay.getCurrentCustomer() } }
        ActionButton("Log out") { FlowLog.run("logout()") { Subfay.logout() } }
    }
}

@Composable
fun EntitlementsFlow() {
    var key by remember { mutableStateOf("premium") }
    val live by rememberEntitlements()

    FlowScreen(
        "3. Entitlements",
        "Subfay's server decides what the user can access after checking each purchase with Google or Apple. " +
            "The app only reads the answer; it never grants access itself.",
    ) {
        Text("From entitlementsFlow: " + if (live.isEmpty()) "none" else live.joinToString())
        OutlinedTextField(key, { key = it }, label = { Text("Entitlement key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ActionButton("Has entitlement?") { FlowLog.run("hasEntitlement(\"${key.trim()}\")") { Subfay.hasEntitlement(key.trim()) } }
        ActionButton("All entitlements (cached)") { FlowLog.run("getEntitlements()") { Subfay.getEntitlements() } }
        ActionButton("Sync from server") { FlowLog.run("syncEntitlements()") { Subfay.syncEntitlements() } }
    }
}

/**
 * A flow the Android SDK does not have yet. When the SDK adds it, replace this
 * screen with a real one and flip `available` in MainActivity.
 */
@Composable
fun NotYetFlow(title: String, whatItWillDo: String, sdkCalls: List<String>) {
    FlowScreen(title, whatItWillDo) {
        Card {
            Text(
                "Not yet available in the Subfay Android SDK. This screen is ready for it and will run the flow " +
                    "once the SDK adds these calls.",
                modifier = Modifier.padding(12.dp),
            )
        }
        Text("Coming: " + sdkCalls.joinToString(), fontFamily = FontFamily.Monospace)
    }
}
