package com.subfay.sdk

import android.content.Context

/** The default storage: a private SharedPreferences file. */
class SharedPreferencesStorage(context: Context) : SubfayStorage {
    private val prefs = context.applicationContext.getSharedPreferences("subfay_sdk", Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    override fun remove(key: String) { prefs.edit().remove(key).apply() }
}
