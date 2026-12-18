package com.leovp.screencapture.screenrecord.base.strategies

import android.app.Activity
import android.graphics.Bitmap
import android.opengl.EGLExt
import com.leovp.screencapture.screenshot.CaptureUtil
import com.leovp.screencapture.screenrecord.base.TextureRenderer
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import java.io.File
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import android.media.MediaCodec
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Build
import com.leovp.screencapture.screenrecord.base.Mp4TrackWriter
import com.leovp.screencapture.screenrecord.base.ScreenDataListener
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class Screenshot2H26xStrategyTest {
    private val codec = mockk<MediaCodec>(relaxed = true)
    private val callback = slot<MediaCodec.Callback>()
    private val listener = mockk<ScreenDataListener>(relaxed = true)
    private lateinit var subject: Screenshot2H26xStrategy

    @Before
    fun setUp() {
        Class.forName(EGL14::class.java.name, true, EGL14::class.java.classLoader)
        mockkStatic(MediaCodec::class, MediaFormat::class, EGL14::class)
        every { MediaFormat.createVideoFormat(any(), any(), any()) } returns mockk(relaxed = true)
        every { MediaCodec.createEncoderByType(any()) } returns codec
        every { codec.setCallback(capture(callback)) } returns Unit
        every { codec.setCallback(capture(callback), any()) } returns Unit
        val display = mockk<EGLDisplay>()
        val config = mockk<EGLConfig>()
        every { EGL14.eglGetDisplay(any()) } returns display
        every { EGL14.eglInitialize(any(), any(), any(), any(), any()) } returns true
        every {
            EGL14.eglChooseConfig(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            arg<Array<EGLConfig?>>(3)[0] = config
            arg<IntArray>(6)[0] = 1
            true
        }
        every { EGL14.eglGetError() } returns EGL14.EGL_SUCCESS
        every { EGL14.eglCreateContext(any(), any(), any(), any(), any()) } returns
            mockk<EGLContext>()
        every { EGL14.eglCreateWindowSurface(any(), any(), any(), any(), any()) } returns
            mockk<EGLSurface>()
        every { EGL14.eglMakeCurrent(any(), any(), any(), any()) } returns true
        subject = Screenshot2H26xBuilder(320, 240, 160, listener).build()
    }

    @After
    fun tearDown() {
        try {
            if (::subject.isInitialized) {
                runBlocking { withTimeout(3_000) { subject.releaseAndJoin() } }
            }
        } finally {
            unmockkAll()
        }
    }

    @Test
    fun `a clean EOS and shutdown allow MP4 replacement`() = checkFinalization(publish = true)

    @Test
    fun `encoder stop failure after EOS prevents MP4 replacement`() {
        every { codec.stop() } throws IllegalStateException("Stop failed")
        checkFinalization(publish = false)
    }

    @Test
    fun `failure returning the EOS buffer prevents MP4 replacement`() {
        every { codec.releaseOutputBuffer(7, false) } throws IllegalStateException("Return failed")
        checkFinalization(publish = false)
    }

    private fun checkFinalization(publish: Boolean) = runBlocking {
        subject.onInit()
        subject.onStart()
        val writer = mockk<Mp4TrackWriter>(relaxed = true)
        ReflectionHelpers.setField(subject, "mp4Writer", writer)
        every { codec.getOutputBuffer(7) } returns null
        every { codec.signalEndOfInputStream() } answers {
            val info = MediaCodec.BufferInfo().apply {
                set(0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            callback.captured.onOutputBufferAvailable(codec, 7, info)
        }
        withTimeout(3_000) { subject.releaseAndJoin() }
        verify(exactly = 1) { codec.releaseOutputBuffer(7, false) }
        verify(exactly = 1) { codec.stop() }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 1) { writer.close(publish) }
    }

    @Test
    fun `throwing data callback ends recording and reports once after release`() {
        val failure = IllegalStateException("Listener failed")
        val reported = CountDownLatch(1)
        every { codec.getOutputBuffer(7) } returns ByteBuffer.wrap(byteArrayOf(1))
        every { listener.onDataUpdate(any(), any(), any()) } throws failure
        every { listener.onError(failure) } answers { reported.countDown() }
        subject.onInit()
        subject.onStart()
        val info = MediaCodec.BufferInfo().apply { set(0, 1, 0, 0) }
        callback.captured.onOutputBufferAvailable(codec, 7, info)

        assertTrue(reported.await(3, TimeUnit.SECONDS))
        assertNull(subject.h26xEncoder)
        verify(exactly = 1) { codec.releaseOutputBuffer(7, false) }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 1) { listener.onError(failure) }
    }

    @Test
    fun `presentation failure recycles the screenshot and releases the encoder`() =
        checkRenderFailure(present = false)

    @Test
    fun `swap failure recycles the screenshot and releases the encoder`() =
        checkRenderFailure(present = true)

    private fun checkRenderFailure(present: Boolean) {
        val activity = mockk<Activity>(relaxed = true)
        val frame = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val reported = CountDownLatch(1)
        mockkObject(CaptureUtil)
        mockkConstructor(TextureRenderer::class)
        mockkStatic(EGLExt::class)
        every { CaptureUtil.takeScreenshot(any<WeakReference<Activity>>(), any()) } returns frame
        every { anyConstructed<TextureRenderer>().draw(any(), any(), any(), any()) } returns Unit
        every { EGLExt.eglPresentationTimeANDROID(any(), any(), any()) } returns present
        every { EGL14.eglSwapBuffers(any(), any()) } returns false
        every { listener.onError(any()) } answers { reported.countDown() }
        subject.startRecord(activity)

        assertTrue(reported.await(3, TimeUnit.SECONDS))
        assertTrue(frame.isRecycled)
        assertNull(subject.h26xEncoder)
        verify(exactly = if (present) 1 else 0) { EGL14.eglSwapBuffers(any(), any()) }
        verify(exactly = 1) { listener.onError(ofType<IllegalStateException>()) }
    }

    @Test
    fun `MP4 fallback never changes a raw recorder or the callers settings`() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 23)
        val hevc = ScreenRecordMediaCodecStrategy.EncodeType.H265
        val builder = Screenshot2H26xBuilder(320, 240, 160, listener).setEncodeType(hevc)
        val muxed = builder.setMp4OutputFile(File("unused.mp4")).build()
        val raw = builder.setMp4OutputFile(null).build()
        try {
            assertEquals(hevc, builder.encodeType)
            builder.setEncodeType(ScreenRecordMediaCodecStrategy.EncodeType.H264)
            assertEquals(hevc, raw.encodeType)
            assertEquals(ScreenRecordMediaCodecStrategy.EncodeType.H264, muxed.encodeType)
        } finally {
            runBlocking {
                muxed.releaseAndJoin()
                raw.releaseAndJoin()
            }
        }
    }

    @Test
    fun `interrupted initialization releases resources on the owner thread`() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val owner = AtomicReference<Thread>()
        val releaseThread = AtomicReference<Thread>()
        every { codec.configure(any(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) } answers {
            owner.set(Thread.currentThread())
            entered.countDown()
            check(resume.await(3, TimeUnit.SECONDS))
        }
        every { codec.release() } answers { releaseThread.set(Thread.currentThread()) }
        val failure = AtomicReference<Throwable>()
        val interrupted = AtomicBoolean()
        val caller = Thread {
            try {
                subject.onInit()
            } catch (error: Throwable) {
                failure.set(error)
                interrupted.set(Thread.currentThread().isInterrupted)
            }
        }
        try {
            caller.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            caller.interrupt()
            caller.join(3_000)
            assertFalse(caller.isAlive)
            assertIs<InterruptedException>(failure.get())
            resume.countDown()
            assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
            assertTrue(interrupted.get(), "The caller's interrupt status must be preserved")
            assertSame(owner.get(), releaseThread.get())
            assertNull(subject.h26xEncoder)
            verify(exactly = 1) { codec.release() }
        } finally {
            resume.countDown()
            caller.join(3_000)
        }
    }

    @Test
    fun `interrupted queued initialization does not create a codec`() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        executor().execute {
            entered.countDown()
            check(resume.await(3, TimeUnit.SECONDS))
        }
        val failure = AtomicReference<Throwable>()
        val caller = Thread {
            Thread.currentThread().interrupt()
            try {
                subject.onInit()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            caller.start()
            caller.join(3_000)
            assertIs<InterruptedException>(failure.get())
            resume.countDown()
            assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
            verify(exactly = 0) { MediaCodec.createEncoderByType(any()) }
        } finally {
            resume.countDown()
            caller.join(3_000)
        }
    }

    @Test
    fun `recording failure callback can synchronously await release`() {
        val failure = IllegalStateException("Encoder start failed")
        val callbackFinished = CountDownLatch(1)
        val callbackReleased = AtomicBoolean()
        val encoderReleased = AtomicBoolean()
        val eglReleased = AtomicBoolean()
        val resourcesReleasedBeforeCallback = AtomicBoolean()
        every { codec.start() } throws failure
        every { codec.release() } answers { encoderReleased.set(true) }
        every { EGL14.eglTerminate(any()) } answers {
            eglReleased.set(true)
            true
        }
        every { listener.onError(failure) } answers {
            resourcesReleasedBeforeCallback.set(encoderReleased.get() && eglReleased.get())
            callbackReleased.set(
                runBlocking { withTimeoutOrNull(500) { subject.releaseAndJoin() } } == true
            )
            callbackFinished.countDown()
        }

        subject.startRecord(mockk<Activity>(relaxed = true))

        assertTrue(callbackFinished.await(3, TimeUnit.SECONDS), "Failure was not delivered")
        assertTrue(resourcesReleasedBeforeCallback.get(), "Callback ran before resource release")
        assertTrue(callbackReleased.get(), "onError deadlocked while awaiting releaseAndJoin")
        assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
        assertNull(subject.h26xEncoder)
        verify(exactly = 1) { listener.onError(failure) }
        verify(exactly = 1) { codec.release() }
    }

    @Test
    fun `initialization failure callback can synchronously await release`() {
        val failure = IllegalStateException("Encoder configuration failed")
        val callbackFinished = CountDownLatch(1)
        val callbackReleased = AtomicBoolean()
        val encoderReleased = AtomicBoolean()
        val releasedBeforeCallback = AtomicBoolean()
        every {
            codec.configure(any(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } throws failure
        every { codec.release() } answers { encoderReleased.set(true) }
        every { listener.onError(failure) } answers {
            releasedBeforeCallback.set(encoderReleased.get())
            callbackReleased.set(
                runBlocking { withTimeoutOrNull(500) { subject.releaseAndJoin() } } == true
            )
            callbackFinished.countDown()
        }

        subject.startRecord(mockk<Activity>(relaxed = true))

        assertTrue(callbackFinished.await(3, TimeUnit.SECONDS), "Failure was not delivered")
        assertTrue(releasedBeforeCallback.get(), "Callback ran before encoder release")
        assertTrue(callbackReleased.get(), "onError deadlocked while awaiting releaseAndJoin")
        assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
        assertNull(subject.h26xEncoder)
        verify(exactly = 1) { listener.onError(failure) }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 0) { codec.start() }
    }

    @Test
    fun `recording output failure reports once after release even when listener throws`() {
        val failure = IllegalStateException("Output buffer failed")
        val startEntered = CountDownLatch(1)
        val resumeStart = CountDownLatch(1)
        val callbackFinished = CountDownLatch(1)
        val callbackReleased = AtomicBoolean()
        every { codec.start() } answers {
            startEntered.countDown()
            check(resumeStart.await(3, TimeUnit.SECONDS))
        }
        every { codec.getOutputBuffer(7) } throws failure
        every { listener.onError(failure) } answers {
            callbackReleased.set(
                runBlocking { withTimeoutOrNull(500) { subject.releaseAndJoin() } } == true
            )
            callbackFinished.countDown()
            error("Listener failed")
        }

        try {
            subject.startRecord(mockk<Activity>(relaxed = true))
            assertTrue(startEntered.await(3, TimeUnit.SECONDS))
            callback.captured.onOutputBufferAvailable(codec, 7, MediaCodec.BufferInfo())
            resumeStart.countDown()

            assertTrue(callbackFinished.await(3, TimeUnit.SECONDS), "Failure was not delivered")
            assertTrue(callbackReleased.get(), "onError deadlocked while awaiting releaseAndJoin")
            assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
            subject.onStop()
            subject.onRelease()
            callback.captured.onOutputBufferAvailable(codec, 8, MediaCodec.BufferInfo())
            verify(exactly = 1) { listener.onError(failure) }
            verify(exactly = 1) { codec.releaseOutputBuffer(7, false) }
            verify(exactly = 0) { codec.getOutputBuffer(8) }
            verify(exactly = 1) { codec.release() }
            assertNull(subject.h26xEncoder)
        } finally {
            resumeStart.countDown()
        }
    }

    @Test
    fun `stopping queued recording waits for owner release without reporting failure`() {
        subject.onInit()
        val ownerBlocked = CountDownLatch(1)
        val resumeOwner = CountDownLatch(1)
        executor().execute {
            ownerBlocked.countDown()
            check(resumeOwner.await(3, TimeUnit.SECONDS))
        }

        try {
            assertTrue(ownerBlocked.await(3, TimeUnit.SECONDS))
            subject.startRecord(mockk<Activity>(relaxed = true))
            subject.onStop()

            assertNull(runBlocking { withTimeoutOrNull(100) { subject.releaseAndJoin() } })
            assertSame(codec, subject.h26xEncoder)
            verify(exactly = 0) { codec.release() }
            resumeOwner.countDown()

            assertTrue(runBlocking { withTimeout(3_000) { subject.releaseAndJoin() } })
            assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
            assertNull(subject.h26xEncoder)
            verify(exactly = 1) { codec.release() }
            verify(exactly = 0) { codec.start() }
            verify(exactly = 0) { listener.onError(any()) }
        } finally {
            resumeOwner.countDown()
        }
    }

    @Test
    fun `stopping during encoder start releases without reporting cancellation`() {
        val startEntered = CountDownLatch(1)
        val resumeStart = CountDownLatch(1)
        every { codec.start() } answers {
            startEntered.countDown()
            check(resumeStart.await(3, TimeUnit.SECONDS))
        }

        try {
            subject.startRecord(mockk<Activity>(relaxed = true))
            assertTrue(startEntered.await(3, TimeUnit.SECONDS))
            subject.onStop()
            resumeStart.countDown()

            assertTrue(runBlocking { withTimeout(3_000) { subject.releaseAndJoin() } })
            assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
            assertNull(subject.h26xEncoder)
            verify(exactly = 1) { codec.stop() }
            verify(exactly = 1) { codec.release() }
            verify(exactly = 0) { listener.onError(any()) }
        } finally {
            resumeStart.countDown()
        }
    }

    @Test
    fun `output failure without recording job releases and reports once`() {
        val failure = IllegalStateException("Output buffer failed")
        val reported = CountDownLatch(1)
        val callbackReleased = AtomicBoolean()
        every { codec.getOutputBuffer(7) } throws failure
        every { listener.onError(failure) } answers {
            callbackReleased.set(
                runBlocking { withTimeoutOrNull(500) { subject.releaseAndJoin() } } == true
            )
            reported.countDown()
        }
        subject.onInit()
        subject.onStart()

        callback.captured.onOutputBufferAvailable(codec, 7, MediaCodec.BufferInfo())

        assertTrue(reported.await(3, TimeUnit.SECONDS), "Failure was not delivered")
        assertTrue(callbackReleased.get(), "onError deadlocked while awaiting releaseAndJoin")
        assertTrue(executor().awaitTermination(3, TimeUnit.SECONDS))
        assertNull(subject.h26xEncoder)
        verify(exactly = 1) { codec.releaseOutputBuffer(7, false) }
        verify(exactly = 1) { codec.release() }
        callback.captured.onOutputBufferAvailable(codec, 8, MediaCodec.BufferInfo())
        verify(exactly = 0) { codec.getOutputBuffer(8) }
        verify(exactly = 1) { listener.onError(failure) }
    }

    private fun executor(): ExecutorService = subject.javaClass
        .getDeclaredField("recordingExecutor")
        .apply { isAccessible = true }
        .get(subject) as ExecutorService
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class Screenshot2H26xStrategyApi22CallbackThreadTest {
    private val codec = mockk<MediaCodec>(relaxed = true)
    private val callbackThreads = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<String>()
    private lateinit var subject: Screenshot2H26xStrategy

    @Before
    fun setUp() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 22)
        Class.forName(EGL14::class.java.name, true, EGL14::class.java.classLoader)
        mockkStatic(MediaCodec::class, MediaFormat::class, EGL14::class)
        every { MediaFormat.createVideoFormat(any(), any(), any()) } returns mockk(relaxed = true)
        every { MediaCodec.createEncoderByType(any()) } answers {
            callbackThreads += "create:${Thread.currentThread().name}"
            codec
        }
        every { codec.setCallback(any()) } answers {
            events += "callback"
            callbackThreads += "callback:${Thread.currentThread().name}"
        }
        every { codec.configure(any(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) } answers {
            events += "configure"
        }
        val display = mockk<EGLDisplay>()
        val config = mockk<EGLConfig>()
        every { EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY) } returns display
        every { EGL14.eglInitialize(any(), any(), any(), any(), any()) } returns true
        every {
            EGL14.eglChooseConfig(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            arg<Array<EGLConfig?>>(3)[0] = config
            arg<IntArray>(6)[0] = 1
            true
        }
        every { EGL14.eglGetError() } returns EGL14.EGL_SUCCESS
        every { EGL14.eglCreateContext(any(), any(), any(), any(), any()) } returns
            mockk<EGLContext>()
        every { EGL14.eglCreateWindowSurface(any(), any(), any(), any(), any()) } returns
            mockk<EGLSurface>()
        every { EGL14.eglMakeCurrent(any(), any(), any(), any()) } returns true
        subject = Screenshot2H26xBuilder(
            320,
            240,
            160,
            mockk<ScreenDataListener>(relaxed = true)
        ).build()
    }

    @After
    fun tearDown() {
        try {
            if (::subject.isInitialized) {
                runBlocking { withTimeout(3_000) { subject.releaseAndJoin() } }
            }
        } finally {
            unmockkAll()
        }
    }

    @Test
    fun `codec creation and default callback share the dedicated thread before configure`() {
        subject.onInit()

        assertEquals(listOf("callback", "configure"), events)
        val createThread = callbackThreads.single { it.startsWith("create:") }.substringAfter(':')
        val callbackThread = callbackThreads.single {
            it.startsWith("callback:")
        }.substringAfter(':')
        assertEquals(createThread, callbackThread)
        assertTrue(createThread.contains("scr-rec-codec"))
        verify(exactly = 1) { codec.setCallback(any()) }
    }

    @Test
    fun `codec worker interruption does not interrupt the caller`() {
        every { MediaCodec.createEncoderByType(any()) } throws
            InterruptedException("worker interrupted")

        val failure = runCatching { subject.onInit() }.exceptionOrNull()
        val callerInterrupted = Thread.interrupted()

        assertIs<InterruptedException>(failure)
        assertFalse(callerInterrupted)
    }
}
