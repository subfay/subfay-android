package com.subfay.sdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One HTTP request, as the SDK sends it. */
data class HttpRequest(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

data class HttpResponse(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

/** Sends one HTTP request. The default uses OkHttp; tests pass a fake. */
interface HttpTransport {
    suspend fun send(request: HttpRequest): HttpResponse
}

internal class OkHttpTransport(timeoutMillis: Long) : HttpTransport {
    private val client = OkHttpClient.Builder()
        .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    override suspend fun send(request: HttpRequest): HttpResponse {
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        val body = request.body?.toRequestBody("application/json; charset=utf-8".toMediaType())
        builder.method(request.method, body ?: if (request.method == "POST" || request.method == "PATCH") ByteArray(0).toRequestBody() else null)
        val call = client.newCall(builder.build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val text = try { it.body?.string() ?: "" } catch (e: IOException) {
                            cont.resumeWithException(e); return
                        }
                        val headers = it.headers.names().associateWith { name -> it.header(name) ?: "" }
                        cont.resume(HttpResponse(it.code, text, headers))
                    }
                }
            })
        }
    }
}

/**
 * The HTTP layer. Every request carries the publishable key and the device id
 * the customer token is bound to; customer calls also carry the token.
 */
internal class ApiClient(
    private val apiKey: String,
    baseURL: String,
    private val transport: HttpTransport,
) {
    private val baseURL = baseURL.trimEnd('/')
    @Volatile var token: String? = null
    @Volatile var deviceId: String? = null

    /** The payload: a JSONObject, a JSONArray, or null for an empty answer. */
    suspend fun send(method: String, path: String, body: JSONObject? = null, customer: Boolean): Any? {
        val token = this.token
        if (customer && token.isNullOrEmpty()) throw SubfayException.NotIdentified()

        val headers = linkedMapOf(
            "X-API-Key" to apiKey,
            "Accept" to "application/json",
            "User-Agent" to "Subfay-Android/$SDK_VERSION",
        )
        deviceId?.takeIf { it.isNotEmpty() }?.let { headers["X-Device-Id"] = it }
        if (customer) headers["Authorization"] = "Bearer $token"
        if (body != null) headers["Content-Type"] = "application/json"

        val response = try {
            withContext(Dispatchers.IO) { transport.send(HttpRequest(method, baseURL + path, headers, body?.toString())) }
        } catch (e: SubfayException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw SubfayException.Timeout()
        } catch (e: IOException) {
            throw SubfayException.NetworkError(e.message ?: "Network error")
        }

        val parsed: Any? = response.body.takeIf { it.isNotBlank() }?.let {
            try { JSONTokener(it).nextValue() } catch (e: Exception) { null }
        }
        val envelope = parsed as? JSONObject
        if (response.status !in 200..299) throw error(response, envelope)
        if (response.body.isBlank()) return null

        // Most endpoints answer { success, data }; a few send the payload bare.
        if (envelope != null && (envelope.has("success") || envelope.has("data"))) {
            val data = envelope.opt("data")
            return if (data == null || data == JSONObject.NULL) null else data
        }
        return parsed ?: throw SubfayException.ServerError(response.status, "Unexpected response.")
    }

    suspend fun obj(method: String, path: String, body: JSONObject? = null, customer: Boolean): JSONObject? =
        send(method, path, body, customer) as? JSONObject

    suspend fun array(method: String, path: String, customer: Boolean): JSONArray? =
        send(method, path, null, customer) as? JSONArray

    companion object {
        fun error(response: HttpResponse, envelope: JSONObject?): SubfayException {
            val status = response.status
            val message = envelope?.str("error") ?: envelope?.str("message") ?: "Request failed with status $status."
            val code = envelope?.str("errorCode")
            return when (status) {
                400 -> if (code == "INSUFFICIENT_BALANCE" || message.contains("insufficient balance", ignoreCase = true)) {
                    SubfayException.InsufficientBalance(message)
                } else {
                    SubfayException.ValidationError(message, code)
                }
                401 -> SubfayException.AuthenticationError(message)
                403 -> SubfayException.Forbidden(message, code)
                404 -> SubfayException.NotFound(message)
                409 -> SubfayException.Conflict(message)
                429 -> SubfayException.RateLimited(
                    response.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.trim()?.toIntOrNull())
                else -> SubfayException.ServerError(status, message)
            }
        }
    }
}
