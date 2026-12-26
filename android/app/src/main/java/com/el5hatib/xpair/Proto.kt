package com.el5hatib.xpair

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

/**
 * Wire protocol constants and frame helpers. See PROTOCOL.md at the repo root.
 */
object Proto {
    const val VERSION = 1
    const val DEFAULT_PORT = 47821
    const val SERVICE_TYPE = "_xpair._tcp"
    const val MAX_FRAME = 8 * 1024 * 1024

    const val HELLO = 0x01
    const val CHALLENGE = 0x02
    const val PAIR_OFFER = 0x03
    const val AUTH = 0x04
    const val AUTH_OK = 0x05
    const val ERROR = 0x06
    const val BYE = 0x07
    const val STATE = 0x10
    const val VIDEO_CONFIG = 0x11
    const val VIDEO_FRAME = 0x12
    const val REQUEST_KEYFRAME = 0x13
    const val INPUT = 0x20
    const val PING = 0x30
    const val PONG = 0x31
}

class Frame(val type: Int, val body: ByteArray)

class FrameReader(private val input: DataInputStream) {
    /** Returns null at a clean end of stream. */
    fun next(): Frame? {
        val len = try {
            input.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (len < 1 || len > Proto.MAX_FRAME) throw IllegalStateException("bad frame length $len")
        val type = input.readUnsignedByte()
        val body = ByteArray(len - 1)
        input.readFully(body)
        return Frame(type, body)
    }
}

class FrameWriter(private val out: DataOutputStream) {
    fun write(type: Int, body: ByteArray) {
        out.writeInt(body.size + 1)
        out.writeByte(type)
        out.write(body)
        out.flush()
    }
}
