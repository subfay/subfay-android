# Changelog

## 2.0.0

- The SDK now runs Google Play purchases itself: `purchase`, `restorePurchases`.
- Every purchase is checked by the Subfay server before access is granted; a
  purchase is acknowledged or consumed only after that.
- The app user id goes to Google Play as `obfuscatedAccountId`.
- `identify` signs in on the server (`/customers/identify`), with a 24 hour
  token that renews by itself.
- Entitlements come from `/customers/me/entitlements` (fixes the 1.0 route).
- Offerings, `SubfayPaywall` (Compose) with store prices and Terms/Privacy links.
- Consumable balances and customer profile.
- `configure` refuses secret keys and keys that do not match the environment.
