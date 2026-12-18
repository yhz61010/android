package com.leovp.demo.basiccomponents.examples

import io.netty.buffer.Unpooled
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaSocketFrameTest {
    @Test
    fun `payload is copied from the current reader index without retaining the frame`() {
        val bytes = Unpooled.buffer().writeByte(0).writeIntLE(4).writeBytes(byteArrayOf(7, 1, 8, 9))
        bytes.skipBytes(1)
        val frame = BinaryWebSocketFrame(bytes)
        val result = try {
            checkNotNull(readMediaFrame(frame))
        } finally {
            frame.release()
        }
        assertEquals(0, frame.refCnt())
        assertEquals(7, result.command)
        assertContentEquals(byteArrayOf(8, 9), result.payload)
    }

    @Test
    fun `malformed frames do not retain buffers or dispatch partial data`() {
        val frames = listOf(
            BinaryWebSocketFrame(Unpooled.buffer().writeIntLE(2)),
            BinaryWebSocketFrame(Unpooled.buffer().writeIntLE(7).writeShort(1)),
            TextWebSocketFrame("invalid")
        )
        for (frame in frames) {
            try {
                assertNull(readMediaFrame(frame))
            } finally {
                frame.release()
            }
            assertEquals(0, frame.refCnt())
        }
    }
}
