package com.el5hatib.xpair

import android.content.Context
import android.util.Base64
import org.json.JSONObject

/**
 * Remembers paired desktops: device id -> shared secret. Stored in private
 * SharedPreferences, so it never leaves the phone.
 */
class PairingStore(ctx: Context) {
    private val p = Device.prefs(ctx)
    private val key = "pairings"

    private fun read(): JSONObject {
        val raw = p.getString(key, null) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    fun secret(deviceId: String): ByteArray? {
        val o = read().optJSONObject(deviceId) ?: return null
        val s = o.optString("secret", "")
        if (s.isEmpty()) return null
        return try {
            Base64.decode(s, Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    fun name(deviceId: String): String? = read().optJSONObject(deviceId)?.optString("name")

    fun devices(): List<Pair<String, String>> {
        val o = read()
        return o.keys().asSequence().map { it to (o.optJSONObject(it)?.optString("name") ?: "") }.toList()
    }

    fun put(deviceId: String, secret: ByteArray, name: String) {
        val o = read()
        o.put(deviceId, JSONObject().apply {
            put("secret", Base64.encodeToString(secret, Base64.NO_WRAP))
            put("name", name)
            put("pairedAt", System.currentTimeMillis())
        })
        p.edit().putString(key, o.toString()).apply()
    }

    fun remove(deviceId: String) {
        val o = read()
        o.remove(deviceId)
        p.edit().putString(key, o.toString()).apply()
    }

    fun clear() = p.edit().remove(key).apply()
}
