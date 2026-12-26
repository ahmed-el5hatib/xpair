package com.el5hatib.xpair

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Accepts desktop connections, runs the pairing handshake and carries the session.
 * Only one desktop is mirrored at a time; a new connection replaces the old one.
 */
class MirrorServer(private val ctx: Context, private val port: Int = Proto.DEFAULT_PORT) {

    interface Listener {
        fun onSessionChanged(session: Session?)
        fun onInput(json: JSONObject)
        fun onKeyframeRequest()
        fun onPaired(name: String)
    }

    var listener: Listener? = null

    @Volatile
    var session: Session? = null
        private set

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val store = PairingStore(ctx)
    private val deviceId = Device.id(ctx)
    private val deviceName = Device.name()

    fun start() {
        if (serverSocket != null) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        serverSocket = ss
        acceptThread = Thread({ acceptLoop(ss) }, "xpair-accept").also { it.start() }
        Log.i(TAG, "listening on $port")
    }

    fun stop() {
        try {
            serverSocket?.close()
        } catch (e: Exception) {
        }
        serverSocket = null
        session?.close()
        session = null
    }

    fun pushConfig(json: JSONObject) {
        session?.sendVideo(Proto.VIDEO_CONFIG, json.toString().toByteArray(Charsets.UTF_8), false)
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (e: Exception) {
                return
            }
            Thread({ handle(socket) }, "xpair-conn").start()
        }
    }

    private fun handle(socket: Socket) {
        var active: Session? = null
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 20000
            val input = FrameReader(DataInputStream(BufferedInputStream(socket.getInputStream(), 1 shl 16)))
            val raw = FrameWriter(DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 1 shl 16)))

            val hello = input.next() ?: return
            if (hello.type != Proto.HELLO) {
                raw.write(Proto.ERROR, errorJson("expected HELLO"))
                return
            }
            val hj = JSONObject(String(hello.body, Charsets.UTF_8))
            if (hj.optInt("v") != Proto.VERSION) {
                raw.write(Proto.ERROR, errorJson("protocol version mismatch, update both sides"))
                return
            }
            val clientId = hj.optString("deviceId")
            val clientName = hj.optString("name").ifEmpty { "Computer" }
            if (clientId.isEmpty()) {
                raw.write(Proto.ERROR, errorJson("missing device id"))
                return
            }
            val clientNonce = runCatching { Crypto.unhex(hj.optString("nonce")) }.getOrNull()
            if (clientNonce == null || clientNonce.size != 32) {
                raw.write(Proto.ERROR, errorJson("bad nonce"))
                return
            }

            val serverNonce = Crypto.random(32)
            val existing = store.secret(clientId)
            raw.write(
                Proto.CHALLENGE,
                JSONObject().apply {
                    put("v", Proto.VERSION)
                    put("deviceId", deviceId)
                    put("name", deviceName)
                    put("platform", "android")
                    put("nonce", Crypto.hex(serverNonce))
                    put("known", existing != null)
                }.toString().toByteArray(Charsets.UTF_8)
            )

            val secret: ByteArray = if (existing != null) {
                existing
            } else {
                val fresh = Crypto.random(32)
                raw.write(
                    Proto.PAIR_OFFER,
                    JSONObject().apply {
                        put("secret", Base64.encodeToString(fresh, Base64.NO_WRAP))
                    }.toString().toByteArray(Charsets.UTF_8)
                )
                store.put(clientId, fresh, clientName)
                listener?.onPaired(clientName)
                fresh
            }

            val authFrame = input.next() ?: return
            if (authFrame.type != Proto.AUTH) {
                raw.write(Proto.ERROR, errorJson("expected AUTH"))
                return
            }
            val claimed = runCatching {
                Crypto.unhex(JSONObject(String(authFrame.body, Charsets.UTF_8)).optString("mac"))
            }.getOrNull()
            val expected = Crypto.hmac(
                secret,
                "xpair-client".toByteArray(Charsets.UTF_8),
                clientNonce,
                serverNonce
            )
            if (claimed == null || !MessageDigest.isEqual(expected, claimed)) {
                raw.write(Proto.ERROR, errorJson("authentication failed: this desktop is not paired, remove the pairing on the phone to pair again"))
                return
            }

            val salt = Crypto.random(16)
            raw.write(
                Proto.AUTH_OK,
                JSONObject().apply {
                    put(
                        "mac",
                        Crypto.hex(
                            Crypto.hmac(
                                secret,
                                "xpair-server".toByteArray(Charsets.UTF_8),
                                serverNonce,
                                clientNonce
                            )
                        )
                    )
                    put("salt", Crypto.hex(salt))
                }.toString().toByteArray(Charsets.UTF_8)
            )

            val sessionKey = Crypto.hkdf(secret, salt, "xpair-v1-session")
            socket.soTimeout = 0
            val s = Session(socket, clientId, clientName, sessionKey)
            active = s
            session?.close()
            session = s
            listener?.onSessionChanged(s)

            while (s.alive) {
                val f = input.next() ?: break
                when (f.type) {
                    Proto.INPUT -> {
                        val plain = Crypto.gcmOpen(sessionKey, f.body) ?: continue
                        val json = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull()
                            ?: continue
                        listener?.onInput(json)
                    }
                    Proto.REQUEST_KEYFRAME -> listener?.onKeyframeRequest()
                    Proto.PING -> s.sendControl(Proto.PONG, JSONObject())
                    Proto.BYE -> break
                    else -> Unit
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "connection ended: ${e.message}")
        } finally {
            active?.close()
            if (session === active) {
                session = null
                listener?.onSessionChanged(null)
            }
            try {
                socket.close()
            } catch (e: Exception) {
            }
        }
    }

    private fun errorJson(msg: String) = JSONObject().apply { put("message", msg) }
        .toString().toByteArray(Charsets.UTF_8)

    /** One authenticated desktop connection. Frames are encrypted and written on a writer thread. */
    inner class Session(
        private val socket: Socket,
        val peerId: String,
        val peerName: String,
        private val sessionKey: ByteArray
    ) {
        private val out = FrameWriter(DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 1 shl 16)))
        private val queue = ArrayBlockingQueue<Pair<Int, ByteArray>>(300)

        @Volatile
        var alive = true
            private set

        private var counter = 0L
        private val writer = Thread({ writeLoop() }, "xpair-writer").also { it.start() }

        fun sendControl(type: Int, json: JSONObject) {
            enqueue(type, Crypto.gcmSeal(sessionKey, json.toString().toByteArray(Charsets.UTF_8)))
        }

        fun sendVideo(type: Int, data: ByteArray, keyFrame: Boolean) {
            val c = synchronized(this) {
                counter += 1
                counter
            }
            val plain = ByteArray(1 + data.size)
            plain[0] = if (keyFrame) 1 else 0
            System.arraycopy(data, 0, plain, 1, data.size)
            val enc = Crypto.ctr(sessionKey, c, plain)
            val body = ByteArray(8 + enc.size)
            for (i in 0 until 8) body[i] = ((c ushr (56 - 8 * i)) and 0xFF).toByte()
            System.arraycopy(enc, 0, body, 8, enc.size)
            enqueue(type, body)
        }

        private fun enqueue(type: Int, body: ByteArray) {
            if (!alive) return
            if (!queue.offer(type to body)) {
                // A desktop that cannot keep up would corrupt the H.264 reference chain,
                // so the session is dropped instead of frames being silently lost.
                Log.w(TAG, "output backlog, closing session")
                close()
            }
        }

        private fun writeLoop() {
            while (alive) {
                val item = try {
                    queue.poll(500, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    return
                } ?: continue
                try {
                    out.write(item.first, item.second)
                } catch (e: Exception) {
                    close()
                    return
                }
            }
        }

        fun close() {
            if (!alive) return
            alive = false
            try {
                socket.close()
            } catch (e: Exception) {
            }
            writer.interrupt()
            if (session === this) {
                session = null
                listener?.onSessionChanged(null)
            }
        }
    }

    companion object {
        private const val TAG = "XPAIR/Server"
    }
}
