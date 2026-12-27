# Subfay Android SDK

Kotlin SDK for Subfay: Google Play purchases, server-checked entitlements, offerings and a ready paywall.

## Requirements

- Android API 21+ (Lollipop 5.0)
- Kotlin 1.9+
- Gradle 8.0+

## Installation

Distributed via [JitPack](https://jitpack.io). Add the JitPack repository, then
the dependency.

### Gradle (Kotlin DSL)

`settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

`build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.github.subfay:subfay-android:v2.0.0")
}
```

### Gradle (Groovy)

`settings.gradle`:

```groovy
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url 'https://jitpack.io' }
    }
}
```

`build.gradle`:

```groovy
dependencies {
    implementation 'com.github.subfay:subfay-android:v2.0.0'
}
```

> Maven Central publishing (a `com.subfay:subfay-android` coordinate) is planned.

## How it works

You only add your publishable key. The SDK starts the Google Play purchase
itself, sends it to Subfay, and Subfay checks it with Google before any access
is granted. Entitlements always come from the Subfay server, never from the
app. A purchase that Subfay has not confirmed is not acknowledged, so Google
refunds it if it never gets confirmed.

## Quick Start

### 1. Configure

In your `Application` class:

```kotlin
class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Subfay.configure(
            context = this,
            apiKey = "pk_live_...",           // pk_test_... with Environment.SANDBOX
            environment = Environment.PRODUCTION,
        )
    }
}
```

`configure` throws `SubfayException.InvalidConfiguration` when the key does not
fit the environment, and refuses secret `sk_` keys.

### 2. Identify the user

After your user signs in, pass your own user id:

```kotlin
lifecycleScope.launch {
    Subfay.identify(appUserId = "user_123")
}
```

The id is sent to Google Play as `obfuscatedAccountId`, so Subfay can match
store notifications to the right customer. Ids longer than 64 characters or
containing `@` are replaced by the Subfay customer id.

### 3. Show the paywall (Compose)

```kotlin
SubfayPaywall(
    onPurchase = { result -> if (result is PurchaseResult.Purchased) close() },
    onClose = { close() },
)
```

The paywall loads the current offering and the paywall design from the
dashboard, shows the price from Google Play, and always shows the Terms and
Privacy links set in the dashboard. A plan whose price Google Play does not
return cannot be bought. If the dashboard has no paywall, `fallback` is shown.

### 4. Or buy from your own UI

```kotlin
val offering = Subfay.getCurrentOffering()
val plan = offering?.plans?.first() ?: return
when (val result = Subfay.purchase(activity, plan)) {
    is PurchaseResult.Purchased -> unlock(result.result.activeEntitlements)
    PurchaseResult.Pending -> showPendingMessage()   // e.g. cash payment
    PurchaseResult.Cancelled -> Unit
    is PurchaseResult.Rejected -> showError(result.result.errorMessage)
}
```

### Upgrades and downgrades

On Google Play, buying a second subscription does not end the first one: both
run and both are charged. `purchase` therefore replaces the user's only other
subscription by default, so moving from basic to pro (or back) is one plan
change. Play ends the old subscription, and Subfay's server moves the
entitlement to the new tier.

```kotlin
// Default: replace the only other subscription, unused time credited as time.
Subfay.purchase(activity, proPlan)

// Charge the price difference now instead.
Subfay.purchase(activity, proPlan, PlanChange.Automatic(ReplacementMode.CHARGE_PRORATED_PRICE))

// Name the subscription being changed (needed when the user holds several).
Subfay.purchase(activity, "basic_monthly", PlanChange.Replace("pro_monthly", ReplacementMode.DEFERRED))

// Apps that sell independent subscriptions side by side.
Subfay.purchase(activity, "sports", PlanChange.None)
```

### 5. Check access

```kotlin
val premium = Subfay.hasEntitlement("premium")

// Compose
val premium by rememberHasEntitlement("premium")

// Flow
Subfay.entitlementsFlow.collect { keys -> render(keys) }
```

### Restore

```kotlin
val restored = Subfay.restorePurchases()
```

### Consumables

Products typed "consumable" in the offering are consumed after Subfay confirms
them. For products bought outside an offering, list them in
`ConfigOptions(consumableProductIds = setOf("coins_100"))`. Balances:

```kotlin
val coins = Subfay.getBalance("coins_100")
Subfay.consume("coins_100", amount = 10, idempotencyKey = UUID.randomUUID().toString())
```

### Bringing your own billing code

Set `ConfigOptions(handlesStoreTransactions = false)` and send each purchase
yourself with `Subfay.validatePurchase("packageName|productId|purchaseToken")`.
Acknowledging is then your job.

## Upgrading from 1.0

- `identify(externalUserId = …)` is now `identify(appUserId = …)`, and it now
  signs the user in on the server.
- `configure` throws on a wrong or secret key.
- Entitlements are read from `/customers/me/entitlements` (1.0 called a route
  that does not exist on the server).
- New: `purchase`, `restorePurchases`, `getCurrentOffering`, `SubfayPaywall`,
  balances, customer profile.
- Requires Google Play Billing Library 7 (added as a dependency).

## Requirements

- Android API 21+
- Kotlin 1.9+, Compose (for `SubfayPaywall`)
- Google Play Billing Library 7.1.1 (pulled in by the SDK)

## License

MIT
