package com.subfay.sdk

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

/**
 * Draws the paywall designed in the Subfay dashboard and runs the purchase.
 *
 * Prices come from Google Play on the device, in the user's currency. The
 * Terms of Use and Privacy Policy links from the dashboard are always shown.
 * A plan whose price Google Play did not return cannot be bought.
 *
 * Uses only Compose Foundation, so it works with or without Material.
 *
 * @param state a state from [Subfay.getPaywall]; null loads it.
 * @param fallback shown when the offering has no paywall this SDK can draw
 *   (none designed, or a newer design version).
 * @param onPurchase called with every purchase outcome except cancel.
 * @param onClose called by the close button.
 */
@Composable
fun SubfayPaywall(
    modifier: Modifier = Modifier,
    state: PaywallState? = null,
    fallback: (@Composable () -> Unit)? = null,
    onPurchase: (PurchaseResult) -> Unit = {},
    onRestore: (RestoreResult) -> Unit = {},
    onClose: (() -> Unit)? = null,
) {
    var paywall by remember { mutableStateOf(state) }
    var loading by remember { mutableStateOf(state == null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    suspend fun load() {
        loading = true
        message = null
        try {
            paywall = Subfay.getPaywall()
        } catch (e: SubfayException) {
            message = e.message
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { if (paywall == null) load() }

    val current = paywall
    val config = current?.config
    when {
        current != null && config != null && current.plans.isNotEmpty() -> PaywallContent(
            modifier, current, config, busy, message,
            onSelect = { plan -> paywall = current.selecting(plan) },
            onBuy = {
                val plan = current.selectedPlan ?: return@PaywallContent
                val activity = context.findActivity() ?: run { message = "No Activity to start the purchase from."; return@PaywallContent }
                scope.launch {
                    busy = true
                    message = null
                    try {
                        val result = Subfay.purchase(activity, plan)
                        when (result) {
                            PurchaseResult.Cancelled -> return@launch
                            PurchaseResult.Pending -> message = "Your purchase is waiting for payment."
                            is PurchaseResult.Rejected -> message = result.result.errorMessage ?: "The purchase could not be confirmed."
                            is PurchaseResult.Purchased -> {}
                        }
                        onPurchase(result)
                    } catch (e: SubfayException) {
                        message = e.message
                    } finally {
                        busy = false
                    }
                }
            },
            onRestore = {
                scope.launch {
                    busy = true
                    message = null
                    try {
                        val result = Subfay.restorePurchases()
                        if (result.validCount == 0) message = "No purchases to restore."
                        onRestore(result)
                        paywall = runCatching { Subfay.getPaywall() }.getOrDefault(current)
                    } catch (e: SubfayException) {
                        message = e.message
                    } finally {
                        busy = false
                    }
                }
            },
            onClose = onClose)
        loading -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BasicText("…") }
        current != null && fallback != null -> fallback()
        else -> Column(
            modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(message ?: "Subscriptions are not available right now.", style = TextStyle(textAlign = TextAlign.Center))
            Spacer(Modifier.padding(6.dp))
            BasicText("Try again", Modifier.clickable { scope.launch { load() } }, style = TextStyle(fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun PaywallContent(
    modifier: Modifier,
    state: PaywallState,
    config: PaywallConfig,
    busy: Boolean,
    message: String?,
    onSelect: (OfferingPlan) -> Unit,
    onBuy: () -> Unit,
    onRestore: () -> Unit,
    onClose: (() -> Unit)?,
) {
    val theme = config.theme
    val content = config.content
    val text = hexColor(theme.textColor)
    val muted = hexColor(theme.mutedTextColor)
    val primary = hexColor(theme.primaryColor)
    val family = if (theme.font == "rounded") FontFamily.SansSerif else FontFamily.Default
    val radius = RoundedCornerShape(theme.cornerRadius.dp)
    val uri = LocalUriHandler.current
    val debuggable = (LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    Box(modifier.fillMaxSize().background(hexColor(theme.backgroundColor))) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).padding(top = if (content.showCloseButton) 24.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val image = PaywallState.httpUrl(content.heroImageUrl) ?: PaywallState.httpUrl(content.logoUrl)
            if (image != null) RemoteImage(image)
            if (content.title.isNotEmpty()) BasicText(content.title, style = TextStyle(color = text, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = family))
            if (content.subtitle.isNotEmpty()) BasicText(content.subtitle, style = TextStyle(color = muted, fontSize = 16.sp, fontFamily = family))

            val style = PaywallStyle(text, muted, primary, family, radius)
            when (config.template) {
                PaywallTemplate.SINGLE -> {
                    state.highlightPlan?.let { PlanCard(it, state, style, selectable = false, busy, onSelect) }
                    Features(content, style)
                }
                PaywallTemplate.FEATURES -> {
                    Features(content, style)
                    state.plans.forEach { PlanCard(it, state, style, selectable = true, busy, onSelect) }
                }
                else -> {
                    state.plans.forEach { PlanCard(it, state, style, selectable = true, busy, onSelect) }
                    Features(content, style)
                }
            }

            message?.let { BasicText(it, style = TextStyle(color = Color(0xFFDC2626), fontSize = 13.sp)) }

            val enabled = state.canPurchase && !busy
            Column(
                Modifier.fillMaxWidth()
                    .background(primary.copy(alpha = if (enabled) 1f else 0.4f), radius)
                    .clickable(enabled = enabled, onClick = onBuy)
                    .padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(if (busy) "…" else state.ctaLabel, style = TextStyle(color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
                state.selectedPlan?.let(state::price)?.let { BasicText(it, style = TextStyle(color = Color.White, fontSize = 12.sp)) }
            }

            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val small = TextStyle(color = muted, fontSize = 13.sp)
                if (content.showRestore) {
                    BasicText("Restore purchases", Modifier.clickable(enabled = !busy, onClick = onRestore), style = small)
                }
                // The legal links are drawn whatever showFooter says: store review needs them.
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    state.termsUrl?.let { url -> BasicText("Terms of Use", Modifier.clickable { uri.openUri(url) }, style = small.copy(textDecoration = TextDecoration.Underline)) }
                    state.privacyUrl?.let { url -> BasicText("Privacy Policy", Modifier.clickable { uri.openUri(url) }, style = small.copy(textDecoration = TextDecoration.Underline)) }
                }
                if (content.showFooter) content.footer.disclaimer?.takeIf { it.isNotBlank() }?.let {
                    BasicText(it, style = small.copy(fontSize = 11.sp, textAlign = TextAlign.Center))
                }
                if (debuggable && state.isMissingLegalLinks) {
                    BasicText(
                        "Subfay: add Terms of Use and Privacy Policy links to this paywall in the dashboard.",
                        style = TextStyle(color = Color(0xFFD97706), fontSize = 11.sp, textAlign = TextAlign.Center))
                }
            }
        }
        if (content.showCloseButton && onClose != null) {
            BasicText(
                "\u2715",
                Modifier.align(Alignment.TopEnd).clickable(enabled = !busy, onClick = onClose).padding(16.dp),
                style = TextStyle(color = muted, fontSize = 18.sp))
        }
    }
}

private class PaywallStyle(
    val text: Color,
    val muted: Color,
    val primary: Color,
    val family: FontFamily,
    val shape: RoundedCornerShape,
)

@Composable
private fun Features(content: PaywallContent, s: PaywallStyle) {
    content.features.forEach { f ->
        Row {
            BasicText(f.icon.ifEmpty { "\u2713" }, style = TextStyle(color = s.primary, fontSize = 16.sp))
            Spacer(Modifier.width(10.dp))
            BasicText(f.text, style = TextStyle(color = s.text, fontSize = 16.sp, fontFamily = s.family))
        }
    }
}

@Composable
private fun PlanCard(
    plan: OfferingPlan,
    state: PaywallState,
    s: PaywallStyle,
    selectable: Boolean,
    busy: Boolean,
    onSelect: (OfferingPlan) -> Unit,
) {
    val selected = !selectable || state.isSelected(plan)
    val status = state.status(plan)
    Row(
        Modifier.fillMaxWidth()
            .border(if (selected) 2.dp else 1.dp, if (selected) s.primary else s.muted.copy(alpha = 0.3f), s.shape)
            .clickable(enabled = selectable && state.canSelect(plan) && !busy) { onSelect(plan) }
            .padding(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(plan.displayName, style = TextStyle(color = s.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = s.family))
                state.badge(plan)?.let {
                    Spacer(Modifier.width(6.dp))
                    BasicText(it, Modifier.background(s.primary, RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 2.dp),
                        style = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold))
                }
            }
            state.subtitle(plan)?.let { BasicText(it, style = TextStyle(color = s.muted, fontSize = 14.sp, fontFamily = s.family)) }
            if (status != PlanStatus.NONE) BasicText(status.label, style = TextStyle(color = s.primary, fontSize = 12.sp))
        }
        Column(horizontalAlignment = Alignment.End) {
            plan.originalDisplayPrice?.takeIf { it.isNotEmpty() }?.let {
                BasicText(it, style = TextStyle(color = s.muted, fontSize = 12.sp, textDecoration = TextDecoration.LineThrough))
            }
            BasicText(state.price(plan) ?: "\u2014", style = TextStyle(color = s.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun RemoteImage(url: String) {
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = withContext(Dispatchers.IO) {
            runCatching { URL(url).openStream().use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
        }
    }
    bitmap?.let { Image(it, contentDescription = null, Modifier.fillMaxWidth().heightIn(max = 180.dp), contentScale = ContentScale.Fit) }
}

/** "#RGB", "#RRGGBB" or "#AARRGGBB"; anything else is gray. */
internal fun hexColor(hex: String): Color {
    var s = hex.trim().removePrefix("#")
    if (s.length == 3) s = s.map { "$it$it" }.joinToString("")
    val value = s.toLongOrNull(16) ?: return Color.Gray
    return when (s.length) {
        6 -> Color(0xFF000000 or value)
        8 -> Color(value)
        else -> Color.Gray
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
