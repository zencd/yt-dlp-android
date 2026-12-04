package com.pasza.ytdlp.web

import android.content.Context
import androidx.core.content.edit
import java.security.SecureRandom

/** Password and small preferences for the local REST server. */
object WebServerSettings {
    const val MIN_PASSWORD_LENGTH = 4

    private const val PREFS = "app_state"
    private const val KEY_PASSWORD = "web_server_password"
    private val random = SecureRandom()

    fun password(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_PASSWORD, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = generatePassword()
        prefs.edit { putString(KEY_PASSWORD, generated) }
        return generated
    }

    fun setPassword(context: Context, value: String): Boolean {
        val clean = value.trim()
        if (clean.length < MIN_PASSWORD_LENGTH) return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { putString(KEY_PASSWORD, clean) }
        return true
    }

    fun generatePassword(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
