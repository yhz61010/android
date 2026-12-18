package com.leovp.demo.basiccomponents.examples.audio

import com.leovp.basenetty.framework.server.BaseNettyServer
import com.leovp.basenetty.framework.server.ServerConnectListener
import com.leovp.demo.basiccomponents.examples.audio.receiver.AudioReceiver
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.robolectric.util.ReflectionHelpers
import com.leovp.demo.basiccomponents.examples.audio.receiver.base.AudioReceiverWebSocketHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AudioReceiverHandshakeTest {
    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `only the first completed handshake may start the microphone`() {
        val server = mockk<BaseNettyServer>(relaxed = true)
        val started = mutableListOf<Channel>()
        val handler = AudioReceiverWebSocketHandler(server) { started += it }
        val ctx = mockk<ChannelHandlerContext>(relaxed = true)
        val first = mockk<Channel>(relaxed = true)
        val other = mockk<Channel>(relaxed = true)
        every { first.isActive } returns true
        every { other.isActive } returns true
        every { ctx.channel() } returns other
        handler.channelActive(ctx)
        assertTrue(started.isEmpty())
        val handshake = mockk<WebSocketServerProtocolHandler.HandshakeComplete>()
        every { ctx.channel() } returns first
        handler.userEventTriggered(ctx, handshake)
        every { ctx.channel() } returns other
        handler.userEventTriggered(ctx, handshake)
        assertEquals(listOf(first), started)
        assertTrue(handler.owns(first))
        assertFalse(handler.owns(other))
        verify(exactly = 1) { other.close() }

        val receiver = AudioReceiver()
        ReflectionHelpers.setField(receiver, "receiverHandler", handler)
        val listener = ReflectionHelpers.getField<ServerConnectListener<BaseNettyServer>>(
            receiver, "connectionListener"
        )
        listener.onClientDisconnected(server, other)
        assertFalse(receiver.isStopped)
        listener.onClientDisconnected(server, first)
        runBlocking {
            withTimeout(3_000) {
                while (!receiver.isStopped) delay(10)
            }
        }
    }
}
