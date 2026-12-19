package com.altam.ledgerimport

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** تخزين مشفّر على الجهاز فقط لمفتاح Supabase؛ لا يظهر في الواجهة ولا يُرفع لأي مكان. */
class SecureStore(context: Context) {
    private val sp = EncryptedSharedPreferences.create(
        context,
        "secure_settings",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    var url: String
        get() = sp.getString("url", DEFAULT_URL) ?: DEFAULT_URL
        set(v) = sp.edit().putString("url", v.trim()).apply()

    var key: String
        get() = sp.getString("key", "") ?: ""
        set(v) = sp.edit().putString("key", v.trim()).apply()

    var accessCode: String
        get() = sp.getString("access_code", "") ?: ""
        set(v) = sp.edit().putString("access_code", v.trim()).apply()

    var sessionToken: String
        get() = sp.getString("session_token", "") ?: ""
        set(v) = sp.edit().putString("session_token", v.trim()).apply()

    companion object {
        const val DEFAULT_URL = "https://ydzmvcqpudymulwxftly.supabase.co"
    }
}
