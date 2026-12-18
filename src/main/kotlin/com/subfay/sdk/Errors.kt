package com.subfay.sdk

/**
 * Every error the SDK throws. The 1.0 classes are kept; the rest are new in 2.0.
 */
sealed class SubfayException(message: String) : Exception(message) {
    /** No connection, DNS failure or a dropped response. */
    class NetworkError(message: String) : SubfayException(message)
    /** The API key or the customer token was rejected (401). */
    class AuthenticationError(message: String) : SubfayException(message)
    /** The key is missing, malformed, a secret key, or for the other environment. */
    class InvalidConfiguration(message: String) : SubfayException(message)
    /** A 5xx, or an answer the SDK could not read. */
    class ServerError(val statusCode: Int, message: String) : SubfayException(message)
    class CacheError(message: String) : SubfayException(message)

    /** The request was refused (403), e.g. a device the customer is not allowed on. */
    class Forbidden(message: String, val code: String? = null) : SubfayException(message)
    /** The thing asked for does not exist (404). */
    class NotFound(message: String) : SubfayException(message)
    /** The API rejected the request's content (400). */
    class ValidationError(message: String, val code: String? = null) : SubfayException(message)
    /** The request clashed with an earlier one, e.g. a reused idempotency key (409). */
    class Conflict(message: String) : SubfayException(message)
    /** Too many requests (429). [retryAfterSeconds] when the server said. */
    class RateLimited(val retryAfterSeconds: Int?) : SubfayException("Too many requests.")
    /** A consume asked for more than the balance holds. */
    class InsufficientBalance(message: String) : SubfayException(message)
    class Timeout : SubfayException("The request timed out.")
    /** Called before [Subfay.configure]. */
    class NotConfigured : SubfayException("Subfay is not configured. Call Subfay.configure first.")
    /** Needs a customer; call [Subfay.identify] first. */
    class NotIdentified : SubfayException("No user is identified. Call Subfay.identify first.")
    /** Google Play could not run the purchase. [responseCode] is Play Billing's. */
    class StoreError(message: String, val responseCode: Int? = null) : SubfayException(message)
    /** A purchase of this product is already running. */
    class PurchaseInProgress : SubfayException("A purchase of this product is already in progress.")
    class Unknown(message: String) : SubfayException(message)

    internal val isTransient: Boolean
        get() = this is NetworkError || this is Timeout || this is ServerError || this is RateLimited
}
