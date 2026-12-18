package com.leovp.demo.basiccomponents.examples.sharescreen.master

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaCodecInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Size
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.Keep
import androidx.core.app.ServiceCompat
import androidx.core.net.toUri
import com.leovp.android.exts.canDrawOverlays
import com.leovp.android.exts.densityDpi
import com.leovp.android.exts.screenAvailableResolution
import com.leovp.android.exts.screenRealHeight
import com.leovp.android.exts.screenRealResolution
import com.leovp.android.exts.screenSurfaceRotation
import com.leovp.android.exts.screenWidth
import com.leovp.android.exts.toast
import com.leovp.android.utils.NetworkUtil
import com.leovp.androidbase.utils.ByteUtil
import com.leovp.androidbase.utils.system.AccessibilityUtil
import com.leovp.basenetty.framework.base.decoder.CustomSocketByteStreamDecoder
import com.leovp.basenetty.framework.server.BaseNettyServer
import com.leovp.basenetty.framework.server.BaseServerChannelInboundHandler
import com.leovp.basenetty.framework.server.ServerConnectListener
import com.leovp.bytes.asByteAndForceToBytes
import com.leovp.bytes.toBytesLE
import com.leovp.demo.R
import com.leovp.demo.base.BaseDemonstrationActivity
import com.leovp.demo.basiccomponents.examples.sharescreen.client.ScreenShareClientActivity
import com.leovp.demo.databinding.ActivityScreenShareMasterBinding
import com.leovp.drawonscreen.FingerPaintView
import com.leovp.floatview.FloatView
import com.leovp.json.toJsonString
import com.leovp.json.toObject
import com.leovp.log.LogContext
import com.leovp.log.base.ITAG
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPipeline
import com.leovp.demo.basiccomponents.examples.readMediaFrame
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.greenrobot.eventbus.EventBus

class ScreenShareMasterActivity :
    BaseDemonstrationActivity<ActivityScreenShareMasterBinding>(
        R.layout.activity_screen_share_master
    ) {
    override fun getTagName(): String = ITAG

    companion object {
        const val CMD_GRAPHIC_CSD: Int = 1
        const val CMD_GRAPHIC_DATA: Int = 2
        const val CMD_PAINT_EVENT: Int = 3
        const val CMD_DEVICE_SCREEN_INFO: Int = 4
        const val CMD_TRIGGER_I_FRAME: Int = 5

        const val CMD_TOUCH_EVENT: Int = 6
        const val CMD_TOUCH_HOME: Int = 7
        const val CMD_TOUCH_BACK: Int = 8
        const val CMD_TOUCH_RECENT: Int = 9
        const val CMD_TOUCH_DRAG: Int = 10
    }

    override fun getViewBinding(savedInstanceState: Bundle?): ActivityScreenShareMasterBinding =
        ActivityScreenShareMasterBinding.inflate(layoutInflater)

    private var fingerPaintView: FingerPaintView? = null

    private val cs = CoroutineScope(Dispatchers.IO)
    private val serverMutex = Mutex()
    private var serverJob: Job? = null
    private var session: ScreenShareSession? = null
    private var clientScreenInfo: Size? = null
    private var userPath = mutableListOf<Pair<Path, Paint>>()

    private var lastScreenRotation = 0
    private var testTimer: Timer? = null
    private var testTimerTask: TimerTask? = null
    private val destroyed = AtomicBoolean(false)
    private val rotationGeneration = AtomicLong()

    private lateinit var activityResultLauncher: ActivityResultLauncher<Intent>

    private lateinit var currentRealResolution: Size
    private var mediaProjectService: MediaProjectionService? = null
    private var serviceIntent: Intent? = null
    private var bound: Boolean = false
    private var bindingRequested = false
    private var serviceStarted = false
    private var serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder) {
            if (destroyed.get()) return
            LogContext.log.i(ITAG, "===== onServiceConnected($name) =====")
            bound = true
            val connectedService = (service as MediaProjectionService.CustomBinder).service
            if (mediaProjectService !== connectedService) {
                endShare()
                mediaProjectService = connectedService
            }
            connectedService.outputH26xFile = true
        } // ServiceConnection

        override fun onServiceDisconnected(name: ComponentName?) {
            LogContext.log.w(ITAG, "===== onServiceDisconnected($name) =====")
            bound = false
            endShare()
            mediaProjectService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentRealResolution = screenRealResolution
        if (!AccessibilityUtil.isAccessibilityEnabled()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        activityResultLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) {
                    LogContext.log.w(ITAG, "Prepare to record...")
                    if (session != null) return@registerForActivityResult
                    val owner = mediaProjectService
                    if (destroyed.get() || !bindingRequested || !bound || owner == null) {
                        LogContext.log.w(
                            ITAG,
                            "Ignore capture consent without a bound service owner."
                        )
                        binding.toggleButton.isChecked = false
                        return@registerForActivityResult
                    }
                    val captureData = result.data
                        ?: error("Intent data is null. Can not capture screen!")
                    val startIntent = checkNotNull(serviceIntent) {
                        "MediaProjectionService intent can't be null."
                    }
                    // API 26+ imposes a short promotion deadline; timeout exception types vary by
                    // release. Wait for consent and an owner that can promote immediately.
                    serviceStarted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(startIntent)
                    } else {
                        startService(startIntent)
                    } != null
                    if (!serviceStarted) {
                        binding.toggleButton.isChecked = false
                        return@registerForActivityResult
                    }
                    try {
                        owner.startForegroundNotification()
                        startShare(owner, result.resultCode, captureData)
                    } catch (error: Throwable) {
                        try {
                            endShare()
                        } catch (stopFailure: Throwable) {
                            if (stopFailure !== error) error.addSuppressed(stopFailure)
                        }
                        throw error
                    }
                } else {
                    binding.toggleButton.isChecked = false
                    LogContext.log.w(ITAG, "Permission denied!")
                    toast("Permission denied!", error = true)
                }
            }

        serviceIntent = Intent(this, MediaProjectionService::class.java)
        val serviceIntentRef = serviceIntent
        requireNotNull(serviceIntentRef) { "MediaProjectionService intent can't be null." }
        // Binding alone is safe while the user waits or declines screen-capture consent.
        bindingRequested = bindService(serviceIntentRef, serviceConn, BIND_AUTO_CREATE)

        binding.txtInfo.text = NetworkUtil.getIp().firstOrNull().orEmpty()

        binding.toggleButton.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                val mediaProjectionManager =
                    getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val captureIntent = mediaProjectionManager.createScreenCaptureIntent()
                activityResultLauncher.launch(captureIntent)
            } else {
                endShare()
            }
        }

        if (canDrawOverlays) {
            createFloatView()
        } else {
            startManageDrawOverlaysPermission()
        }

        lastScreenRotation = screenSurfaceRotation
        val generation = rotationGeneration.get()
        testTimerTask = object : TimerTask() {
            override fun run() {
                if (destroyed.get() || generation != rotationGeneration.get()) return
                runOnUiThread {
                    if (destroyed.get() || generation != rotationGeneration.get()) {
                        return@runOnUiThread
                    }
                    val rotation = screenSurfaceRotation
                    val previous = lastScreenRotation
                    lastScreenRotation = rotation
                    // Only quarter turns change the encoder's width and height.
                    if ((rotation xor previous) and 1 != 0) {
                        currentRealResolution = screenRealResolution
                        mediaProjectService?.changeOrientation()
                    }
                }
            }
        }
        testTimer = Timer(true).apply { schedule(testTimerTask, 1000, 1000) }
    }

    private fun createFloatView() {
        FloatView.with(this)
            .meta { _, _ ->
                // We must set this value to false. Check that method comment.
                touchable = false
                enableDrag = false
                fullScreenFloatView = true
            }
            .layout(R.layout.component_screen_share_float_canvas) { v ->
                fingerPaintView = v.findViewById(R.id.finger)
            }.build()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        LogContext.log.i(tag, "onConfigurationChanged: ${newConfig.toJsonString()}")
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            LogContext.log.i(tag, "Running in LANDSCAPE")
        } else {
            LogContext.log.i(tag, "Running in PORTRAIT")
        }
    }

    private fun startManageDrawOverlaysPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                "package:${applicationContext.packageName}".toUri()
            ).let {
                simpleActivityLauncher.launch(it) {
                    if (canDrawOverlays) {
                        if (FloatView.default().exist()) {
                            FloatView.removeAll()
                            createFloatView()
                        }
                    } else {
                        toast("Permission[ACTION_MANAGE_OVERLAY_PERMISSION] is not granted!")
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        destroyed.set(true)
        rotationGeneration.incrementAndGet()
        testTimerTask?.cancel()
        testTimer?.cancel()
        testTimerTask = null
        testTimer = null
        LogContext.log.w(ITAG, "onDestroy(bound=$bound)")
        FloatView.removeAll(immediately = true)
        endShare()
        cs.cancel()
        mediaProjectService = null
        if (bindingRequested) {
            bindingRequested = false
            bound = false
            unbindService(serviceConn)
        }
        serviceIntent = null
        super.onDestroy()
    }

    // =========================================

    @SuppressLint("SetTextI18n")
    private fun startShare(owner: MediaProjectionService, resultCode: Int, data: Intent) {
        owner.setData(resultCode, data)
        lastScreenRotation = screenSurfaceRotation
        currentRealResolution = screenRealResolution
        val screenInfo = screenAvailableResolution
        val setting = ScreenShareSetting(
            (screenInfo.width * 0.8F + 8).toInt() and 0xF.inv(),
            (screenInfo.height * 0.8F + 8).toInt() and 0xF.inv(),
            densityDpi
        ).apply {
            fps = 30F
            bitrate = screenInfo.width * screenInfo.height * 2
        }
        val current = ScreenShareSession(
            owner,
            onCommand = ::handleCommand,
            onProgress = { size, flags, pts ->
                binding.txtInfo.text = "flags=$flags Data length=$size presentationTimeUs=$pts"
            },
            onEnd = { if (session === it) endShare() }
        )
        session = current
        owner.screenDataUpdateListener = current
        if (!owner.startScreenShare(setting)) {
            endShare()
            return
        }
        if (canDrawOverlays) {
            if (!FloatView.default().exist()) createFloatView()
            FloatView.default().show()
        }
        serverJob = cs.launch {
            try {
                // A replacement cannot bind until the previous server has stopped.
                serverMutex.withLock { current.serve() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogContext.log.e(ITAG, "Screen sharing server failed", error)
                current.onCaptureStopped()
            }
        }
    }

    private fun endShare() {
        if (session == null && !serviceStarted) return
        val ending = session
        session = null
        ending?.onCaptureStopped()
        serverJob?.cancel()
        serverJob = null
        clientScreenInfo = null
        userPath.clear()
        val owner = mediaProjectService
        owner?.screenDataUpdateListener = null
        if (ending != null) owner?.stopScreenShare()
        if (serviceStarted) {
            serviceStarted = false
            try {
                if (owner != null) {
                    ServiceCompat.stopForeground(owner, ServiceCompat.STOP_FOREGROUND_REMOVE)
                }
            } finally {
                serviceIntent?.let { stopService(it) }
            }
        }
        if (!destroyed.get()) {
            binding.toggleButton.isChecked = false
            FloatView.removeAll()
        }
    }

    class WebSocketServer(port: Int, connectionListener: ServerConnectListener<BaseNettyServer>) :
        BaseNettyServer(
            port,
            connectionListener,
            true
        ) {
        override fun getTagName() = "SSMA-WS"

        override fun addLastToPipeline(pipeline: ChannelPipeline) {
            pipeline.addLast("messageDecoder", CustomSocketByteStreamDecoder())
        }
    }

    @ChannelHandler.Sharable
    class WebSocketServerHandler(
        private val netty: BaseNettyServer,
        private val onHandshake: (Channel, (Channel, Int, ByteArray) -> Boolean) -> Unit,
    ) : BaseServerChannelInboundHandler<Any>(netty) {
        override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any?) {
            if (evt is WebSocketServerProtocolHandler.HandshakeComplete) {
                onHandshake(ctx.channel(), ::sendVideoData)
            }
            super.userEventTriggered(ctx, evt)
        }

        override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) {
            val frame = readMediaFrame(msg) ?: return
            val command = frame.payload.decodeToString()
            netty.connectionListener.onReceivedData(netty, ctx.channel(), command)
        }

        fun sendVideoData(clientChannel: Channel, cmdId: Int, data: ByteArray): Boolean {
            val cId = cmdId.asByteAndForceToBytes()
            val protoVer = 1.asByteAndForceToBytes()

            val contentLen = (cId.size + protoVer.size + data.size).toBytesLE()
            val command = ByteUtil.mergeBytes(contentLen, cId, protoVer, data)

            return netty.executeCommand(
                clientChannel,
                command,
                "sendVideoData",
                "$cmdId",
                showContent = false
            )
        }

        override fun release() {
        }
    }

    private fun handleCommand(data: String) {
        val command = data.toObject<ScreenShareClientActivity.CmdBean>() ?: return
        try {
            when (command.cmdId) {
                CMD_TOUCH_EVENT -> {
                    val info = clientScreenInfo ?: return
                    val touch = command.touchBean ?: return
                    touch.x *= currentRealResolution.width / info.width.toFloat()
                    touch.y *= currentRealResolution.height / info.height.toFloat()
                    EventBus.getDefault().post(touch)
                }

                CMD_TOUCH_DRAG -> command.touchBean?.let { EventBus.getDefault().post(it) }
                CMD_TOUCH_BACK -> AccessibilityUtil.clickBackKey()
                CMD_TOUCH_HOME -> AccessibilityUtil.clickHomeKey()
                CMD_TOUCH_RECENT -> AccessibilityUtil.clickRecentKey()
                CMD_TRIGGER_I_FRAME -> mediaProjectService?.triggerIFrame()
                CMD_DEVICE_SCREEN_INFO -> clientScreenInfo = command.deviceInfo?.takeIf {
                    it.width > 0 && it.height > 0
                }
                CMD_PAINT_EVENT -> command.paintBean?.let(::handlePaint)
            }
        } catch (error: Exception) {
            LogContext.log.e(ITAG, "Invalid screen sharing command", error)
        }
    }

    private fun handlePaint(paint: ScreenShareClientActivity.PaintBean) {
        val info = clientScreenInfo ?: return
        val x = currentRealResolution.width / info.width.toFloat() * paint.x
        val y = currentRealResolution.height / info.height.toFloat() * paint.y
        when (paint.touchType) {
            ScreenShareClientActivity.TouchType.DOWN -> {
                val brush = Paint().apply {
                    isAntiAlias = true
                    isDither = true
                    color = paint.paintColor
                    style = paint.paintStyle
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = paint.strokeWidth
                }
                userPath.add(Path().apply { moveTo(x, y) } to brush)
            }

            ScreenShareClientActivity.TouchType.MOVE,
            ScreenShareClientActivity.TouchType.UP -> userPath.lastOrNull()?.first?.lineTo(x, y)

            ScreenShareClientActivity.TouchType.CLEAR -> {
                userPath.clear()
                fingerPaintView?.clear()
                return
            }

            ScreenShareClientActivity.TouchType.UNDO -> {
                fingerPaintView?.undo()
                userPath = fingerPaintView?.getPaths()?.toMutableList() ?: mutableListOf()
                return
            }

            else -> return
        }
        fingerPaintView?.drawUserPath(userPath)
    }

    fun onScreenshotClick(@Suppress("unused") view: View) {
        if (destroyed.get()) return
        val current = session ?: return
        LogContext.log.w(tag, "Click Screenshot button.")
        toast("Prepare to take screenshot in 3s...")
        Handler(Looper.getMainLooper()).postDelayed({
            if (!destroyed.get() && current === session) {
                mediaProjectService?.takeScreenshot(screenWidth, screenRealHeight)
            }
        }, 3000)
    }
}

@Keep
data class ScreenShareSetting(val width: Int, val height: Int, val dpi: Int) {
    var fps: Float = 20F
    var bitrate = (width * height * 1.8f).toInt()
    var bitrateMode = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
    var iFrameInterval = 4

    /** Only used in `ScreenCapture.BY_IMAGE_2_H26X` mode */
    @Suppress("unused")
    var sampleSize: Int = 1
}
