package com.leovp.demo.basiccomponents.examples.sharescreen.master

import android.os.Build
import com.leovp.demo.basiccomponents.examples.sharescreen.client.ScreenShareClientActivity.TouchBean
import com.leovp.demo.basiccomponents.examples.sharescreen.client.ScreenShareClientActivity.TouchType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SimulatedClickServiceTest {
    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `click and drag are ignored below Android N`() {
        assertGestureDispatch(Build.VERSION_CODES.M, emptyList())
    }

    @Test
    fun `click and drag are both available from Android N`() {
        assertGestureDispatch(Build.VERSION_CODES.N, listOf(100L, 350L))
    }

    private fun assertGestureDispatch(sdk: Int, expectedDurations: List<Long>) {
        val controller = Robolectric.buildService(SimulatedClickService::class.java).create()
        val service = controller.get()
        val originalSdk = Build.VERSION.SDK_INT
        try {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
            service.onReceiveEvent(TouchBean(TouchType.DOWN, 10f, 20f))
            service.onReceiveEvent(TouchBean(TouchType.DRAG, 10f, 20f, 40f, 50f, 350L))
            val gestures = shadowOf(service).gesturesDispatched
            assertEquals(expectedDurations, gestures.map { it.description().getStroke(0).duration })
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdk)
            controller.destroy()
        }
    }
}
