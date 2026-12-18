package com.leovp.audio.base

import android.content.Context
import com.leovp.audio.AudioTrackPlayer
import com.leovp.audio.base.bean.AudioDecoderInfo

/** Minimal file-player boundary around the Android AudioTrack implementation. */
internal interface FileAudioOutput {
    val playbackHeadPosition: Int

    fun play()

    fun write(pcmBytes: ByteArray): Int

    fun stop()

    fun release()
}

/** Returns false if teardown interrupted a write. Only complete PCM frames may be retried. */
internal inline fun FileAudioOutput.writeFully(
    pcm: ByteArray,
    frameBytes: Int,
    stopping: () -> Boolean,
): Boolean {
    require(frameBytes > 0 && pcm.size % frameBytes == 0) { "Incomplete PCM frame" }
    var offset = 0
    while (offset < pcm.size) {
        if (stopping()) return false
        val remaining = if (offset == 0) pcm else pcm.copyOfRange(offset, pcm.size)
        val written = write(remaining)
        if (stopping()) return false
        check(written in 1..remaining.size && written % frameBytes == 0) {
            "Invalid AudioTrack write: $written of ${remaining.size} bytes (frame=$frameBytes)"
        }
        offset += written
    }
    return true
}

internal class AndroidFileAudioOutput(
    context: Context,
    decoderInfo: AudioDecoderInfo,
    usage: Int,
    contentType: Int,
) : FileAudioOutput {
    private val delegate = AudioTrackPlayer(
        context,
        decoderInfo,
        usage = usage,
        contentType = contentType
    )

    override val playbackHeadPosition: Int get() = delegate.playbackHeadPosition

    override fun play() = delegate.play()

    override fun write(pcmBytes: ByteArray): Int = delegate.write(pcmBytes)

    override fun stop() = delegate.stop()

    override fun release() = delegate.release()
}
