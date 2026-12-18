package com.leovp.demo.basiccomponents.examples.sharescreen.master

import android.media.MediaCodec
import android.os.Looper
import com.leovp.basenetty.framework.server.BaseNettyServer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.koin.core.context.stopKoin
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class ScreenShareSessionTest {
    private val owner = mockk<MediaProjectionService>(relaxed = true)
    private val server = mockk<BaseNettyServer>(relaxed = true)
    private val first = mockk<Channel>(relaxed = true)
    private val second = mockk<Channel>(relaxed = true)
    private val commands = mutableListOf<String>()
    private val sent = mutableListOf<Int>()
    private var ended = 0
    private val session = ScreenShareSession(owner, { commands += it }, { _, _, _ -> }, { ended++ })

    @After
    fun tearDown() {
        stopKoin()
    }

    @Before
    fun setUp() {
        every { owner.isSharing } returns true
        every { owner.vpsSpsPps } returns byteArrayOf(1)
        every { first.isActive } returns true
        every { second.isActive } returns true
    }

    private fun connect(channel: Channel) {
        session.onHandshake(channel) { _, command, _ ->
            sent += command
            true
        }
    }

    @Test
    fun `only the first completed handshake owns the session`() {
        session.onClientConnected(server, second)
        session.onReceivedData(server, second, "before")
        session.onClientConnected(server, first)
        val handler = ScreenShareMasterActivity.WebSocketServerHandler(server) { channel, _ ->
            connect(channel)
        }
        val ctx = mockk<ChannelHandlerContext>(relaxed = true)
        every { ctx.channel() } returns first
        handler.userEventTriggered(ctx, mockk<WebSocketServerProtocolHandler.HandshakeComplete>())
        connect(second)
        session.onClientDisconnected(server, second)
        session.onReceivedData(server, second, "denied")
        session.onReceivedData(server, first, "allowed")
        shadowOf(Looper.getMainLooper()).idle()
        verify(exactly = 1) { second.close() }
        assertEquals(listOf("allowed"), commands)
        assertEquals(0, ended)

        session.onReceivedData(server, first, "queued")
        session.onClientDisconnected(server, first)
        session.onCaptureStopped()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("allowed"), commands)
        assertEquals(1, ended)
    }

    @Test
    fun `configuration can arrive after handshake and must precede video`() {
        every { owner.vpsSpsPps } returns null
        connect(first)
        session.onUpdate(byteArrayOf(1), 0, 1)
        assertEquals(emptyList<Int>(), sent)
        every { owner.vpsSpsPps } returns byteArrayOf(7)
        session.onUpdate(byteArrayOf(7), MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 2)
        session.onUpdate(byteArrayOf(3), 0, 3)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(listOf(1, 2), sent)
        verify(exactly = 1) { owner.triggerIFrame() }
        assertEquals(0, ended)
    }

    @Test
    fun `missing configuration expires without sending video`() {
        every { owner.vpsSpsPps } returns null
        connect(first)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(1, ended)
        assertEquals(emptyList<Int>(), sent)
    }

    @Test
    fun `revocation prevents queued commands and frames before main thread cleanup`() {
        connect(first)
        session.onReceivedData(server, first, "queued")
        every { owner.isSharing } returns false
        session.onUpdate(byteArrayOf(2), 0, 0)
        shadowOf(Looper.getMainLooper()).idle()
        verify(exactly = 0) { owner.triggerIFrame() }
        assertEquals(emptyList<String>(), commands)
        assertEquals(listOf(1), sent)
    }
}
