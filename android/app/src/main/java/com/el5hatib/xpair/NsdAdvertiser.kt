package com.el5hatib.xpair

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/** Publishes the phone on the LAN so the desktop finds it without typing an address. */
class NsdAdvertiser(private val ctx: Context, private val port: Int) {
    private var nsd: NsdManager? = null

    fun start() {
        if (nsd != null) return
        try {
            val manager = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            val info = NsdServiceInfo().apply {
                serviceName = "XPAIR ${Device.name()}"
                serviceType = Proto.SERVICE_TYPE
                setPort(port)
                setAttribute("id", Device.id(ctx))
                setAttribute("name", Device.name())
                setAttribute("v", Proto.VERSION.toString())
            }
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    Log.i(TAG, "advertising as ${info.serviceName}")
                }

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "registration failed: $errorCode")
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            })
            nsd = manager
        } catch (e: Exception) {
            Log.w(TAG, "could not advertise: ${e.message}")
        }
    }

    fun stop() {
        try {
            nsd?.unregisterService(object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = Unit
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            })
        } catch (e: Exception) {
        }
        nsd = null
    }

    companion object {
        private const val TAG = "XPAIR/Nsd"
    }
}
