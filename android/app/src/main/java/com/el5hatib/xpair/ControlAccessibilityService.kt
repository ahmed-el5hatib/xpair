package com.el5hatib.xpair

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs

/**
 * Injects touches into whatever is on screen. Android's accessibility API dispatches
 * a whole gesture at once, so pointer events arriving from the desktop are collected
 * here and replayed as one stroke on release.
 */
class ControlAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        ControlBridge.attach(this)
        CaptureService.notifyControlChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        ControlBridge.attach(null)
        CaptureService.notifyControlChanged()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ControlBridge.attach(null)
        CaptureService.notifyControlChanged()
        super.onDestroy()
    }
}

object ControlBridge {
    @Volatile
    private var service: ControlAccessibilityService? = null

    @Volatile
    var enabledByUser: Boolean = true

    private val lock = Any()
    private var path: Path? = null
    private var startTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false

    fun attach(s: ControlAccessibilityService?) {
        service = s
    }

    val available: Boolean get() = service != null
    val active: Boolean get() = available && enabledByUser

    fun isEnabled(ctx: Context): Boolean {
        val expected = ComponentName(ctx, ControlAccessibilityService::class.java)
        val raw = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return raw.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }

    fun handle(json: org.json.JSONObject) {
        if (!active) return
        val x = json.optDouble("x", 0.5).toFloat()
        val y = json.optDouble("y", 0.5).toFloat()
        when (json.optString("kind")) {
            "touch" -> onTouch(json.optString("action"), x, y)
            "key" -> onKey(json.optString("key"))
            "scroll" -> onScroll(x, y, json.optDouble("dy", -0.3).toFloat())
        }
    }

    private fun px(x: Float, y: Float): Pair<Float, Float> {
        val svc = service ?: return 0f to 0f
        val dm = svc.resources.displayMetrics
        val sx = (x * dm.widthPixels).coerceIn(1f, dm.widthPixels - 2f)
        val sy = (y * dm.heightPixels).coerceIn(1f, dm.heightPixels - 2f)
        return sx to sy
    }

    private fun onTouch(action: String, x: Float, y: Float) {
        val svc = service ?: return
        val (sx, sy) = px(x, y)
        synchronized(lock) {
            when (action) {
                "down" -> {
                    path = Path().apply { moveTo(sx, sy) }
                    startTime = SystemClock.uptimeMillis()
                    lastX = sx
                    lastY = sy
                    moved = false
                }
                "move" -> {
                    val p = path ?: return
                    if (abs(sx - lastX) >= 3f || abs(sy - lastY) >= 3f) {
                        p.lineTo(sx, sy)
                        lastX = sx
                        lastY = sy
                        moved = true
                    }
                }
                "up" -> {
                    val p = path ?: return
                    p.lineTo(sx, sy)
                    val elapsed = (SystemClock.uptimeMillis() - startTime).toInt()
                    val duration = if (moved) elapsed.coerceIn(24, 8000) else 60
                    dispatch(svc, p, duration)
                    path = null
                    moved = false
                }
            }
        }
    }

    private fun onScroll(x: Float, y: Float, dy: Float) {
        val svc = service ?: return
        val (sx, sy) = px(x, y)
        val screenH = svc.resources.displayMetrics.heightPixels
        val end = (sy + dy * screenH).coerceIn(1f, screenH - 2f)
        val p = Path().apply {
            moveTo(sx, sy)
            lineTo(sx, end)
        }
        dispatch(svc, p, 220)
    }

    private fun onKey(key: String) {
        val svc = service ?: return
        val action = when (key) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "lock" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return
        }
        try {
            svc.performGlobalAction(action)
        } catch (e: Exception) {
            // Older platforms lack some actions; ignore rather than kill the session.
        }
    }

    private fun dispatch(svc: ControlAccessibilityService, p: Path, durationMs: Int) {
        try {
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, durationMs.toLong().coerceIn(1, 20000)))
                .build()
            svc.dispatchGesture(gesture, null, null)
        } catch (e: Exception) {
            // A rejected gesture must never take the session down.
        }
    }
}
