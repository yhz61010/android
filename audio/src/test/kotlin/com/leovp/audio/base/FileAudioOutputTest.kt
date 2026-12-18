package com.leovp.audio.base

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileAudioOutputTest {
    private val output = mockk<FileAudioOutput>()
    private val pcm = ByteArray(12) { it.toByte() }

    @Test
    fun `partial writes retry exactly the unwritten frames`() {
        val writes = mutableListOf<ByteArray>()
        every { output.write(capture(writes)) } returns 4
        assertTrue(output.writeFully(pcm, 4) { false })
        assertEquals(listOf(0, 4, 8).map { pcm.drop(it) }, writes.map { it.toList() })
    }

    @Test
    fun `invalid writes after partial progress cannot complete the chunk`() {
        for (result in listOf(0, -6, 2, 12)) {
            every { output.write(any()) } returns 4 andThen result
            assertFailsWith<IllegalStateException> { output.writeFully(pcm, 4) { false } }
        }
    }

    @Test
    fun `stop during a short write prevents retries`() {
        var stopped = false
        every { output.write(any()) } answers {
            stopped = true
            4
        }
        assertFalse(output.writeFully(pcm, 4) { stopped })
        verify(exactly = 1) { output.write(any()) }
    }
}
