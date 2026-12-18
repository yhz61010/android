package com.leovp.demo.basiccomponents.examples.sharescreen.master

import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import com.leovp.basenetty.framework.server.BaseNettyServer
import com.leovp.basenetty.framework.server.ServerConnectListener
import com.leovp.log.LogContext
import io.netty.channel.Channel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

/** One consent, one server and one client. Never reuse a session after revocation. */
internal class ScreenShareSession(
    private val owner: MediaProjectionService,
    private val onCommand: (String) -> Unit,
    private val onProgress: (Int, Int, Long) -> Unit,
    private val onEnd: (ScreenShareSession) -> Unit,
) : ScreenDataUpdateListener,
    ServerConnectListener<BaseNettyServer> {
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean()
    private val active get() = !closed.get() && owner.isSharing
    @Volatile
    private var client: Channel? = null
    @Volatile
    private var configured = false
    private var sender: ((Channel, Int, ByteArray) -> Boolean)? = null

    suspend fun serve() {
        if (!active) return
        val server = ScreenShareMasterActivity.WebSocketServer(PORT, this)
        try {
            val handler = ScreenShareMasterActivity.WebSocketServerHandler(server, ::onHandshake)
            server.initHandler(handler)
            if (!active) return
            server.startServer()
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { server.stopServer() }
        }
    }

    override fun onStarted(netty: BaseNettyServer) = Unit

    override fun onStopped() = onCaptureStopped()

    override fun onStartFailed(netty: BaseNettyServer, code: Int, msg: String?) {
        LogContext.log.w(TAG, "Server start failed: $code $msg")
        onCaptureStopped()
    }

    override fun onClientConnected(netty: BaseNettyServer, clientChannel: Channel) {
        // TCP activation precedes WebSocket upgrade and confers no control rights.
        if (!active) clientChannel.close()
    }

    @Synchronized
    fun onHandshake(channel: Channel, send: (Channel, Int, ByteArray) -> Boolean) {
        if (!active || client != null || !channel.isActive) {
            channel.close()
            return
        }
        sender = send
        client = channel
        if (!sendConfiguration(channel)) {
            main.postDelayed({
                if (!configured && owns(channel)) onCaptureStopped()
            }, CONFIG_TIMEOUT_MS)
        }
    }

    private fun owns(channel: Channel) = active && client === channel && channel.isActive

    // Handshake and codec delivery are serialized so video never overtakes its configuration.
    private fun sendConfiguration(channel: Channel): Boolean {
        val config = owner.vpsSpsPps?.takeIf { it.isNotEmpty() } ?: return false
        val command = ScreenShareMasterActivity.CMD_GRAPHIC_CSD
        if (!owns(channel) || sender?.invoke(channel, command, config) != true) {
            onCaptureStopped()
            return false
        }
        configured = true
        main.post { if (owns(channel)) owner.triggerIFrame() }
        return true
    }

    @Synchronized
    override fun onUpdate(data: ByteArray, flags: Int, presentationTimeUs: Long) {
        val channel = client ?: return
        if (!owns(channel)) return
        if (!configured) {
            if (!sendConfiguration(channel)) return
            if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        }
        if (sender?.invoke(channel, ScreenShareMasterActivity.CMD_GRAPHIC_DATA, data) != true) {
            onCaptureStopped()
            return
        }
        val size = data.size
        main.post { if (owns(channel)) onProgress(size, flags, presentationTimeUs) }
    }

    override fun onReceivedData(
        netty: BaseNettyServer,
        clientChannel: Channel,
        data: Any?,
        action: Int,
    ) {
        if (!owns(clientChannel) || data !is String) return
        main.post {
            if (owns(clientChannel)) onCommand(data)
        }
    }

    override fun onClientDisconnected(netty: BaseNettyServer, clientChannel: Channel) {
        if (client === clientChannel) onCaptureStopped()
    }

    override fun onCaptureStopped() {
        if (!closed.compareAndSet(false, true)) return
        main.removeCallbacksAndMessages(null)
        main.post { onEnd(this) }
        client?.close()
    }

    private companion object {
        const val TAG = "ScreenShareSession"
        const val PORT = 10086
        const val CONFIG_TIMEOUT_MS = 5_000L
    }
}
