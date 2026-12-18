package com.leovp.screencapture.screenrecord.base

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import com.leovp.log.LogContext
import java.io.File
import java.nio.ByteBuffer

/**
 * Writes one encoded video track into an MP4 file from the samples a recorder is already
 * producing, leaving that recorder's own output untouched.
 *
 * An MP4 is not a raw elementary stream with a header in front of it. The start codes have to
 * become length prefixes, the parameter sets have to move out of the stream and into the sample
 * entry, and an index has to be built and written as `moov` when the file is closed.
 * [MediaMuxer] does all of that, which is why this exists at all.
 *
 * Two consequences follow from that last part and are worth stating plainly:
 *
 * - **A file that is never [close]d is unusable.** Without `moov` there is no index, so a process
 *   killed mid-recording leaves nothing playable. A raw stream survives the same kill.
 * - **The timestamps matter now.** A raw stream stores none, so a recorder whose timeline does
 *   not match real time still produced a file that looked right. Here the timeline is written
 *   down, and a wrong one plays back at the wrong speed.
 *
 * Not thread safe, and not confined to one thread either. [onOutputFormat] and [write] run on
 * the codec's callback thread; [close] deliberately does not, because writing the index can take
 * long enough to be worth keeping off it. What serialises them is the owner's protocol: every
 * codec callback holds the recorder's callback lock, and teardown detaches this writer under that
 * same lock before closing it, so no callback can still reach an instance that [close] has begun
 * on. Move [close] under that lock and the recorder stalls its codec callbacks for the length of
 * an index write; call any method without it and the protocol is gone.
 */
internal class Mp4TrackWriter(
    private val outputFile: File,
    private val muxerFactory: (File) -> Mp4Muxer = { AndroidMp4Muxer(it) },
) {

    private var muxer: Mp4Muxer? = null
    private var pendingFile: File? = null
    private var trackIndex = NO_TRACK
    private var samplesWritten = 0L
    private var samplesDroppedBeforeTrack = 0L

    /** Latches on the first failure, so one bad sample does not produce one log line per frame. */
    private var broken = false

    /**
     * Opens the file and adds the track, using the format the codec reports.
     *
     * The format is taken from the codec rather than assembled from the codec-config buffer on
     * purpose: it already carries `csd-0`/`csd-1` split the way each codec needs them. HEVC packs
     * VPS, SPS and PPS into a single `csd-0` while AVC wants SPS in `csd-0` and PPS in `csd-1`,
     * and getting that wrong yields a file that muxes without complaint and plays nowhere.
     */
    fun onOutputFormat(format: MediaFormat) {
        if (broken || muxer != null) return
        try {
            val directory = checkNotNull(outputFile.absoluteFile.parentFile)
            check(!outputFile.isDirectory) { "MP4 destination is a directory" }
            val pending = File.createTempFile(".recording-", ".mp4.tmp", directory)
            pendingFile = pending
            val created = muxerFactory(pending)
            muxer = created
            trackIndex = created.addTrack(format)
            created.start()
            LogContext.log.i(TAG, "MP4 track opened. dstFile=${outputFile.absolutePath}")
        } catch (error: Throwable) {
            // Thrown here by an unsupported track format - notably an HEVC track before API 24,
            // which the builder is meant to have already turned into H.264.
            fail("Could not open ${outputFile.absolutePath}", error)
        }
    }

    /**
     * Adds one encoded sample. Codec-config buffers are skipped: the parameter sets already
     * reached the sample entry through the track format.
     *
     * The end-of-stream flag is stripped rather than used to skip the buffer. That marker usually
     * arrives on an empty buffer, which the emptiness check drops anyway, but an encoder is free
     * to set it on the last buffer that still carries a frame - and that frame belongs in the
     * file. Only the flag has to go, because it describes the buffer's role in the stream and not
     * the sample's content.
     */
    fun write(encodedBytes: ByteArray, flags: Int, presentationTimeUs: Long) {
        if (broken) return
        if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        if (encodedBytes.isEmpty()) return
        val target = muxer
        if (target == null) {
            // The codec has not reported its format yet. Counted rather than logged per frame;
            // close() reports the total, because losing the opening frames is worth knowing about.
            samplesDroppedBeforeTrack++
            return
        }
        val info = MediaCodec.BufferInfo().apply {
            set(0, encodedBytes.size, presentationTimeUs, flags and SAMPLE_FLAG_MASK)
        }
        try {
            target.writeSampleData(trackIndex, ByteBuffer.wrap(encodedBytes), info)
            samplesWritten++
        } catch (error: Throwable) {
            fail("Sample ${samplesWritten + 1} rejected", error)
        }
    }

    /**
     * Finishes the file. Must run for the MP4 to be playable, and must not run while [write] can
     * still be called.
     *
     * Publish only a complete recording. The previous destination stays intact until the
     * temporary file has been finalized and released in the same directory.
     */
    fun close(success: Boolean = true) {
        val target = muxer
        muxer = null
        if (samplesDroppedBeforeTrack > 0) {
            LogContext.log.w(
                TAG,
                "$samplesDroppedBeforeTrack sample(s) arrived before the codec reported its " +
                    "format and are missing from ${outputFile.name}"
            )
        }
        if (target == null) {
            // Either the track never opened or fail() already tore it down. Nothing to finish.
            return
        }
        val stopped = runCatching {
            if (samplesWritten > 0) target.stop()
        }.onFailure { LogContext.log.e(TAG, "MP4 stop failed", it) }
        val released = runCatching { target.release() }
            .onFailure { LogContext.log.e(TAG, "MP4 release failed", it) }

        if (success && samplesWritten > 0 && stopped.isSuccess && released.isSuccess) {
            val pending = checkNotNull(pendingFile)
            // Never delete the original to work around a failed replacement.
            val published = runCatching { pending.renameTo(outputFile) }.getOrDefault(false)
            if (published) {
                pendingFile = null
                return
            }
            LogContext.log.w(TAG, "Failed to publish MP4: ${outputFile.name}")
        }
        discardPendingFile()
    }

    private fun fail(message: String, error: Throwable) {
        broken = true
        LogContext.log.e(TAG, "MP4 writing stopped. $message", error)
        val target = muxer
        muxer = null
        if (target != null) {
            runCatching { target.release() }
                .onFailure { LogContext.log.e(TAG, "MP4 release failed after $message", it) }
        }
        discardPendingFile()
    }

    private fun discardPendingFile() {
        val pending = pendingFile ?: return
        pendingFile = null
        runCatching { check(pending.delete() || !pending.exists()) }
            .onFailure { LogContext.log.e(TAG, "Could not delete ${pending.name}", it) }
    }

    companion object {
        private const val TAG = "Mp4Writer"
        private const val NO_TRACK = -1

        /**
         * Everything but the two flags that describe a buffer's role rather than its content.
         * Passing those through would tell the muxer a sample is a parameter set or a stream
         * terminator.
         */
        private val SAMPLE_FLAG_MASK =
            (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_END_OF_STREAM).inv()
    }
}

internal interface Mp4Muxer {
    fun addTrack(format: MediaFormat): Int
    fun start()
    fun writeSampleData(trackIndex: Int, byteBuffer: ByteBuffer, bufferInfo: MediaCodec.BufferInfo)
    fun stop()
    fun release()
}

private class AndroidMp4Muxer(outputFile: File) : Mp4Muxer {
    private val delegate = MediaMuxer(
        outputFile.absolutePath,
        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
    )

    override fun addTrack(format: MediaFormat): Int = delegate.addTrack(format)
    override fun start() = delegate.start()
    override fun writeSampleData(
        trackIndex: Int,
        byteBuffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
    ) = delegate.writeSampleData(trackIndex, byteBuffer, bufferInfo)
    override fun stop() = delegate.stop()
    override fun release() = delegate.release()
}
