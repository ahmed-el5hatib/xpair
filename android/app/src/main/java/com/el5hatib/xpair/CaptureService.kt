package com.el5hatib.xpair

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject

/**
 * Foreground service that owns the whole session: screen capture, the TCP server and
 * discovery. Everything stops together when the user stops sharing.
 */
class CaptureService : Service(), MirrorServer.Listener {

    private var projection: MediaProjection? = null
    private var encoder: ScreenEncoder? = null
    private var server: MirrorServer? = null
    private var nsd: NsdAdvertiser? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastConfig: JSONObject? = null
    private var restartPending = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }

        startForegroundCompat(getString(R.string.notif_starting))

        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) {
            Log.w(TAG, "no projection permission")
            shutdown()
            return START_NOT_STICKY
        }

        if (encoder != null) return START_STICKY // already running

        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(code, data)
            if (mp == null) {
                Log.w(TAG, "media projection unavailable")
                shutdown()
                return START_NOT_STICKY
            }
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "projection stopped by the system")
                    shutdown()
                }
            }, handler)

            acquireLocks()

            val enc = ScreenEncoder(
                this,
                mp,
                onConfig = { json -> onEncoderConfig(json) },
                onFrame = { bytes, key -> server?.session?.sendVideo(Proto.VIDEO_FRAME, bytes, key) },
                onError = { msg ->
                    Log.e(TAG, "encoder error: $msg")
                    handler.post { shutdown() }
                }
            )
            encoder = enc
            enc.start()

            val srv = MirrorServer(this)
            srv.listener = this
            srv.start()
            server = srv

            nsd = NsdAdvertiser(this, Proto.DEFAULT_PORT).also { it.start() }

            registerDisplayListener()
            updateNotification(getString(R.string.notif_sharing))
        } catch (e: Exception) {
            Log.e(TAG, "failed to start", e)
            shutdown()
        }
        return START_STICKY
    }

    private fun onEncoderConfig(json: JSONObject) {
        lastConfig = json
        server?.pushConfig(json)
        server?.session?.let { pushState(it) }
    }

    // MirrorServer.Listener
    override fun onSessionChanged(session: MirrorServer.Session?) {
        handler.post {
            if (session == null) {
                updateNotification(getString(R.string.notif_waiting))
            } else {
                updateNotification(getString(R.string.notif_mirroring, session.peerName))
                pushState(session)
                lastConfig?.let { server?.pushConfig(it) }
                encoder?.requestKeyFrame()
            }
        }
    }

    override fun onInput(json: JSONObject) {
        ControlBridge.handle(json)
    }

    override fun onKeyframeRequest() {
        encoder?.requestKeyFrame()
    }

    override fun onPaired(name: String) {
        Log.i(TAG, "paired with $name")
        handler.post {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(
                PAIR_NOTIF_ID,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(getString(R.string.paired_title))
                    .setContentText(getString(R.string.paired_text, name))
                    .setAutoCancel(true)
                    .build()
            )
        }
    }

    private fun pushState(session: MirrorServer.Session) {
        val control = ControlBridge.active
        val state = JSONObject().apply {
            put("viewOnly", !control)
            put("controlAvailable", ControlBridge.available)
            put("controlEnabledByUser", ControlBridge.enabledByUser)
            put("width", lastConfig?.optInt("width") ?: 0)
            put("height", lastConfig?.optInt("height") ?: 0)
            put("rotation", lastConfig?.optInt("rotation") ?: 0)
            put("deviceName", Device.name())
            put("paired", true)
        }
        session.sendControl(Proto.STATE, state)
    }

    private fun registerDisplayListener() {
        val dm = getSystemService(DisplayManager::class.java)
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != android.view.Display.DEFAULT_DISPLAY) return
                if (restartPending) return
                restartPending = true
                handler.postDelayed({
                    restartPending = false
                    Log.i(TAG, "display changed, restarting encoder")
                    encoder?.restart()
                }, 600)
            }
        }
        dm.registerDisplayListener(l, handler)
        displayListener = l
    }

    private fun acquireLocks() {
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("xpair").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "multicast lock: ${e.message}")
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xpair:session").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "wake lock: ${e.message}")
        }
    }

    private fun shutdown() {
        Log.i(TAG, "shutting down")
        try {
            displayListener?.let { getSystemService(DisplayManager::class.java).unregisterDisplayListener(it) }
        } catch (e: Exception) {
        }
        displayListener = null
        try {
            nsd?.stop()
        } catch (e: Exception) {
        }
        nsd = null
        try {
            server?.stop()
        } catch (e: Exception) {
        }
        server = null
        try {
            encoder?.stop()
        } catch (e: Exception) {
        }
        encoder = null
        try {
            projection?.stop()
        } catch (e: Exception) {
        }
        projection = null
        try {
            multicastLock?.release()
        } catch (e: Exception) {
        }
        multicastLock = null
        try {
            wakeLock?.release()
        } catch (e: Exception) {
        }
        wakeLock = null
        instance = null
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        ch.description = getString(R.string.channel_desc)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, CaptureService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openPending())
            .addAction(0, getString(R.string.action_stop), stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun openPending(): PendingIntent = PendingIntent.getActivity(
        this,
        2,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun startForegroundCompat(text: String) {
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    companion object {
        private const val TAG = "XPAIR/Service"
        private const val CHANNEL = "xpair"
        private const val NOTIF_ID = 4101
        private const val PAIR_NOTIF_ID = 4102
        const val ACTION_STOP = "com.el5hatib.xpair.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        @Volatile
        private var instance: CaptureService? = null

        fun notifyControlChanged() {
            instance?.let { svc ->
                svc.handler.post {
                    svc.server?.session?.let { svc.pushState(it) }
                }
            }
        }

        fun isRunning(): Boolean = instance != null

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java).apply {
                putExtra(EXTRA_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }

        fun stop(ctx: Context) {
            try {
                ctx.startService(Intent(ctx, CaptureService::class.java).apply { action = ACTION_STOP })
            } catch (e: Exception) {
            }
        }
    }
}
