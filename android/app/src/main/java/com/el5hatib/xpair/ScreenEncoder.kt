package com.el5hatib.xpair

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.view.Surface
import org.json.JSONObject

/**
 * Hardware H.264 capture: MediaProjection into a VirtualDisplay, encoded by
 * MediaCodec from its input surface. Output is Annex B, handed to [onFrame].
 */
class ScreenEncoder(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val onConfig: (JSONObject) -> Unit,
    private val onFrame: (ByteArray, Boolean) -> Unit,
    private val onError: (String) -> Unit
) {
    private var codec: MediaCodec? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    private var width = 0
    private var height = 0
    private var rotation = 0

    fun start() {
        if (running) return
        running = true
        build()
    }

    fun restart() {
        if (!running) return
        teardown()
        build()
    }

    fun stop() {
        running = false
        teardown()
    }

    fun requestKeyFrame() {
        val c = codec ?: return
        try {
            c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (e: Exception) {
            Log.w(TAG, "requestKeyFrame failed: ${e.message}")
        }
    }

    private fun targetSize(): Triple<Int, Int, Int> {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val mode = display.mode
        var w = mode.physicalWidth
        var h = mode.physicalHeight
        val rot = display.rotation
        if (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270) {
            val t = w
            w = h
            h = t
        }
        val maxEdge = 1600f
        val scale = minOf(1f, maxEdge / maxOf(w, h).toFloat())
        var ow = align16((w * scale).toInt())
        var oh = align16((ow.toFloat() * h / w).toInt())
        if (ow < 16) ow = 16
        if (oh < 16) oh = 16
        return Triple(ow, oh, rot)
    }

    private fun align16(v: Int): Int = ((v + 8) / 16) * 16

    private fun build() {
        try {
            val (w, h, rot) = targetSize()
            width = w
            height = h
            rotation = rot
            val bitrate = (w * h * 5).coerceIn(2_000_000, 16_000_000)
            val dpi = ctx.resources.displayMetrics.densityDpi

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                )
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000L)
            }

            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                // Some encoders reject the repeat-previous-frame hint; retry without it.
                format.removeKey(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER)
                c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val surface = c.createInputSurface()
            c.start()
            codec = c

            virtualDisplay = projection.createVirtualDisplay(
                "xpair",
                w,
                h,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null
            )

            thread = Thread({ drainLoop(c) }, "xpair-encoder").also { it.start() }
            Log.i(TAG, "encoder started ${w}x$h rot=$rot bitrate=$bitrate")
        } catch (e: Exception) {
            Log.e(TAG, "encoder start failed", e)
            onError(e.message ?: "capture failed")
            teardown()
        }
    }

    private fun drainLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var configSent = false
        while (running && codec === c) {
            try {
                when (val idx = c.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = c.outputFormat
                        val csd0 = f.getByteBuffer("csd-0")?.let { buf ->
                            ByteArray(buf.remaining()).also { buf.get(it) }
                        }
                        val csd1 = f.getByteBuffer("csd-1")?.let { buf ->
                            ByteArray(buf.remaining()).also { buf.get(it) }
                        }
                        val json = JSONObject().apply {
                            put("codec", "avc1")
                            put("width", width)
                            put("height", height)
                            put("rotation", rotationDegrees(rotation))
                            put("sps", csd0?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")
                            put("pps", csd1?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")
                        }
                        configSent = true
                        onConfig(json)
                    }

                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit

                    else -> {
                        if (idx >= 0) {
                            val buf = c.getOutputBuffer(idx)
                            if (buf != null && info.size > 0) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                val data = ByteArray(info.size)
                                buf.get(data)
                                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                                if (configSent) onFrame(data, key)
                            }
                            c.releaseOutputBuffer(idx, false)
                        }
                    }
                }
            } catch (e: IllegalStateException) {
                break
            } catch (e: Exception) {
                Log.w(TAG, "drain error: ${e.message}")
                break
            }
        }
    }

    private fun rotationDegrees(r: Int): Int = when (r) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun teardown() {
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
        }
        virtualDisplay = null
        try {
            codec?.stop()
        } catch (e: Exception) {
        }
        try {
            codec?.release()
        } catch (e: Exception) {
        }
        codec = null
        thread = null
    }

    companion object {
        private const val TAG = "XPAIR/Encoder"
    }
}
