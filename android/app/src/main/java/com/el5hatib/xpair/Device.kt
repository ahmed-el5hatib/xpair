package com.el5hatib.xpair

import android.content.Context
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

object Device {
    private const val PREFS = "xpair"
    private const val KEY_ID = "device_id"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun id(ctx: Context): String {
        val p = prefs(ctx)
        var id = p.getString(KEY_ID, null)
        if (id == null) {
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
            p.edit().putString(KEY_ID, id).apply()
        }
        return id
    }

    fun name(): String {
        val model = Build.MODEL ?: "Android"
        return model.trim().ifEmpty { "Android" }
    }

    /** First non-loopback IPv4 address, for the "connect by IP" fallback. */
    fun ipAddress(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces().toList()
            for (nif in ifaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }
}
