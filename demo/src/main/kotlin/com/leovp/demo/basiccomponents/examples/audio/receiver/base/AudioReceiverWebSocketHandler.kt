package com.leovp.demo.basiccomponents.examples.audio.receiver.base

import com.leovp.androidbase.utils.ByteUtil
import com.leovp.basenetty.framework.server.BaseNettyServer
import com.leovp.basenetty.framework.server.BaseServerChannelInboundHandler
import com.leovp.bytes.asByteAndForceToBytes
import com.leovp.bytes.toBytesLE
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler
import java.util.concurrent.atomic.AtomicReference
import com.leovp.demo.basiccomponents.examples.readMediaFrame

/**
 * Author: Michael Leo
 * Date: 20-11-10 上午10:15
 */
@ChannelHandler.Sharable
class AudioReceiverWebSocketHandler(
    private val netty: BaseNettyServer,
    private val onHandshake: (Channel) -> Unit,
) : BaseServerChannelInboundHandler<Any>(netty) {
    private val owner = AtomicReference<Channel?>()

    fun owns(channel: Channel): Boolean = owner.get() === channel

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any?) {
        if (evt is WebSocketServerProtocolHandler.HandshakeComplete) {
            val channel = ctx.channel()
            if (!channel.isActive || !owner.compareAndSet(null, channel)) {
                channel.close()
                return
            }
            onHandshake(channel)
        }
        super.userEventTriggered(ctx, evt)
    }

    override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) {
        if (!owns(ctx.channel())) return
        val frame = readMediaFrame(msg) ?: return
        netty.connectionListener.onReceivedData(netty, ctx.channel(), frame.payload)
    }

    fun sendAudioToClient(clientChannel: Channel, audioData: ByteArray): Boolean = runCatching {
        val cmd = 1.asByteAndForceToBytes()
        val protoVer = 1.asByteAndForceToBytes()

        val contentLen = (cmd.size + protoVer.size + audioData.size).toBytesLE()
        val command = ByteUtil.mergeBytes(contentLen, cmd, protoVer, audioData)
        netty.executeCommand(clientChannel, command, "sendAudioToClient", "1", false)
    }.getOrDefault(false)

    override fun release() {
    }
}
