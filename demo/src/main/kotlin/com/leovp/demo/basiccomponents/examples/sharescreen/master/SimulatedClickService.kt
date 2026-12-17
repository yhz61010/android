package com.leovp.demo.basiccomponents.examples.sharescreen.master

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import com.leovp.androidbase.utils.system.AccessibilityUtil
import com.leovp.demo.basiccomponents.examples.sharescreen.client.ScreenShareClientActivity
import com.leovp.json.toJsonString
import com.leovp.log.LogContext
import com.leovp.log.base.ITAG
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * https://github.com/PopFisher/AccessibilitySample
 * https://www.jianshu.com/p/27df6983321f
 * https://www.jianshu.com/p/cd1cd53909d7
 */
class SimulatedClickService : AccessibilityService() {

    override fun onCreate() {
        LogContext.log.i(ITAG, "onCreate()")
        super.onCreate()
        EventBus.getDefault().register(this)
    }

    override fun onDestroy() {
        LogContext.log.i(ITAG, "onDestroy()")
        EventBus.getDefault().unregister(this)
        super.onDestroy()
    }

    @Suppress("unused")
    @Subscribe(threadMode = ThreadMode.POSTING)
    fun onReceiveEvent(touchBean: ScreenShareClientActivity.TouchBean) {
        LogContext.log.i(TAG, "onReceiveEvent: ${touchBean.toJsonString()}")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            LogContext.log.w(TAG, "Simulated gestures require Android 7.0 or later.")
            return
        }
        when (touchBean.touchType) {
            ScreenShareClientActivity.TouchType.DRAG -> {
                dispatchGestureDrag(
                    touchBean.x,
                    touchBean.y,
                    touchBean.dstX,
                    touchBean.dstY,
                    touchBean.duration
                )
            }

            else -> dispatchGestureClick(touchBean.x.toInt(), touchBean.y.toInt())
        }
    }

    // Attention: this callback is calling from main thread.
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // The package names that you want to monitor which have been set in
        // accessibility_service_config.
        // If you do not set it, it means monitor all applications.
        //        val packageName: String = event.packageName.toString()
        val eventType: Int = event.eventType
        val className: String? = event.className?.toString()
        // eventType: AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val st = SystemClock.elapsedRealtimeNanos()
        // FIXME Can I initialize AccessibilityUtil in onCreate()?
        AccessibilityUtil.init(this)
        LogContext.log.i(
            TAG,
            "init cost=${(SystemClock.elapsedRealtimeNanos() - st) / 1000}us " +
                "onAccessibilityEvent [$className]:$eventType"
        )
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun dispatchGestureClick(x: Int, y: Int) {
        val path = Path()
        path.moveTo(x.toFloat(), y.toFloat())
        val clickGesture = GestureDescription.StrokeDescription(path, 0, 100)
        val click: Boolean =
            dispatchGesture(
                GestureDescription.Builder().addStroke(clickGesture).build(),
                null,
                null
            )
        LogContext.log.i(TAG, "dispatchGestureClick: $click")
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun dispatchGestureDrag(
        srcX: Float,
        srcY: Float,
        dstX: Float,
        dstY: Float,
        duration: Long
    ) {
        val dragPath = Path().apply {
            moveTo(srcX, srcY)
            lineTo(dstX, dstY)
        }
        val dragGesture = GestureDescription.StrokeDescription(dragPath, 0, duration)
        val drag: Boolean =
            dispatchGesture(GestureDescription.Builder().addStroke(dragGesture).build(), null, null)
        LogContext.log.i(TAG, "dispatchGestureDrag: $drag")
    }

    override fun onInterrupt() {
        LogContext.log.w(TAG, "onInterrupt()")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        LogContext.log.w(TAG, "onServiceConnected()")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        LogContext.log.w(TAG, "onUnbind()")
        return super.onUnbind(intent)
    }

    companion object {
        private const val TAG = "SCS"
    }
}
