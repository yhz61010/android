package com.leovp.demo.basiccomponents.examples

import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame

/** The Netty inbound handler owns the frame. Only the copied payload may escape its callback. */
internal class MediaSocketFrame(val command: Int, val payload: ByteArray)

internal fun readMediaFrame(message: Any): MediaSocketFrame? {
    val frame = message as? BinaryWebSocketFrame ?: return null
    val buffer = frame.content()
    if (!frame.isFinalFragment || buffer.readableBytes() < 6) return null
    val start = buffer.readerIndex()
    val length = buffer.getIntLE(start)
    if (length != buffer.readableBytes() - 4) return null
    val command = buffer.getUnsignedByte(start + 4).toInt()
    val payload = ByteArray(length - 2)
    buffer.getBytes(start + 6, payload)
    return MediaSocketFrame(command, payload)
}
