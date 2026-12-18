# Subfay Android sample

A Jetpack Compose app that runs each Subfay flow on its own screen, the way Stripe's
samples do: open a screen, press its button, and read the call and its result in the
log underneath. Every flow is one composable in `Flows.kt`.

| Screen | Status |
| --- | --- |
| 1. Configure | Works |
| 2. Identify | Works |
| 3. Entitlements (has, all, sync, live `entitlementsFlow`) | Works |
| 4. Paywall | Not in the Android SDK yet |
| 5. Purchase (Play Billing) | Not in the Android SDK yet |
| 6. Restore | Not in the Android SDK yet |
| 7. Balances | Not in the Android SDK yet |

The Android SDK currently covers configure, identify and entitlements. Paywall,
purchase, restore and balances are being added; their screens are already in the
app and say "not yet available". When the SDK adds a flow, replace its `NotYetFlow`
in `MainActivity.kt` with a composable in `Flows.kt`.

## Set up your app in the Subfay dashboard

1. Create the app with the same package name as `applicationId` in `build.gradle.kts`.
2. Add your products with their exact Play product ids and attach them to entitlements
   (for example `premium`).
3. Create an offering, add plans and mark it as current.
4. Copy the **publishable** key: `pk_test_…` for Sandbox, `pk_live_…` for Production.
   Never put an `sk_` key in an app.
5. In the Play Console, set up Real-time developer notifications with the topic from the
   Subfay dashboard. For an iOS version of your app, choose **Version 2** for App Store
   Server Notifications.

## Run

This folder is its own Gradle build that uses the SDK source in the repo, so the SDK's
build and JitPack are not affected. Open `sample/` in Android Studio, or:

```bash
cd sample
./gradlew installDebug -PsubfayApiKey=pk_test_your_key
```

In your app, add the published SDK instead (see the main README).

## How the pieces fit

- The app never decides access. Subfay's server checks each purchase with Google and grants
  the entitlements; the app reads them.
- Identify before buying, so the purchase and Google's later notifications land on the same customer.
- Acknowledge a Play purchase only after Subfay says it is valid.
