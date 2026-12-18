package com.leovp.screencapture.screenshot

import android.app.Activity
import io.mockk.every
import io.mockk.mockk
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FalconTest {
    @Test
    fun `interrupted worker queues disposal after capture and preserves interruption`() {
        val activity = mockk<Activity>()
        val calls = CopyOnWriteArrayList<Runnable>()
        every { activity.runOnUiThread(any()) } answers { calls.add(firstArg()) }
        val interrupted = AtomicBoolean()
        val worker = thread {
            Thread.currentThread().interrupt()
            Falcon.takeScreenshotBitmap(WeakReference(activity))
            interrupted.set(Thread.currentThread().isInterrupted)
        }
        worker.join(3_000)
        assertTrue(interrupted.get())
        assertEquals(2, calls.size)
    }
}
