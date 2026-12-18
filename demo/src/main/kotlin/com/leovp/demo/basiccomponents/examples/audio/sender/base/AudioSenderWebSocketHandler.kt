package com.leovp.demo.basiccomponents.examples.audio.sender.base

import com.leovp.androidbase.utils.ByteUtil
import com.leovp.basenetty.framework.client.BaseClientChannelInboundHandler
import com.leovp.basenetty.framework.client.BaseNettyClient
import com.leovp.bytes.asByteAndForceToBytes
import com.leovp.bytes.toBytesLE
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import com.leovp.demo.basiccomponents.examples.readMediaFrame

/**
 * Author: Michael Leo
 * Date: 20-11-10 上午10:31
 */
@ChannelHandler.Sharable
class AudioSenderWebSocketHandler(private val netty: BaseNettyClient) :
    BaseClientChannelInboundHandler<Any>(netty) {
    override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) {
        val frame = readMediaFrame(msg) ?: return
        netty.connectionListener.onReceivedData(netty, frame.payload)
    }

    fun sendAudioToServer(audioData: ByteArray): Boolean = runCatching {
        val cmd = 1.asByteAndForceToBytes()
        val protoVer = 1.asByteAndForceToBytes()

        val contentLen = (cmd.size + protoVer.size + audioData.size).toBytesLE()
        val command = ByteUtil.mergeBytes(contentLen, cmd, protoVer, audioData)
        netty.executeCommand(command, "AudioPCM", "1", false)
    }.getOrDefault(false)

    override fun release() {
    }
}
