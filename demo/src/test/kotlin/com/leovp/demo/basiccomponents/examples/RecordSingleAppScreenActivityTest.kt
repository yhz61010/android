package com.leovp.demo.basiccomponents.examples

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RecordSingleAppScreenActivityTest {
    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `flush failure still closes and detaches the debug stream once`() {
        val activity = Robolectric.buildActivity(RecordSingleAppScreenActivity::class.java).get()
        var closes = 0
        val stream = object : BufferedOutputStream(ByteArrayOutputStream()) {
            override fun flush(): Unit = throw IOException("flush failed")
            override fun close() {
                closes++
            }
        }
        ReflectionHelpers.setField(activity, "videoH26xOsForDebug", stream)
        repeat(2) { ReflectionHelpers.callInstanceMethod<Unit>(activity, "closeVideoOutput") }
        assertEquals(1, closes)
        assertNull(ReflectionHelpers.getField<Any?>(activity, "videoH26xOsForDebug"))
    }
}
