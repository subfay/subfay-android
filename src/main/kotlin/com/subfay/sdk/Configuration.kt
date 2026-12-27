package com.subfay.sdk

/** Sandbox takes a `pk_test_` key, production a `pk_live_` key. One API host. */
enum class Environment(val baseURL: String) {
    PRODUCTION("https://api.subfay.com"),
    SANDBOX("https://api.subfay.com");

    internal val keyPrefix: String get() = if (this == SANDBOX) "pk_test_" else "pk_live_"
}

enum class LogLevel(val value: Int) {
    VERBOSE(0), DEBUG(1), INFO(2), WARNING(3), ERROR(4), NONE(5)
}

/**
 * Options for [Subfay.configure]. Every one has a default.
 *
 * @param staleAfterMillis how long cached entitlements are trusted before
 *   [Subfay.refreshIfStale] fetches them again. Default 5 minutes.
 * @param baseURL overrides the API host, for staging or a local server.
 * @param handlesStoreTransactions when true (default) the SDK runs Google Play
 *   purchases itself and acknowledges them after Subfay's server accepts them.
 *   Turn off only if another library already does; then validate with
 *   [Subfay.validatePurchase].
 * @param consumableProductIds Play products that are consumed after each
 *   purchase (coins, credits) so they can be bought again. Products marked
 *   consumable in the dashboard offering are added automatically.
 */
data class ConfigOptions(
    val staleAfterMillis: Long = 5 * 60 * 1000L,
    val logLevel: LogLevel = LogLevel.INFO,
    val timeoutMillis: Long = 30_000L,
    val baseURL: String? = null,
    val handlesStoreTransactions: Boolean = true,
    val consumableProductIds: Set<String> = emptySet(),
) {
    @Deprecated("Use staleAfterMillis.", ReplaceWith("staleAfterMillis"))
    val cacheExpirationMs: Long get() = staleAfterMillis
}

internal object KeyCheck {
    fun validate(apiKey: String, environment: Environment) {
        val key = apiKey.trim()
        if (key.isEmpty()) throw SubfayException.InvalidConfiguration("An API key is required.")
        if (key.startsWith("sk_")) {
            throw SubfayException.InvalidConfiguration(
                "Refusing to use a secret key in an app. Pass the publishable pk_ key; the sk_ key belongs on your server only.")
        }
        if (!key.startsWith("pk_")) {
            throw SubfayException.InvalidConfiguration(
                "Unrecognised API key '${key.take(8)}…'. Expected a publishable key beginning with pk_live_ or pk_test_.")
        }
        if (!key.startsWith(environment.keyPrefix)) {
            throw SubfayException.InvalidConfiguration(
                "Key/environment mismatch: environment is $environment but the key does not start with ${environment.keyPrefix}.")
        }
    }
}

internal object SubfayLogger {
    @Volatile var level: LogLevel = LogLevel.INFO
    @Volatile var sink: (LogLevel, String) -> Unit = { _, message -> println("[Subfay] $message") }

    fun log(message: String, level: LogLevel) {
        if (this.level == LogLevel.NONE || level.value < this.level.value) return
        sink(level, message)
    }
}
