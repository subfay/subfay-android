package com.subfay.sdk

/** Where the session (customer token, last entitlements, device id) is kept. */
interface SubfayStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** Keeps nothing across launches. For tests. */
class MemoryStorage : SubfayStorage {
    private val values = HashMap<String, String>()
    @Synchronized override fun getString(key: String): String? = values[key]
    @Synchronized override fun putString(key: String, value: String) { values[key] = value }
    @Synchronized override fun remove(key: String) { values.remove(key) }
}
