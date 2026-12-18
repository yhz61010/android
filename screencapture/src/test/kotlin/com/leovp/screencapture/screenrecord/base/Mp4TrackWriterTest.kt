package com.leovp.screencapture.screenrecord.base

import android.media.MediaCodec
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Mp4TrackWriterTest {
    private val files = mutableListOf<File>()

    @AfterTest
    fun tearDown() {
        files.forEach(File::delete)
    }

    @Test
    fun `addTrack failure releases muxer and deletes output`() {
        val muxer = mockk<Mp4Muxer>(relaxed = true)
        val output = outputFile()
        every { muxer.addTrack(any()) } throws IllegalStateException("bad format")
        val writer = Mp4TrackWriter(output) { muxer }

        writer.onOutputFormat(mockk(relaxed = true))

        verify(exactly = 1) { muxer.release() }
        assertFalse(output.exists())
    }

    @Test
    fun `stop failure releases muxer and deletes incomplete output`() {
        val muxer = mockk<Mp4Muxer>(relaxed = true)
        val output = outputFile()
        every { muxer.addTrack(any()) } returns 0
        every { muxer.stop() } throws IllegalStateException("missing moov")
        val writer = Mp4TrackWriter(output) { muxer }
        writer.onOutputFormat(mockk(relaxed = true))
        writer.write(byteArrayOf(1), MediaCodec.BUFFER_FLAG_KEY_FRAME, 1L)

        writer.close()

        verify(exactly = 1) { muxer.release() }
        assertFalse(output.exists())
    }

    @Test
    fun `fatal start failure remains isolated after cleanup`() {
        val muxer = mockk<Mp4Muxer>(relaxed = true)
        val output = outputFile()
        every { muxer.addTrack(any()) } returns 0
        every { muxer.start() } throws AssertionError("fatal")
        val writer = Mp4TrackWriter(output) { muxer }

        writer.onOutputFormat(mockk(relaxed = true))

        verify(exactly = 1) { muxer.release() }
        assertFalse(output.exists())
    }

    @Test
    fun `opening failure cannot delete existing content`() {
        val output = outputFile().apply { writeText("original") }
        lateinit var pending: File
        val writer = Mp4TrackWriter(output) {
            pending = it
            error("open failed")
        }
        writer.onOutputFormat(mockk(relaxed = true))
        writer.close()
        assertEquals("original", output.readText())
        assertFalse(pending.exists())
    }

    @Test
    fun `a directory is never removed or passed to the muxer`() {
        val directory = outputFile().apply { mkdir() }
        var opened = false
        val writer = Mp4TrackWriter(directory) {
            opened = true
            error("unexpected muxer")
        }
        writer.onOutputFormat(mockk(relaxed = true))
        writer.close()
        assertTrue(directory.isDirectory)
        assertFalse(opened)
    }

    @Test
    fun `only a successfully finished recording replaces the old file`() {
        for (failure in listOf("encoder", "stop", "release", "none")) {
            val output = outputFile().apply { writeText("original") }
            val muxer = mockk<Mp4Muxer>(relaxed = true)
            if (failure == "stop") every { muxer.stop() } throws IllegalStateException()
            if (failure == "release") every { muxer.release() } throws IllegalStateException()
            lateinit var pending: File
            val writer = Mp4TrackWriter(output) {
                pending = it
                pending.writeText("replacement")
                muxer
            }
            writer.onOutputFormat(mockk(relaxed = true))
            writer.write(byteArrayOf(1), MediaCodec.BUFFER_FLAG_KEY_FRAME, 1L)
            assertEquals(output.parentFile, pending.parentFile)
            assertEquals("original", output.readText())
            writer.close(success = failure != "encoder")
            writer.close()
            assertFalse(pending.exists())
            val expected = if (failure == "none") "replacement" else "original"
            assertEquals(expected, output.readText())
            verify(exactly = 1) { muxer.release() }
        }
    }

    private fun outputFile(): File = File.createTempFile("mp4-writer-", ".mp4").also {
        check(it.delete())
        files += it
    }
}
