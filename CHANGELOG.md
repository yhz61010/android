# Changelog

本文件记录 `LeoAndroidBaseUtil` 的显著变更,尤其是**破坏性 / 行为变更**。
格式参考 [Keep a Changelog](https://keepachangelog.com/)，遵循语义化版本。

## [Unreleased]

### 性能 (Performance)

- **audio 丢帧重同步不再重建 codec 会话(§8 M-11/M-13)**:`OpusStreamPlayer` 的丢帧分支此前调
  `decoder.flush()`,而异步 `flush()` 已改为「摘除旧实例并整体重建 codec 会话」,于是每轮积压都要在
  持有播放器 monitor 与 codec 操作锁期间付一次 codec 重建成本;该分支本意是削减延迟,反而注入停顿。
  现改为 `decoder.clearPendingInput()`,直接丢弃仍停在 decoder 输入队列中的积压(上限 64 帧,
  20 ms/帧 ≈ 1.3 s 音频),完全不触碰 codec。`AacStreamPlayer` 走同步基类,其 `flush()` 是低成本的
  codec 复位,保留,但同样先清积压。
  - **行为变更**:重同步此前只复位时间基准,输入队列里的陈旧编码帧仍会被解码播放;现在这些积压会被
    真正丢弃。codec 内已在途的数帧仍会解码,因此仍可能播出数十毫秒陈旧音频。
  - **新增 API**:`OpusDecoder.clearPendingInput()`、`AacDecoder.clearPendingInput()`。
    `OpusDecoder` 的 EOS 标记走同一条队列,故该方法不得在 `signalEndOfStream()` 之后调用(见 KDoc)。
  - 连带结果:`BaseMediaCodecAsynchronous.flush()` 自此没有生产调用点,仅由单元测试覆盖。
- **camerax 编码器能力查询不再泄漏 + 按 mime 缓存(H1)**:`CodecExt` 的
  `getSupported{ColorFormat,ProfileLevels}For{Encoder,Decoder}` 原 `createEncoderByType()` 后只读
  能力、从不 `release()`(靠 GC finalizer 回收原生编码器);改为 `try/finally` 立即释放,编码器能力
  再按 mime 全局缓存,`outputCameraParameters()` 每次相机 bind 不再在主线程创建 4 个 MediaCodec。
- **camerax 每次相机 bind 复用相机静态数据(M4)**:`BaseCameraXFragment` 新增按 `cameraId` 记忆化的
  `CameraCharacteristics` 与 supported-size 访问器;`showAvailableRatio`/`getMaxPreviewSize`/
  `outputCameraParameters`/`CameraFragment.bindCameraUseCases` 复用之,消除同一次 bind 内重复的
  CameraService binder 查询与 supported-size 重算。行为不变。
- **camerax 亮度分析器默认停用 + 内部优化(H2/M1/M2/M3)**:`CameraFragment` 的 `LuminosityAnalyzer`
  每帧仅把亮度打一条 verbose 日志、无其它消费。亮度分析开关默认关闭,关闭时不创建或绑定
  `ImageAnalysis` use case,从而消除默认情况下的分析流和每帧处理开销;维护者可显式打开开关启用。
  分析器内部同时优化以便 opt-in 时高效:`averageLuma` 直接遍历
  `ByteBuffer` 并按 stride 采样(消除每帧整帧 `ByteArray` 分配与全像素求和),FPS 统计改用原始
  `LongArray` 环形缓冲(消除每帧 `Long` 装箱);非正 stride 会被显式拒绝,避免无效步长导致循环异常。
- **camera2live 相机方向不再每帧查询(M7)**:`Camera2ComponentHelper` 缓存 `SENSOR_ORIENTATION`
  (相机静态,仅切镜头时随 `characteristics` 重赋值变化),录制的 image-available 回调不再每帧读取
  `CameraCharacteristics`。行为不变。

### 安全 (Security)

- **CIP-1 `ZipUtil.unzip` 加固**:解压时对每个条目做规范化路径校验,拒绝 Zip Slip 路径穿越
  (`../`、绝对路径、软链父目录),并对单条目与归档总解压体积设上限(默认 200 MiB / 1 GiB)以缓解
  ZIP bomb。写入改为「临时文件 + 同目录备份 + rename」,替换失败会恢复原文件,且不遗留半文件。
  - **行为变更**:遇到路径穿越或超限的归档,现在抛出 `IllegalArgumentException`(此前会静默写出)。
  - **兼容**:新增可选参数 `limits: ZipUtil.UnzipLimits`,通过 `@JvmOverloads` 保留原两参数入口,
    既有 Kotlin/Java 调用无需改动。
- **HTTP-1 默认日志级别改为 `NONE`**:`BaseHttpRequest` 不再默认以 `BODY` 级别记录完整请求/响应。
  - **破坏性变更**:此前默认 `BODY`(会打印完整报文体和所有 Header)。现新增公开属性
    `BaseHttpRequest.logLevel`,默认 `HttpLoggingInterceptor.Level.NONE`;宿主需(建议仅 debug 构建)
    显式设置 `logLevel = BODY/HEADERS` 才会输出。
  - Header 日志按名脱敏(`Authorization`、`Cookie`、`Set-Cookie`、`Proxy-Authorization` 的值以 `██` 代替);
    请求头注入日志只记 Header 名,不再记录其值。
- **HTTP-3 日志体积双向有界**:请求与响应体日志各自最多缓冲/输出 256 KiB。请求日志使用
  有界 sink,即使自定义 `RequestBody.contentLength()` 虚报较小值也只保留 256 KiB + 1 个探测字节;
  不再将整个响应(`source.request(Long.MAX_VALUE)`)或请求体读入内存。duplex/one-shot/未知长度/
  超限的请求体一律省略。
  修复大响应/大请求下的 OOM 风险;业务读取报文体不受影响。
- **CIP-3 `GZipUtil.decompress` 加解压上限**:新增可选参数 `maxOutputBytes`(默认 64 MiB),
  超限返回 `null`,缓解 GZIP bomb。`@JvmOverloads` 保留原有入口,既有调用无需改动。
- **AR-7 `DeviceProp.getSystemPropertyByShell` 命令注入加固**:shell `getprop` 前对属性名做正则
  白名单校验(`^[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)*$`),非法名记日志并返回 `""`,防止参数直拼命令注入。
  合法属性名(`ro.*`/`ril.*`/`gsm.*`)全部匹配,行为不变。
- **CIP-2 AES/PBKDF2 密钥副本清理**:`AESUtil` 不再通过不可清除的临时 hex `String` 派生密钥,
  改用与原大写 hex 编码完全一致的 `CharArray`,并在加解密或旧格式派生结束后清零;PBKDF2 provider
  路径在 `finally` 调用 `PBEKeySpec.clearPassword()`;API 21–25 的 HMAC-SHA256 回退路径会在
  `finally` 清零密码字节、每轮 PRF 中间值和派生输出缓冲,构造 `SecretKeySpec` 后也立即清零临时
  key 副本。密文格式和既有固定向量不变。

### 变更 (Changed)

- **录屏关键帧请求由策略持有原生操作权**：移除公开 `h26xEncoder` 属性；调用方改用
  `ScreenRecordMediaCodecStrategy.requestKeyFrame()`，避免直接借用 codec 与异步退休并发。
  非活动录制返回 `false`，原生请求异常交调用方处理；具体迁移见该方法 KDoc。
- **GL 文件播放提交使用像素快照**：`renderAndAwait()` 入队前复制数据，取消后的在途上传不再
  读取调用方数组；仍可取消等待，已由 GL 认领的帧可继续完成，不代表物理显示或 GPU 完成。

- **MediaProjection 录屏改为单次授权会话与 EGL 分发**：`ScreenRecordMediaCodecStrategy` 的旋转复用
  同一 VirtualDisplay；截图从同一投影纹理读取，不切换录制输出。`onStop()` 等价最终释放，调用方
  再次录制须重新授权并创建新策略；EGL 释放等待超时或被中断时，资源仍由其线程持有并继续清理，
  不能据此复用实例或提前释放借用资源。具体迁移及截图所有权见策略 KDoc。
- **文件播放逐帧等待 GL 消费**：新增 `LeoGLSurfaceView.renderAndAwait()`，可取消地等待当前帧
  绘制后再提交下一帧；这不代表 GPU 完成或屏幕已呈现。`GLRenderer.setVideoDimension()` 在 Surface
  尺寸已知后使用当前 Surface 比例，传入渲染尺寸仅作初始化回退，避免旧尺寸覆盖旋转结果。

- **AAC/OPUS 编码失败必须交给拥有者处理**：`AacEncoder`、`OpusEncoder` 新增必填
  `errorCallback`，两个 encoder wrapper 与 `AudioEncoderManager.getWrapper()` 新增必填
  `onFailure`；升级调用方须补充失败处理并重新编译。回调在 codec 锁外执行，必须及时返回，
  不得在 codec callback 内同步等待释放。`MicRecorder` 将编码或输出回调失败汇入单次停止，
  等待初始化与录音 worker 结束、释放资源后报告 `onStop(false)`；失败不会再静默留下麦克风继续采集。
  `AudioEncoderWrapper` 新增必需的 `failure` 快照属性，自定义实现须提供稳定的终态失败原因；
  codec 在锁内保存失败原因，停止结果不再依赖锁外错误通知是否已经抵达。
  覆写 codec 失败流程的子类调用 `transitionToCodecFailure(error)` 时须提供原始异常。

- **audio / MediaCodec 失败终态与文件播放边界收敛**：`BaseMediaCodec` 新增一次性的
  `FAILED` 终态，异步 codec 的 `flush()` 会在同一操作锁内使旧回调代号失效、摘除并释放旧 codec，
  再按原始音频配置创建并启动新的 codec；回调绑定注册时的会话代号，旧回调即使迟到也不会触碰失效
  buffer。重置增加一次 codec 重建成本，并会重新产生配置/格式事件；覆写 `createCodec()` 的子类必须
  每次创建新 native 实例，`setFormatOptions()` 必须可重建原始 CSD 等配置（具体迁移见 `flush()` KDoc）。
  输入 EOS 后不再提交普通数据，四类异步回调及同步 EOS 回调的普通异常会进入统一
  失败通道。`notifyCodecFailure()` 收窄为 `protected`，外部只能由 codec 子类覆写。
  `AacFilePlayer` 不再继承 `BaseMediaCodecSynchronous`，codec session 改为播放器私有组合对象；下游不能
  再通过继承得到的 `releaseAndJoin()` 绕过文件、AudioTrack 与回调的整体终态，须统一调用 `stop()`。
  `AacDecoder`、`OpusDecoder` 与 `AudioPlayer` 构造器新增必填失败回调；升级后的调用方必须显式处理
  decoder 失败，且 JVM descriptor 已改变。stream player 会在完整释放 decoder、worker 与 AudioTrack
  后回调一次；显式停止与失败并发时共享同一个 teardown 屏障，不会重复释放。以上均为二进制不兼容
  变更，升级后须重新编译。AAC 和 OPUS 文件播放遇到 `AudioTrack.write()` 短写时会继续
  写入剩余的完整 PCM 帧。正常播放时若返回非正数、超长或非整帧字节数，将报告播放失败。
  OPUS 文件只把最后一个 start code 后的空 payload 视为自然结束，
  中间空帧仍报错；超过 8 KiB codec 输入上限的 payload 在分配前拒绝。MediaCodec 或 AAC/OPUS 文件
  播放器初始化抛出 `Error` 时也会先完整回滚已经创建的 codec、source 和 AudioTrack 再重新抛出；
  teardown 的 stop、worker join 与 decoder/output release 会全部尝试，首个失败外传、其余作为
  suppressed 保留，不再因 `AudioTrack.stop()` 失败而跳过后续释放。
  基类 native 清理抛出的 `CancellationException` 延后到 flush、release、子类 hook 全部尝试后再传播；
  启动回滚的清理异常附加到原始启动失败，不再将原始失败覆盖。
- **`MicRecorder` 改为严格单会话**：同一实例只允许一次 `startRecord()`；重复启动或停止后再启动会抛
  `IllegalStateException`，调用方开始新录音必须创建新实例。启动、record Job 发布和 stop 所有权由同一
  生命周期门闩串行化；赢得 stop 的调用者即使被取消，也会在 `NonCancellable` 中完成 AudioRecord、
  encoder 和音效释放。构造失败及启动失败的异步回滚会在真正释放完成后才放行等待者。
- **basenetty teardown 失败也进入稳定终态**：客户端未调用 `connect()` 也可释放 EventLoopGroup；并发
  `release()` 只有一个 owner，超时或 handler 抛出任意 `Throwable` 后仍完成底层关闭并把状态迁移到
  `UNINITIALIZED`，随后传播原始失败。服务端对 handler 的 `Throwable` 采用相同的“继续清理、聚合
  suppressed、最后传播”协议。Netty future 在“首次检查未完成、listener 注册时已经完成”的窗口增加
  注册后二次检查和单次恢复门闩，避免终止 executor 拒绝 listener 后永久挂起。
- **Wi-Fi 注销失败由独立清理任务接管**：`unregisterWifiNetworkStatsAboveAndroidS(callback)` 删除
  无用的 Context 参数，升级调用方须同步调整并重新编译。注销立即移除业务 key 与 listener；返回
  `false` 仅表示即时 framework 注销失败，后台任务已接管脱钩的 callback，无需保留 Activity 或重试。
  清理按 1 秒起、最高 30 秒退避，完成后关闭线程；后台 Binder 调用在注册表锁外执行。pending 期间
  拒绝新增 Wi-Fi 订阅，已有订阅继续运行；清理后重新 start 可恢复新订阅，ping/traffic 不受影响。
- **`ScreenRecordMediaCodecStrategy.onStop()` / `onRelease()` 现在会抛出清理失败**：两者改为尝试每一个释放步骤，
  同步等待内完成时抛出首个失败、其余以 `addSuppressed` 附加，不因第一个异常跳过后续释放。等待
  超时或中断时，EGL 线程继续持有资源并完成清理，迟到的清理失败记录日志；此时抛出不代表释放
  已完成。已移交释放的资源不会在重复调用时 double
  free，失败的 `MediaProjection.Callback` 注销则保留为可重试。此前被 `log.e` 吞掉的注销失败现在也
  会外传。从 `Handler` runnable 等「未捕获异常即杀进程」的上下文调用时须自行捕获 —— demo 的
  `MediaProjectionService` 已照此加固；启动失败时还会释放 processor 并停止刚取得的
  `MediaProjection`，两项清理失败均附加到原始启动异常。契约已写入具体策略及 `ScreenProcessor`
  的 KDoc。
- **`CameraAvcEncoder.queue` 不再公开**：内部队列深度不再属于公开契约；调用方不能再直接
  检查或修改队列，应通过丢帧 warning 观察编码过载。
- **`FloatViewCreator.build()` 返回创建结果**：返回类型由 `Unit` 改为 `Boolean`；宿主 Activity
  正在 finishing 或已销毁时返回 `false`，忽略返回值的既有源码调用无需调整。
- **录屏 Builder 移除无效的 `setKeyFrameRate()`**：`Screenshot2H26xBuilder`、
  `ScreenRecordMediaCodecStrategy.Builder` 与 `ScreenCapture.Builder` 不再保留未接入编码器的
  `keyFrameRate` 参数；帧率使用 `setFps()`，关键帧间隔使用 `setIFrameInterval()`。同时删除无调用方的
  `ScreenProcessor.computePresentationTimeUs(frameIndex, fps)`。
- **截图式录屏 Builder 改为顶层 API**：移除 `Screenshot2H26xStrategy.Builder`；调用方升级后改用
  `Screenshot2H26xBuilder(...)`。其配置方法和 `build()` 用法保持不变。
- **`pref` 对象序列化失败不再清空键**：`AbsPref.put`/`put4Java` 失败时保留旧值；此前会写入空串。
  依赖“失败即清空”语义的调用方需在写入前显式清除该键。
- **`android-restricted` 的 `DeviceUtil` 重命名为 `DeviceUtilRestricted`**：替换 import，并将
  `DeviceUtil.getInstance(context)` 改为 `DeviceUtilRestricted.getInstance(context)`。
- **Wi-Fi 信号监听入口返回执行结果**：`NetworkUtil.getWifiNetworkStatsAboveAndroidS()` 与
  `unregisterWifiNetworkStatsAboveAndroidS()` 现在返回 `Boolean`；`false` 表示平台注册或注销失败。
  注册需要 `ACCESS_NETWORK_STATE`，注销不要求权限；两者均不要求 `CHANGE_NETWORK_STATE`。
- **前后台监听回调改在主线程执行**：`ForegroundComponent.AppStateListener` 的两个回调均在主线程
  调用；耗时工作必须转交后台线程。
- **`LeoTextureView` 不再公开 `isH265`**：调用 `initDecoder(vps, sps, pps, screenInfo)`，VPS 非空时
  自动使用 HEVC，否则使用 AVC。
- **generic `result` 保留原始异常链**：`ResultServerException`、`ResultConvertException` 与
  `ResultException` 的 `cause` 现在是原始 `Api*Exception`，底层根因改从 `cause?.cause` 读取；普通
  `ApiException` 的 `code`/`tag` 也会保留。
- **`NetworkMonitor.stopMonitor()` 不再栅栏在飞的回调**：回调改为在生命周期锁之外派发，因此
  `stopMonitor()` 返回后最多还可能有一个尾随结果抵达，运行在已被要求退出的旧监控线程上。调用方
  需容忍这一个尾随结果并自行守卫销毁状态，不能再依赖本方法做栅栏。同一实例的回调仍然互斥，且前
  一次回调的写对后一次可见，调用方无需自己加锁（派发锁不保证先后顺序，但旧会话的陈旧结果会被世代
  复查挡掉）。换来的是：在回调里等待另一个调用 `startMonitor()`/`stopMonitor()` 的线程不再死锁，
  该限制随之取消。

- **audio 关闭 API 统一为挂起**：删除全部非挂起的关闭入口，调用方必须在协程中等待关闭完成。
  - **破坏性变更**：以下 API 已删除，无兼容垫片——`AudioEncoderWrapper.release()`、
    `AudioDecoderWrapper.release()`、`BaseMediaCodec.release()`、`AacStreamPlayer.stopPlaying()`、
    `OpusStreamPlayer.stopPlaying()`、`AudioPlayer.release()`、`MicRecorder.stopRecord()`。
    迁移方式：`X.release()` → `X.releaseAndJoin()`，`X.stopXxx()` → `X.stopXxxAndJoin()`。
    调用方必须在自己管理的协程中等待关闭完成；不要盲目使用
    `lifecycleScope.launch(NonCancellable)`，应复用已有 teardown scope，或使用带
    `SupervisorJob` 与 `CoroutineExceptionHandler` 的专用 scope。仅把必要的最终释放段
    放入 `withContext(NonCancellable)`。
  - **破坏性变更**：`AudioEncoderWrapper.releaseAndJoin()` 不再提供默认实现，
    `AudioDecoderWrapper` 新增同名抽象方法。自行实现这两个接口的下游必须补上该方法——此前的
    默认实现会静默退回非确定性关闭。
  - 初始化失败回滚（两个 stream player、`MicRecorder` 构造和
    `MicRecorder.startRecord()`）改为在
    `NonCancellable` 协程上异步释放，因其调用点位于锁内或非挂起公开入口，无法等待。
    关闭路径不受影响，仍然完全确定性。
  - **行为变更（签名不变）**：受上一条影响，`MicRecorder.startRecord()` 启动失败时
    `RecordCallback.onStop(false)` **不再保证在 `startRecord()` 返回之前送达**，而是稍后
    从 `Dispatchers.IO` 线程到达。`startRecord()` 本身仍是非挂起、签名不变，因此编译期
    不会提示；依赖"`startRecord()` 返回即已收到 onStop"的下游需要自行调整。
    另请注意：**多次录音复用同一个 `RecordCallback` 实例已不安全**。失败那次的 `onStop(false)`
    可能在下一次录音已经开始之后才到达，若回调里关闭的是共享的输出流，会关掉新一次录音正在
    写入的那个流。请为每次录音创建各自的回调，只释放它自己持有的资源
    （本仓库 demo 的 `AudioActivity` 已按此调整）。
  - **行为变更**：`AudioPlayer.releaseAndJoin()` 把自身 AudioTrack 的释放挪到最后、放在 `finally`
    中（此前 `release()` 最先释放它）：stream player 或 decoder wrapper 关闭抛异常时，每个会话都
    存在的那个 AudioTrack 不再泄漏。
  - demo 音频侧配套重构：`AudioSender` / `AudioReceiver` 的关闭改为一次性 `SuspendTeardownGate`
    串行化、`teardownSteps()` 扁平步骤、`stopping` 标志加 `@Volatile` 字段与发布后 re-check，
    在"点完开始立刻退出"时由补偿协程在 `cleanupScope` 上等待 teardown 结束后释放竞态期间建出的
    AudioTrack / AudioRecord / 端口；`AudioSender` 的录音与接收缓冲由阻塞队列改为协程 `Channel`
    （`AudioReceiver` 因与 `io.netty.channel.Channel` 同名冲突保留阻塞队列）。
    `ADPCMActivity` 的三连点改为 Job 链：新播放先 `NonCancellable` 地 join 上一个 Job 再建播放器。
- **basenetty 生命周期改为挂起、非阻塞**：`BaseNettyServer.startServer()` / `stopServer()`
  由阻塞方法改为 `suspend fun`；`BaseNettyClient.release()` 签名不变，内部不再阻塞线程。
  - **破坏性变更**：`startServer()` 不再阻塞到服务器关闭，绑定且启动回调完成后返回；依赖"返回即已停止"的
    下游改用 `ServerConnectListener.onStopped()`。`stopServer()` 并行关闭两个 EventLoopGroup 且
    quiet period 为 0，关闭耗时由约 4 秒降到数百毫秒以内；netty 部分带 3 秒资源层超时，超时后
    仍完成状态迁移与 `onStopped()` 回调。
  - 对已停止实例重复调用 `stopServer()` 直接返回 `false`，`onStopped()` 只回调一次。
  - 对**尚未启动**（含启动失败）的实例调用 `stopServer()` 会关闭两个 EventLoopGroup（此前会一直
    泄漏），仍返回 `false` 且不回调 `onStopped()`；随后的 `startServer()` 不再启动服务器，而是经
    `onStartFailed` 报告 `CONNECTION_ERROR_ALREADY_RELEASED`。调用方先停后启的竞态因此由库侧收口。
  - 关闭超时落在关 channel 阶段时，服务端两个 EventLoopGroup 与客户端的 workerGroup 仍会被要求
    关闭，不再随超时一起泄漏。
  - `BaseNettyServer.stopServer()`、`BaseNettyClient.release()` / `disconnectManually()` 过了状态
    守卫后在 `NonCancellable` 下运行：调用方协程被取消不再把实例留在"正在关闭"态，关闭仍受各自
    的超时约束。
  - demo 的 `WebSocketClientActivity` / `EventBusBridgeClientActivity` 不再在 `onDestroy()` 中
    `launch { release() }` 后立刻取消同一 scope（取消若先于首次调度，`release()` 根本不会执行），
    改为在 `release()` 返回后、同一协程的 `finally` 中取消。
  - `BaseNettyClient.release()` 新增 3 秒资源层超时，超时返回 `false`（此前只在状态守卫、
    `shutdownGracefully` 失败或抛异常时返回 `false`）。
  - 新增内部桥接 `Future.awaitCompletion()`。已完成的 future 走快速路径而不经 listener，
    避免在 event loop 已终止时（如 `stopServer()` 之后再 `startServer()`）永久挂起。
  - `startServer()` 的 bind 新增 3 秒上界，超时则关闭 channel、状态置 `FAILED`，并经
    `onStartFailed(CONNECTION_ERROR_SERVER_START_ERROR)` 报告。此前该等待无上界，而它持有
    生命周期锁，`stopServer()` 会被一同拖住。bind 是本地 socket 操作，正常路径远不到 3 秒；
    `onStartFailed` 的触发条件因此多了一种。
  - `stopServer()` 的状态迁移与 `onStopped()` 回调移入 `finally`：此前若 `close()` 或
    `shutdownGracefully()` 自己抛出（而非 fail promise），实例会永久停在"正在关闭"态，
    后续每次 `stopServer()` 都返回 `false` 且 `onStopped()` 永不送达。异常仍向调用方传播。
- **`floatview` 重复 tag 异常语义调整**：`FloatViewCreator.build()` / `show()` 遇到重复 tag 时改为抛出
  `IllegalStateException`，不再抛出 `IllegalAccessError`。调用方应改用状态校验或 `tryShow()`；后者会保留
  已存在窗口，并通过 `FloatViewShowResult` 返回新窗口的展示结果。
- **网络监听生命周期收敛**：Android 12+ Wi-Fi 信号监听改为单次 `registerNetworkCallback()` 并提供配对注销；
  注销前先脱钩业务 listener，即使平台注销失败也不会继续持有或回调业务对象。`NetworkMonitor` 支持
  `stopMonitor()` 后重新启动，并在单次可恢复异常后继续后续采样。
- **`lib-network` 4xx 错误数据与请求标签分离**：`ResultResponseException.tag` 现在始终保留调用方传入的
  请求标签，解码后的响应错误体改由 `errorData` 提供。这是运行时行为兼容性变更：既有代码仍可编译，
  但如果此前把 `tag` 强转为错误体类型，升级后必须改为读取 `errorData`；需要请求上下文时继续读取
  `tag`。错误体读取或解码只降级普通 `Exception`，`CancellationException` 与 `Error` 会继续向上传播。
- **`AudioPlayer.computePresentationTimeUs(frameIndex)` 标记为 `@Deprecated`**：该式
  （`frameIndex * 1_000_000 / sampleRate`）只有在 `frameIndex` 是**实际交付的 PCM 帧累计数**时才
  成立，而签名既未说明这一点也无从约束——传入回调次数或包序号会得到一条静默偏离音频的时间轴。
  且它挂在播放器上，播放器并不喂编码器：播放位置请用 `getAudioTimeUs()`（读
  `AudioTrack.playbackHeadPosition`，即硬件真实播放时钟），要给编码器打时间戳则应在写入 PCM 的
  那一处按字节数推导。仓库内无调用方，仅为发布库的公开 API 保留。
- **`MicRecorder` 采集默认值改为原始麦克风**:`audioSource` 默认值由
  `MediaRecorder.AudioSource.VOICE_COMMUNICATION` 改为 `MediaRecorder.AudioSource.MIC`;新增
  `enableAdvancedFeatures: Boolean = false` 参数,用于控制是否挂载回声消除 / 自动增益 / 降噪。
  - **破坏性变更**:此前所有调用方都隐式走平台 VoIP 采集链,该链把电平归一到通话语音档位。
    在小米 10 / Android 13 上实测:录出的素材峰值 −18.9 dBFS、RMS −38.1 dBFS,比正常媒体低约
    22 dB,回放时即使系统媒体音量顶格听感仍明显偏小;同机请求立体声时两个声道内容完全相同。
    以上均为该机型上的观测,不构成对所有设备的平台行为断言。改为 MIC 后该机录制电平恢复正常,
    三个音效不再默认挂载。
  - **双向语音调用方需显式回切**:实时语音场景(本仓库的 `AudioSender` / `AudioReceiver`)应显式传
    `audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION` 与 `enableAdvancedFeatures = true`,
    否则对端会听到自己的回声。
  - **二进制不兼容,消费端必须随版本升级一并重新编译**:`enableAdvancedFeatures` 插在
    `audioSource` 与 `recordMinBufferRatio` 之间。源码层面,按位置传入 `recordMinBufferRatio`
    的下游代码会编译失败(类型不匹配),需改为具名参数。二进制层面,主构造器与 Kotlin 默认参数
    synthetic 的 descriptor 都已改变,旧入口不复存在:未重新编译就换用新版本的消费端(例如
    Gradle 依赖冲突把本库版本抬到此版本,而消费方自身仍是旧版本的编译产物)会在运行时抛
    `NoSuchMethodError`,只使用默认参数的 Kotlin 调用同样会中招。本库不提供 ABI 兼容入口。
- **audio 模块的超时与轮询常量改为 `kotlin.time.Duration`**:`OpusFilePlayer`、`AacFilePlayer`、
  `AacStreamPlayer`、`OpusStreamPlayer`、`BaseMediaCodecSynchronous` 的内部延时常量由裸 `Long`
  毫秒改为 `Duration`,单位不再同时编码在常量名与调用点转换里。均为 `private`,对外无影响;
  `BaseMediaCodecSynchronous.eosDrainTimeoutMs`(`protected open val`)仍为 `Long`,未改动。

- **BaseMediaCodec 改为一次性会话**：同一个 AAC/OPUS encoder/decoder 包装器只能调用一次 `start()`；
  结束后必须创建新实例，不再支持 `stop() -> start()` 复用。基类删除公开 `stop()`，新增
  `NEW -> STARTING -> RUNNING -> RELEASING -> RELEASED` 生命周期，重复启动、释放后启动和启动失败后
  重试都会明确失败；启动失败会释放已部分初始化的 MediaCodec。AAC/OPUS encoder 输入队列改为私有，
  统一通过只在运行态接收数据的 `encode()` 投递；`AacDecoder.decode()` 改为返回是否成功入队。
  - **破坏性变更**：外部子类不能再覆写 `start()`/`stop()`；直接访问 encoder `queue` 的调用方迁移到
    `encode()`；开始新会话时创建新的 codec 包装器实例。`AacDecoder.decode()` 的 JVM 描述符由
    `([B)V` 变为 `([B)Z`，预编译调用方必须重新编译，否则会在运行时得到 `NoSuchMethodError`；非
    `RUNNING` 状态调用 `flush()` 现在会抛出 `IllegalStateException`。该选择避免队列、PTS、CSD、EOS、
    迟到回调和 worker 跨会话污染；若将来需要降低 codec 创建延迟，应使用独立资源池或显式重配置 API。
- **AAC/OPUS 文件播放器采用确定性一次性会话**：`playAac()`、`playOpus()` 与两个播放器的 `stop()`
  统一为挂起入口，初始化和文件扫描在 IO dispatcher 执行；重复启动会在修改任何运行态资源前失败，
  初始化错误在清理完成后重新抛出，异步 OPUS 错误通过独立错误回调上报。自然结束与主动停止收敛到同一
  终态，完成回调只会在 MediaCodec、输入文件和 AudioTrack 全部释放后触发。
  - **破坏性变更**：调用方必须从协程调用 `playAac()`、`playOpus()` 和 `OpusFilePlayer.stop()`；
    `AacFilePlayer.playAac()` 新增错误回调参数，`OpusDecoder` 新增 EOS/错误回调构造参数，依赖旧
    JVM 描述符的预编译调用方需要重新编译。显式 stop 不触发自然完成回调，异步失败只触发错误回调。
- **Screenshot H.26x 录屏兼容 API 21**：不再直接引用 API 26 才公开的
  `EGLExt.EGL_RECORDABLE_ANDROID` Java 字段，改用 `EGL_ANDROID_recordable` 固定 token `0x3142`，并加强
  EGL config 选择校验，因此移除 `Screenshot2H26xStrategy` 的 API 26 注解。API 21～25 真机验证仍待完成；
  该变更不代表设备一定具备 H.265 encoder。
- **Native API 与发布契约收敛**：`BitmapProcessor.bitmapByteBuffer` 及其 JVM getter/setter 已直接删除，
  Native handle 改为私有 `Long`。这是源码和二进制不兼容变更；调用方必须改用公开变换 API，并通过
  `close()/use {}` 管理生命周期。三个预编译 FFmpeg AAR 现在通过 Gradle Module Metadata 共享
  `ffmpeg-native-runtime` capability，强制音频独立版、视频独立版和组合版三选一；会掩盖错误组合的
  Native `pickFirsts` 已移除。只读取 Maven POM 的消费端仍需自行遵守三选一约束。
- **ffmpeg-javacpp ABI 收窄**：发布 AAR 现在明确只支持 `arm64-v8a`，只引入 FFmpeg 与 JavaCPP 的
  `android-arm64` classifier，不再声明 `armeabi-v7a`、`x86` 或 `x86_64` 支持。
- **YUV_420_888 平面 API**：新增接受 Y/U/V `ByteBuffer`、各平面 row stride/pixel stride 的
  `android420ToI420()` 重载，支持 direct、heap、只读 buffer 和非零 position，且不改变调用方 buffer
  状态。旧扁平数组重载已弃用，并只接受 `pixelStrideUV == 1`。

- **P3 低风险清理与规范化完成**:`KeepAlive` 使用 `SupervisorJob` 并隔离 callback 异常，释放后清空
  `MediaPlayer`;`android-restricted` 和 `audio` 的目标路径不再调用 `printStackTrace()`，统一通过
  `LogContext` 保留异常上下文。audio 模块的 `runCatching` 路径统一通过内部 helper 保证
  `CancellationException` 继续向上抛出；恢复后的 `AacEncoder` CSD 构造函数已修正 Kotlin 中缀位运算
  的结合顺序，并补充 AAC-LC 16 kHz mono 等回归测试。
- **CX-9c 权限页改为一次性导航**:`PermissionsFragment` 在 `onViewCreated` 发起权限流程，通过
  `viewLifecycleOwner.lifecycle.withStarted` 等待可导航状态，并用一次性门控阻止同一 View 生命周期内
  重复导航；等待会随 View 销毁自动取消并重置门控，导航失败时也允许后续重试。
- **CPB-6 监听器分发采用快照语义**:`CircleProgressbar` 在状态和点击回调前复制监听器列表，允许
  回调安全地增加或移除监听器，不再触发 `ConcurrentModificationException`;本轮新增的监听器从下一轮
  分发开始生效。
- **LB-5 字节读取表达式等价清理**:`readByte()` 直接返回原字节，`readInt()`/`readIntLE()` 对每个
  无符号字节掩码和位移增加显式括号，并删除注释中的旧 hex 实现。返回值与既有契约不变。
- **R-9 audio teardown 维护性重构**:`MicRecorder` 统一录音循环失败清理、`AudioRecord` 释放与
  完成通知步骤；`AacStreamPlayer`/`OpusStreamPlayer` 共用模块内部停止协调器，集中维护 decoder
  摘除、scope 取消、`AudioTrack` 释放及 decoder 释放顺序。公开 API、同步/挂起语义及执行顺序不变。
- **CX-4 `BaseCameraXFragment.binding` 绑定 View 生命周期**:改用可空 backing `_binding` 并在
  `onDestroyView` 置空,修复视图重建后 binding 泄漏与释放后误用。新增只读访问器 `viewBinding`;
  公开 `binding` 继续保留 getter/setter,避免破坏既有子类的源码和 JVM 调用入口。
  `onDestroyView` 之后读取会抛 `IllegalStateException`。
- **CX-1 `SoundManager` 不再持有传入 `Context`**:构造参数改为私有存 `applicationContext`,移除公开
  Activity 引用;历史公开 `val ctx/getCtx()` 继续保留,但返回 application context,避免 API/ABI 破坏。
  `soundPool` 改可空、支持 `release()` 后重建,
  未加载时 `play*` 变 no-op(不再崩溃)。
- **CAM2-3 `Camera2ComponentHelper.switchCamera` 由同步改为异步**:切换现在会先关闭旧设备并等待其
  `onClosed`(经 `Mutex` 串行化、关闭信号绑定到具体 `CameraDevice`),关闭超时(默认 3s)则中止本次切换
  并通过新增的 `cameraErrorListener` 上报,不再直接打开新设备;`lensSwitchListener` 仅在切换成功后回调。
  方法签名不变(仍返回 `Unit`),但完成时机变为延迟;连续请求不会取消已开始的切换,而是串行处理并在
  打开设备前读取最新目标镜头。
  `switchToFrontCamera()`/`switchToBackCamera()` 同步语义随之变化。
- **AUD-9 PCM16 输入改为完整帧契约**:`ByteArray.toShortArray()`、`toShortArrayLE()` 以及
  `AudioTrackPlayer.write()` 现在拒绝奇数字节长度并抛出 `IllegalArgumentException`,不再静默丢弃末尾
  字节。`AudioTrack.write()` 的负错误码保持原值返回,不再错误地乘以 2。
- **AUD-10 音频最小缓冲参数校验**:`AudioTrackPlayer` 和 `MicRecorder` 要求缓冲倍率为正数,并在
  `getMinBufferSize()` 返回错误码或计算溢出时立即抛出 `IllegalArgumentException`,不再用无效大小构造
  音频对象。
- **CPB-3/5 进度范围收敛**:`CircleProgressbar.maxProgress` 最小为 1,`currentProgress` 被限制在
  `0..maxProgress`;XML 初始化和状态恢复同样执行约束。动画时长会同步到已有 animator,状态恢复缺值
  回退到 idle,并新增状态描述供无障碍服务读取。

### 修复 (Fixed)

- **双向语音 Demo** 在首个客户端完成 WebSocket 握手后才打开接收端麦克风。
  其它连接无法接管通话，通话方断开后停止服务。同一角色运行或正在清理时忽略重复启动，
  清理完成后可重新启动。语音和共享屏幕均检查消息长度，丢弃不完整的数据帧。
- **共享屏幕 Demo** 仅向首个完成 WebSocket 握手的客户端发送视频并接受其控制指令。
  后续连接被拒绝，断开不会中断已有会话。首个客户端断开、系统收回投影授权或编码失败时停止共享。
  编码参数就绪后先发送配置，再请求关键帧。等待配置超时也会结束会话。
- **录屏和截图** 保留开始录制前已到达的首帧，检查 EGL 时间戳设置与交换缓冲区的结果。
  `Screenshot2H26xStrategy` 异步数据回调抛出异常后会停止录制并清理资源。
  两种编码策略在构建时分别保存配置，后续修改 Builder 或旋转屏幕不会改变其它实例的配置。
- **Netty 服务启动失败回滚**。服务端在 `onStarted()` 正常返回后才开始接受客户端，
  回调中请勿等待客户端连接。回调抛出普通异常时先关闭监听端口，再通知 `onStartFailed()`，
  调用方可在启动流程返回后使用同一实例重试。
- **补齐停止与在途工作交错**：AAC/OPUS 回调和同步 codec worker 的实际处理异常在操作锁内
  保留，即使显式停止已关闭输入门禁，录音也不会把已有输出失败误报为成功；真实取消不误报。
  录屏 Demo 处理退休等待期间的旋转/截图拒绝及截图队列过载，单次截图拒绝不停止录制。
  关键帧请求与策略异步退休共用会话锁，避免原生 `setParameters()` 与 codec 释放并发。

- **六项生命周期复审修复**：同步 codec 的活动回调自行抛出取消异常时进入 FAILED 并通知拥有者，
  真正 worker 取消或释放不误报。WebSocket Demo 串行化断连与释放，在完成清理前保留实例。
  FFmpeg Demo 的普通解码与 EOF drain 均逐输出帧等待 GL 消费并限速，避免批量帧互相覆盖。
  投影 Service 的 stop/release/unbind/destroy 合并清理，排空资源释放和截图保存后退出 HandlerThread；
  旧截图通过同一队列与会话门禁隔离，不再跨会话覆盖输出。系统撤销投影与活动会话的编码失败
  同样释放 Service owner，旧会话错误不影响后续会话；Activity 销毁时取消 Timer、解除尚未完成的
  绑定请求，并拦截迟到的连接、旋转与 UI 更新。
- **录屏 Demo 的前台启动时序与通知回跳**：等待录屏授权期间仅绑定 Service，获得授权且仍连接
  有效 owner 后才启动并立即显示前台通知，避免将启动提升期限跨越用户等待。Service 不再以
  START_STICKY 重建无法恢复授权的空会话；通知点击改为复用当前录屏页，不再以 Fragment 为 Activity 目标。
- **旧版 Android 的 codec 初始化所有权**：`ScreenRecordMediaCodecStrategy`、`LeoTextureView` 与
  `CameraAvcEncoder` 在 API 21/22 上通过原子交接转移初始化后的 codec。超时或中断不再释放仍在
  native `setCallback()` 中的实例，未交接资源由创建线程在初始化退出后释放；原生调用不返回时
  不能承诺即时物理释放。
- **复审补齐音频与网络会话隔离**：Wi-Fi 注销失败不再保留业务 lambda 与 Activity，独立后台任务
  继续清理；旧注册未清理前不再创建新监听，ping/traffic 监控仍可继续。
  截图录屏的错误回调延至释放屏障完成后执行，回调同步等待 `releaseAndJoin()` 不再等待自身返回。
  音频 Demo 在主线程执行按钮副作用时重查录音代际或播放器身份；Cipher Demo 在销毁或准备失败时
  释放尚未发布的 MediaPlayer 与文件描述符，不再于页面销毁后启动播放器。
  PCM 输出自行取消时仍释放采集资源并报告失败，显式停止的预期取消保持成功；录音输出流关闭不再
  因先行 flush 失败而被跳过。

- **网络监控回调不再与生命周期死锁**：轮询任务此前在持有 `monitorLifecycleLock` 时同步执行调用方
  回调，而 `startMonitor()`/`stopMonitor()` 取同一把锁；调用方若在回调里等待主线程，而主线程正在
  `onDestroy` 调 `stopMonitor()`，两者直接死锁。现在锁内只计算结果，派发移到锁外，并由一把生命周期
  永不持有的派发锁保证回调不并发。
- **`BaseActivity.onStop()` 不再误报流量监控泄漏**：该警告在每次切后台时都会打印，而监控本就刻意
  跨 `onStop` 继续轮询，且 `onDestroy` 已无条件兜底释放，属误报，已删除。
- **`BaseActivity` 流量监控不再漏停或泄漏**：持有监控的字段此前是无 `@Volatile` 的 `var`，在 DNS
  线程写入、主线程 `onDestroy` 读取，`AtomicReference` 只保证所存引用原子、不为字段本身建立可见性；
  且 DNS 回调通过存活检查之后、写入之前，`onDestroy` 可以整段跑完并什么也没停，随后监控与其
  `HandlerThread` 无人释放。字段改为 final，并用世代计数作废在途的 DNS 查找；最终的存活检查、
  发布与启动现在和停止使用同一把锁，因此 `stopTrafficMonitor()` 返回后不会再由迟到回调启动监控。
  `startMonitor()` 失败不再把字段卡死在已死实例上，也不再让异常逃进无处理器的后台线程。
  DNS 失败结果若晚于 Activity 销毁返回，也会直接丢弃，不再显示迟到 Toast。
  `startTrafficNetwork()` 与 `stopTrafficMonitor()` 补上所有权契约 KDoc：监控归该 Activity 所有、
  同时只允许一个、`onDestroy` 无条件释放因而无需在 `onStop` 配对停止，以及 `stopTrafficMonitor()`
  会阻塞到在途 `startMonitor()` 结束。
- **demo `NetworkMonitorActivity` 不再泄漏监控**：该页直接驱动 `NetworkMonitor`，却把实例存在无
  `@Volatile` 的 `var` 里（DNS 线程写、主线程 `onDestroy` 读），且回调中没有任何世代或存活检查，
  因此 DNS 查找晚于 `onDestroy` 返回时会启动一个无人释放的监控；视图更新也未按新契约防护尾随回调。
  现按 `BaseActivity` 同一形状改为 final `AtomicReference` + 世代计数 + 发布/启动/停止共用一把锁，
  视图更新加销毁守卫，迟到的 DNS 失败结果不再显示 Toast，启动异常不再逃进裸线程。
- **MediaCodec 异步回调不再落到主线程**：录屏、相机编码和 `LeoTextureView` 解码均使用可释放的
  专用 HandlerThread；API 21–22 在该线程创建 codec 并注册单参数 callback，API 23+ 显式传入
  Handler，且全部在 `configure()` 前完成注册。初始化失败与释放路径会有界等待线程退出。
- **截图式录屏取消编码器二次限帧**：删除 `Screenshot2H26xStrategy` 的
  `KEY_MAX_FPS_TO_ENCODER`，避免按采集 deadline 生成的真实时间戳再次被 FrameDropper 丢帧。
- **录屏资源释放补齐**：`ScreenRecordMediaCodecStrategy` 即使尚未开始录制也会释放 `scr-rec-send`
  线程，并配对注销 `MediaProjection.Callback`；HEVC 格式不再写入 AVC profile/level。
- **录屏不再泄漏编码器输入 Surface**：`MediaCodec.createInputSurface()` 返回的 Surface 由调用方
  负责释放，此前它只是 `onInit()` 里的局部变量、用完即弃，于是每次初始化和每次
  `changeOrientation()` 都泄漏一个 Surface。现提为字段，在 `onRelease()`、`changeOrientation()`
  与初始化失败回滚中释放。
- **`ScreenRecordMediaCodecStrategy` 释放路径不再半途而废**：`onStop()`/`onRelease()` 此前任一步抛出就会跳过其后
  的释放（例如编码器释放失败会连带漏掉 VirtualDisplay）。现在每一步都会尝试，首个失败在全部步骤
  结束后抛出、其余以 `addSuppressed` 附加；`onStop()` 的循环标志改为 `getAndSet(false)`，两个调用
  方不再可能同时通过守卫；注销 `MediaProjection.Callback` 的标志改为成功后才置位，失败可重试。
  初始化失败新增完整回滚，且只注销本次初始化自己注册的回调。抛出契约见「变更」一节。
- **中断状态不再在编解码器初始化中丢失**：`LeoTextureView`、`CameraAvcEncoder`、
  `ScreenRecordMediaCodecStrategy` 与 `Screenshot2H26xStrategy` 等待 codec 回调线程建码器时，
  若调用方被中断，`FutureTask` 会清除中断标志；现单独捕获 `InterruptedException`、完成回滚并恢复
  标志后重抛。`Screenshot2H26xStrategy.onInit()` 据此区分「调用方被中断（EGL 线程仍在跑，须请求
  释放）」与「EGL 线程自身抛出（它已自行拆除，不应再请求）」。
- **`tryShow()` 与 Wi-Fi 回调注销的 KDoc 过强断言修正**：`FloatViewCreator.tryShow()` 对重复 tag
  并非总返回 `FAILED_AND_DETACHED`，既有视图此前移除失败时返回 `FAILED_BUT_ATTACHED_HIDDEN`；
  `NetworkUtil` 的注册/注销不能承诺「失败回调不再投递任何业务事件」，已读取过 listener 的那一次
  调用仍可能并发完成。
- **MP4 失败清理完整化**：`Mp4TrackWriter` 在 `addTrack()`/`start()`/`stop()` 抛出时仍释放 muxer；
  仅在编码正常结束、有视频样本、索引写完且 muxer 释放成功后，才用同目录临时文件替换目标。
  失败时只清理本次临时文件，保留已有文件和目录。
- **FloatView 生命周期竞态收敛**：宿主正在 finishing 时不会误展示同 tag 的旧窗口；销毁宿主 detach
  失败会进行有限次重试并最终释放库内所有权。API 21–25 的窗口类型改为合法的 `TYPE_PHONE`。
- **Toast 任务和上下文隔离**。`cancelToast()` 使取消前排队的显示请求失效，并取消自动隐藏任务。
  即使后台线程发起的取消稍后才在主线程执行，也不会撤销取消后发出的新请求。
  系统 Toast 优先使用 application context。
- **网络监听不再泄漏 Activity 或串会话**：`NetworkMonitor` 与 `TrafficStatHelper` 只持有
  application context；每次启动创建独立 Wi-Fi listener，旧会话迟到事件不会覆盖新会话状态。
- **Android 12+ Wi-Fi callback 失败可观测且安全脱钩**：注册/注销异常返回 `false` 并记录日志；
  注销前移除映射并清空业务 listener，失败的 framework callback 不再保留 Activity 链路。
- **`rememberDebounceHandler` 响应参数变化**：`debounceTime` 变化会创建采用新间隔的 handler。
- **OpenGL surface 状态同步**：`GLRenderer.onSurfaceChanged()` 与视频尺寸更新、帧输入使用同一监视器，
  不再锁外读写共享尺寸和可见状态。
- **点击去抖使用单调时钟**：`ViewExt` 改用 `elapsedRealtime()`，系统时间调整不再破坏间隔判断。
- **`lib-network` 解析失败保留原始响应体**：2xx 转换异常直接复用已消费 body 的保存值，不再二次读取
  已关闭响应；`ResultConvertException.responseBodyString` 可用于诊断原始内容。
- **`lib-network` 请求与响应日志也限制为 256 KiB**：同步有限 sink、one-shot/duplex/未知长度跳过
  与响应有界预取策略，日志不再整体缓冲大 body，业务读取内容不受影响。

- **`camera2live` 编码时间戳在帧到达时取自单调时钟**：`CameraAvcEncoder` 此前用
  `frameIndex * 1_000_000 / frameRate` 生成喂给编码器的 PTS。该式假设「请求的每一帧都到达并入队」,
  而两个前提都不成立——真实摄像头帧率随曝光与负载浮动,且 `BoundedFrameQueue` 在编码器跟不上时
  丢弃最旧帧,被丢的帧从不推进计数器。于是编码时间轴按缺帧比例压缩真实时间、整体跑快;
  MediaCodec 的码率控制据此判断时间跨度,会以为自己在产出 `frameRate` fps,把 `KEY_BIT_RATE`
  分摊到比实际更多的帧上,实际码率低于目标值。
  - 此前未暴露,是因为仓库内唯一消费者写的是裸 Annex-B 流,不携带时间戳。把同一路流送进 muxer
    或做音视频同步会立刻看到加速与漂移。
  - 现改为帧到达队列时记录 `System.nanoTime()` 相对首帧的 PTS；编码器批量 drain 时仍保留真实到达间隔。
- **`lib-mvvm` 倒计时不再累积漂移**：`ScreenCountdownManager` 此前 `delay(1.seconds)` 后把模型
  时钟恰好减去 1000ms,但循环体内的状态更新与（可挂起的）effect 发射都要额外耗时,只累加不回收。
  现以可注入的单调时钟按移动截止时间安排 tick，对外值严格由已到期 tick 推导。
  - **行为变更**：警告 effect 的触发条件由 `remaining == warningThresholdMillis` 精确相等改为
    一次性的 `<=` 跨越判定——剩余时间现在来自时钟,不再会精确落在阈值上。发射的秒数取自
    `warningThresholdMillis`,与此前精确相等时的取值一致。
  - `BaseViewModel` 现在会传递 `CountdownParam.enableWarning`。启用预警后可收到
    `ShowWarning`，默认仍关闭。收到首次状态后立即停止或重置时，旧任务不会继续发布倒计时。
  - 最后不足一秒按实际剩余时长等待，例如 2500 毫秒的倒计时在 2500 毫秒到期。
    收到 `Stop` 时立即将 `remainingTimeMillis` 清空并将 `isCountingDown` 设为 `false`，
    再次启动时从完整时长重新计时。
- **`screencapture` 的 `setFps()` 现在真的控制采集速率，时间戳改取自单调时钟**：
  `Screenshot2H26xStrategy` 的采集循环此前 `delay(32.milliseconds)` 硬编码、完全不读
  `builder.fps`，而 EGL 时间戳与上报给 `ScreenDataListener` 的 PTS 都由 `frameIndex * 1_000_000 / fps`
  推算。帧计数法假设循环真的跑出了标称帧率，一旦某帧迟到，时间轴照样推进一整个周期,误差只累加
  不回收。2026-09-18 真机实测：`fps = 5f` 时实际采集约 25 fps,PTS 比真实时间快 **4.95 倍**。
  - 采集循环改为按 `fps` 推移截止时间（超时则丢弃积压,不追赶）；时间戳改为 `System.nanoTime()`
    相对首帧；上报改为透传编码器自己的 `info.presentationTimeUs`。
  - **行为变更**：`setFps()` 的使用者会看到采集速率真的改变。此前请求 5 fps 实得约 25 fps,
    修正后 CPU 与码率开销显著下降。裸 Annex-B 流不携带 PTS,所以直接写文件的调用方此前看不出
    问题；受影响的是把同一 strategy 喂给网络或封装的调用方。
- **`MediaFormat.KEY_FRAME_RATE` 改接 `fps`,两条录屏链路一并修正**：该键的语义是帧率,
  `Screenshot2H26xStrategy` 与 `ScreenRecordMediaCodecStrategy` 此前都把 `builder.keyFrameRate`
  接了上去,`fps` 只写进软提示 `KEY_MAX_FPS_TO_ENCODER`。编码器据此按错误的帧数分摊
  `KEY_BIT_RATE`。MediaProjection 一路影响具体：`ScreenShareSetting` 默认 `fps = 20F`、
  `keyFrameRate = 8`,等于按 8 fps 分摊码率却按约 20 fps 喂帧。
  - **行为变更**：无效的 `setKeyFrameRate()` 已从两个 Builder 删除。帧率使用 `setFps()`，关键帧间隔
    使用 `setIFrameInterval()`。
- **`MicRecorder` 的音效改为持有并显式释放**：`enableAdvancedFeatures = true` 时创建的
  `AcousticEchoCanceler` / `AutomaticGainControl` / `NoiseSuppressor` 此前创建完即丢弃唯一强引用。
  录音期间它们可能被 GC 回收并连带销毁其原生音效——双向语音会在任意时刻失去回声消除——而且没有
  任何确定性释放路径。现三者由 `MicRecorder` 持有至会话结束，并在所有终态中先于 `AudioRecord`
  显式 `release()`，复用既有的一次性 `released` 守卫。
  该缺陷自音效引入时即存在，与本次采集默认值调整无关；音效改为 opt-in 后，其影响面已从全部
  调用方收窄到显式开启者。

- **`MicRecorder` 检查音效启用结果，并在构造失败时回滚**：`initAdvancedFeatures()` 原先用
  `enabled = true` 开启三个音效，这会丢弃 `AudioEffect.setEnabled()` 返回的状态码。被平台拒绝开启的
  音效会照样留在字段里、被当作已生效，双向语音于是在没有回声消除的情况下继续运行，日志里也没有
  任何线索。现改为显式判断 `setEnabled(true) == AudioEffect.SUCCESS`，未能开启的音效立即
  `release()`、字段保持 `null`，使 `null` 仍然只表示「该音效未生效」。
  另外构造函数此前没有回滚：`AudioRecord` 构造或音效挂载抛异常时，已创建的编码器、`AudioRecord`
  和音效会随构造失败一起滞留——调用方拿不到对象引用，也就无从调用 `stopRecordAndJoin()`，只能等
  GC 终结器回收。现新增回滚，先释放已建成的部分，再把原异常抛出。

- **screencapture 初始化中断与输出失败收尾**：等待 `onInit()` 的线程被中断时，恢复其
  中断标记并请求 EGL 线程清理；排队中的初始化不再创建资源，进行中的初始化完成后由原线程释放。
  输出回调异常在归还 buffer、退出回调锁后进入统一释放协议，覆盖仅调用 `onInit()` / `onStart()`
  而未创建录制协程的路径，并在清理后通知错误。新增三个回归用例。
  `onInit()` 增加 `@Throws(InterruptedException::class)`：Kotlin 侧签名与行为不变，但 JVM 签名
  现在如实声明该受检异常，此前 Java 调用方无法为它编译出 `catch`，却可能在运行时收到它。

- **screencapture 截图录制器生命周期与 Falcon 截图**：`Screenshot2H26xStrategy` 的 EGL 属主由
  "调用 `onInit()` 的那个线程"改为录制器自己的单线程 executor，所有 EGL 调用与拆除统一路由到
  该线程，不再把 `MediaCodec.stop()` 和无界的回调线程 join 落到主线程上（回调线程 join 现有
  2 秒上限，EGL 派发的排队等待有 5 秒上限）。`onInit()` 增加一次性闩，重复初始化不再创建第二套
  encoder/EGL/Surface/回调线程并泄漏第一套；初始化中途失败现在会释放已创建的部分、关闭 EGL
  线程并打开释放屏障，失败的录制器不再被自己的空闲线程钉在内存里，后续调用得到带原始 cause 的
  错误而不是"尚未初始化"。停止前新增 `signalEndOfInputStream()` 并
  最多等待 500ms，`ScreenDataListener` 现在能收到 `BUFFER_FLAG_END_OF_STREAM`。MediaCodec 回调
  补 try/catch 与 `finally` 中的 `releaseOutputBuffer`，codec 进入 Error 态不再让进程崩溃或泄漏
  buffer index；init-only 路径上的 codec 异步失败现在会触发拆除并回调 `onError()`。录制协程在
  被派发前即遭取消时，其 `finally` 从未运行，此前会让 `onInit()` 已分配的 encoder、EGL 对象和
  回调线程泄漏，而 `releaseAndJoin()` 仍报告释放成功；现在由协程的完成回调认领这次拆除。
  `Falcon` 的窗口列表采集、位图尺寸计算与绘制合并到主线程的同一个 turn，`mRoots` 与 `mParams`
  不再可能读到错位快照；非主线程调用最多等待 1 秒，超时只丢一帧并回收主线程产出的位图。
  - **行为变更**：`onInit()` 对已释放实例、已开始录制的实例、以及上次初始化失败的实例改抛
    `IllegalStateException`（原为 `CancellationException` 或无检查）；对 `onInit()` 失败过的实例
    调用 `startRecord()` 同样立即抛出并带原始 cause。`onInit()` 先于 `startRecord()` 调用仍然有效，
    但不是必需步骤。`ScreenProcessor` 接口文档改为"默认契约 + 实现可收紧"。

- **demo 录屏页会话隔离**：录制开关禁用状态保存，旋转屏幕或切换系统语言触发 `recreate()` 时
  不再自动开始一次用户未请求的录制并截断上一个实例仍在 flush 的文件。释放超时后不再武装下一次
  会话（被放弃的录制器仍持有 encoder，会污染新录制），改为提示并保持开关禁用；每个录制器绑定
  会话号，退休录制器的数据与错误回调一律丢弃；输出文件名改为 `screen-<时间戳>`。

- **OPUS 播放 input EOS 看门狗**：生产者"活着但卡住"（如 `AudioTrack.write()` 因音频路由切换
  阻塞）时，等待 input EOS 不再无限期挂起并静默持有 MediaCodec、AudioTrack 与文件句柄。改为
  按已入队/已消费 PCM 帧数判断进展，连续 5 秒无进展才失败，长文件正常解码仍可等待任意久；
  生产者自身失败时直接上报其原因，不再等满 codec EOS 预算后报一条误导性的超时。

- **screencapture 释放结果与截图开销**：`Screenshot2H26xStrategy.releaseAndJoin()` 现在返回
  `Boolean`（原 `Unit`）。回调线程超过 2 秒未结束时会被放弃，此前屏障照样打开、调用方无从得知，
  于是一个仍可能投递残帧的录制器会被当成已干净释放，其数据可写进下一次录制的输出；现在这种情况
  返回 `false`，调用方应据此退休该录制器的会话。`onInit()` 的文档改为明确**不得在主线程调用**
  （最长阻塞 5 秒，与 EGL 线程认领竞争失败时无界），并发调用现在会阻塞到在飞的初始化真正完成，
  不再在资源尚不存在时提前返回；重复启动编码器变为无操作，`onInit()` → `onStart()` →
  `startRecord()` 的文档序列不再抛异常。`ScreenRecordMediaCodecStrategy.onRelease()` 去掉了
  `videoEncoderLoop` 守卫——调用方先停止再释放，该守卫使编码器与 VirtualDisplay 从不释放。
  `Falcon` 缓存其反射到的框架字段，截图改到主线程后不再每帧调用 `getDeclaredFields()`；
  `mRoots` / `mParams` 被非 SDK 接口限制拦截时给出字段名与原因，不再是裸 NPE。

- **demo 录屏页会话隔离（续）**：数据回调的会话号比对移入输出锁内，退役录制器不再可能在通过比对
  后被调度出去、恢复时写进新会话的文件；释放不干净时区分"超时"与"回调线程被放弃"两种日志。

- **OPUS 播放静音假成功**：`AudioTrack` 不处于播放状态时写入返回 0，此前被计为已消费，于是队列
  被全速抽干、停滞检测认为一直有进展，最终以成功回调结束却什么都没播出。现在零字节写入即判失败；
  停滞看门狗触发时记录队列与消费计数，不再无声失败。

- **floatview 窗口释放**：移除窗口按成功注册状态处理，不再依赖首次 attach 前可能为空的
  `windowToken`；显示失败回滚已添加窗口，清理动画、方向任务与触摸监听器。
  Activity（含包装 Context）创建的窗口在 Activity 销毁时立即释放，包括系统悬浮窗。
  为 finishing/destroyed Activity 调用 `build()`/`show()` 会记录警告并跳过创建，不抛异常。
  **行为变更**：退场动画期间 tag 保持占用，可用 `remove(true)` 接管释放；相同 tag 须等
  移除完成后再创建。窗口操作限定主线程。跨 Activity 保留的系统悬浮窗应由 Service 管理，
  View 和回调不得保留旧 Activity，并在 Service 结束时显式移除。

- **Audio MediaCodec EOS 与播放器 teardown**：同步 codec 送入输入 EOS 后会持续排空到真实输出 EOS，
  EOS buffer 中的有效尾帧先交付再完成，且完成回调只触发一次；同步和异步路径会在输入处理异常、空
  input buffer 或输出回调异常时归还已取得的 codec buffer，避免 buffer starvation。OPUS 文件播放改用
  codec EOS，不再比较不同语义的输入/输出计数；解码背压改为可取消重试，解码 PCM 回调只做非阻塞入队，
  AudioTrack 写入移到 IO 消费任务。停止顺序固定为停止生产、关闭输入、唤醒阻塞写、等待任务与 decoder、
  最后释放 AudioTrack；自然结束还会等待软件 PCM 队列和 AudioTrack playback head，避免尾音被 flush。
  AAC/OPUS decoder 的 PTS 改按已接受输入帧递增，不再依赖尚未产生的输出帧数。重复 AAC CSD 会被幂等
  忽略，活动会话中的变更 CSD 会明确拒绝，不再覆盖并泄漏旧 decoder。同步与异步 codec 处理失败
  统一通知 owner；OPUS 文件播放在**输入 EOS 提交成功后**才开始计时，等待输出 EOS 最多 3 秒，
  超时按失败终态释放而不是伪装成自然完成；计时不再从播放启动算起，长音频不会被提前判失败。
  OPUS 文件生产者在 PCM 队列高水位暂停喂帧，队列仍溢出时明确失败，不再静默丢弃文件音频。
  AAC/OPUS stream player 在 stop 后拒绝迟到 CSD，避免在已释放 AudioTrack 上重建并泄漏 decoder。
  即使 codec 为带 EOS flag 的 output index 返回 null buffer，也会归还 index 并完成 EOS，不再误报超时。
  同步 codec 在 EOS 排空阶段内部失败时只上报一次，不再叠加一条误导性的超时失败；异步
  `MediaCodec.Callback.onError` 的子类钩子异常被隔离，owner 通知统一在 codec 锁外进行。
  `AacFilePlayer`/`OpusFilePlayer` 显式 `stop()` 的清理失败只从 `stop()` 抛出，不再同时触发
  `errorCallback`；两者的终态协程都带兜底 `CoroutineExceptionHandler`。
  - **行为变更**：空的非 config 输出不再调用 `onOutputData()`；带 payload 的 EOS 会先调用
    `onOutputData()` 再调用 `onEndOfStream()`；`onOutputFormatChanged()` 现在会在同步与异步路径实际触发。
- **Screenshot H.26x 初始化失败不再崩溃**：EGL config/context/window surface、input Surface 或编码器
  初始化失败时按确定顺序释放部分资源并记录完整异常，再通过 `ScreenDataListener.onError()` 默认错误入口
  上报；失败不会再从裸 IO 协程逃逸为未捕获异常。EGL 创建、逐帧绘制与销毁统一到专用单线程，
  `releaseAndJoin()` 可等待录制循环及 callback handler 完全退出后再关闭输出流，避免 EGL/codec 跨线程释放竞态。
  Demo 在 Activity 销毁时也会发出停止请求并等待清理（最长 10 秒，超时记录错误后仍关闭输出流）；
  该超时只结束等待，不能中断阻塞中的原生调用，卡住的录制线程仍会持有其捕获的对象。
  **修复**：`Record Single App Screen` 停止录制后开关按钮永久禁用。该策略是一次性的，Demo 却
  只在 `onCreate()` 构建一次录制器和一次输出流，停止（或 `onError()` 自动取消勾选）后没有任何
  路径恢复可用状态。现在清理完成后会重建录制器并重新启用按钮，可反复录制；退出页面时不再重建。
  调试输出流在每次开始录制时才打开（打开即截断文件），停止后不再重开，避免刚录完的文件被清零。
  **修复**：`Falcon` 截图在窗口列表包含尚未完成首次 traversal 或已 detach 的 root view 时，
  绘制会在 `View.onDrawScrollIndicators()` 内抛 `NullPointerException`（`AttachInfo` 为 null），
  导致整帧丢失。现在采集时跳过未 attach 的 root，绘制前在主线程再次确认，并且单个窗口绘制失败
  只跳过该窗口而不放弃整帧。
  EGL 清理同时兼容未完整初始化的 null/no-display 状态。`startRecord()` 与释放请求之间的注册竞态
  已用同一把锁消除；初始化期间收到的主动停止按取消处理，不再经 `onError()` 误报为失败。
  `Screenshot2H26xStrategy` 是一次性策略，`onStop()` 与 `onRelease()` 等价，已在 KDoc 标明。
  只调用 `onInit()` 而从未 `startRecord()` 时（公开 `ScreenProcessor` 接口的常规用法），释放
  不再只是完成屏障，而是真正释放 encoder、EGL、input Surface 与回调线程；该清理会调度回
  `onInit()` 所在线程执行，因为 EGL 对象只能在其 current 的线程上销毁。`releaseCompleted`
  屏障改为在清理真正结束后才完成，并发的 `releaseAndJoin()` 不会在资源仍存活时提前返回。
  `onInit()` 也纳入同一把生命周期锁：EGL owner 线程与其 `Handler` 作为单个不可变值原子发布，
  初始化期间收到的释放请求会移交给初始化线程在 `onInit()` 结束后执行，避免释放跑在尚未创建完的
  资源上。
  - **行为变更**：对已请求释放的实例调用 `onInit()` 会抛 `CancellationException`，不再静默完成
    初始化并把资源孤立在无人释放的状态。
  Audio Demo 的清理任务带兜底 `CoroutineExceptionHandler`，PCM 输入流在停止时先关闭再中断并等待
  播放线程退出。
- **ShellUtil toybox `ps` 兼容性**：进程列表解析会跳过 `USER PID ...` 表头及其他 PID/PPID 非数字行，
  不再因把 `"PID"` 转为整数而抛出 `NumberFormatException`。

- **Native 内存安全、错误路径与生命周期**：YUV JNI 统一校验尺寸、格式、stride、裁剪和数组长度，
  修复 RGB24 行 stride 与 NV12 旋转后目标 stride；Bitmap crop/scale/rotate 改为受检分配并处理带
  stride Bitmap、`1xN/Nx1` 双线性缩放、幂等关闭和关闭后调用；JPEG 压缩改为逐行 RGBA→RGB，完整
  清理 compressor、文件、行缓冲与错误跳转路径，失败时删除不完整文件。FFmpeg wrapper 对 packet
  补齐 `AV_INPUT_BUFFER_PADDING_SIZE`，复用 packet/frame/图像缓冲，按实际 sample format 和
  `nb_samples` 复制音频，并统一 handle 初始化回滚、实例锁互斥及幂等关闭。ADPCM 编码不再静默丢弃
  不完整 PCM 帧，改为抛出 `IllegalArgumentException`；Java 编码回调抛异常时立即终止当前批次，
  不再继续推进编码器并丢弃剩余输出。H.264/HEVC 解码现在按 FFmpeg send/receive 状态机处理
  `EAGAIN`，被拒绝的 packet 会在排空输出后重送；新增 `decodeFrames()` 接收单 packet 的全部当前输出，
  并通过 `drain()` 在 EOS 取回额外输出和 B 帧延迟帧。既有 `decode()` 保留并按序缓存额外帧。
  `drain()` 仅在 Native 成功后清空 Kotlin pending 帧，异常重试不再丢失已缓存输出；JNI 类、构造器、
  `ArrayList.add()` 和 handle 字段改为加载期缓存并在卸载时释放，避免逐帧类与方法解析。
- **ADPCM Demo 不完整 PCM 尾帧**：encoder 公开 `inputFrameBytes()` 返回实际配置要求的交错 PCM 帧大小，
  Kotlin 在进入 JNI 前执行完整帧校验；Demo 对一次性 PCM 文件的最后不足帧显式补静音，不再因严格完整帧
  契约抛异常，也不恢复旧版静默丢弃尾部数据的行为。两个 wrapper 的四 ABI encoder JNI 已同步重建。
- **FFmpeg H.264/H.265 Demo Annex-B packet 修复**：顺序 reader 同时支持 3/4 字节 start code，并按
  NAL type 查找真实 VPS/SPS/PPS，不再依赖样本中的固定序号或把 CSD 当普通视频 packet 重送。重复的
  SEI/VPS/SPS/PPS 会与后续 VCL 图像合并成完整 packet 后再调用 `decodeFrames()`，修复 Native 正确暴露
  `AVERROR_INVALIDDATA` 后的页面启动闪退和关键帧前周期性发送错误。渲染尺寸改为在实际解码帧到达时
  初始化并跟随帧尺寸变化，避免 H.264 初始化元数据为 0×0 时 OpenGL YUV 缓冲未分配而持续黑屏；尺寸
  更新与喂帧、绘制使用同一实例锁。仓库两份样本已在 P3H 真机完成可视播放回归。

- **camerax 锁定竖屏时的横屏录像方向与回放位置**:`VideoFragment` 使用 `OrientationEventListener` 跟踪
  设备物理方向并只更新 `VideoCapture.targetRotation`，保持摄像取景框的原有竖屏布局；`PhotoFragment` 将
  `VideoView` 放入黑色容器并居中，横屏录像回放时上下显示黑边，不再居上显示。
- **camerax 前摄录像水平镜像**:`VideoCapture` 使用
  `MirrorMode.MIRROR_MODE_ON_FRONT_ONLY`，使前摄保存的视频与默认镜像预览保持一致，同时维持后摄不镜像；
  前后摄横竖屏录像已通过真机回归。
- **camerax 前置横屏照片缩略图方向**:照片旋转、镜像和文件重写全部完成后才通知界面加载最新缩略图，避免
  Coil 提前读取并缓存尚未处理的原始文件，导致按钮缩略图方向与相册最终照片不一致。
- **camera2live 横屏照片方向与镜像**:拍照请求使用物理方向监听结果设置 `JPEG_ORIENTATION`,不再只依赖可能
  未随持机方向变化的 `Display.rotation`;普通 JPEG 保存时按 CameraX 相同语义执行像素级旋转/水平镜像后重写,
  镜头切换后同步刷新方向源,并修正未知方向与 316°–359° 的监听边界;前后置真机回归已通过。
- **camera2live 裸 H.264 横屏方向与前置颜色**:录像开始时锁定设备物理相对方向,前后置 YUV 按
  0°/90°/180°/270°旋转并以旋转后的宽高初始化 AVC 编码器;前置只使用合法 I420 旋转/镜像并显式输出目标
  I420/NV12 格式,不再用 NV21 函数处理 I420 导致偏色。裸码流不依赖容器旋转元数据或黑边填充;前后置真机
  回归已通过。
- **CAM2-10 编码队列丢帧可观测**:`CameraAvcEncoder` 的有界队列丢弃最旧帧时会通知编码器;
  首个丢帧立即记录 warning,持续背压时每累计 30 个丢帧再记录一次,避免静默丢帧和日志洪泛。
  队列容量、非阻塞写入和保留最新帧的策略不变。
- **P3 健壮性边界补齐**:`GZipUtil.isGzip()` 对 0/1 字节输入返回 `false`;相机特征缺值采用明确异常或
  安全默认值，native bitmap 处理返回空时回退 Android 镜像/旋转；亮度计算改用无装箱累加并始终关闭 `ImageProxy`;
  `CircleProgressbar` 回调期间可安全修改监听器列表。
- **circle-progressbar Demo 完成进度时不再跨线程操作 View**:Download/Upload 示例改用
  `lifecycleScope` 主线程协程配合非阻塞 `delay()` 更新进度、完成/错误状态和按钮，修复后台线程调用
  `ValueAnimator.cancel()` 导致的 `Animators may only be run on Looper threads` 闪退；真机回归已通过。
- **P3 日志与错误处理补齐**:`AppExt`、刘海屏适配、动态 Activity 启动、KeepAlive 和 audio 资源操作
  记录完整 throwable;动态 Activity 类不存在时记日志并安全返回。挂起音频释放继续重抛
  `CancellationException`，普通释放异常保持记录后兼容返回。
- **HTTP-6/7 测试与日志收尾**:补充明文/二进制判断、Content-Encoding、observer 错误分类和二进制
  响应日志测试；二进制响应不再提前返回，仍会输出统一末尾分隔线，并移除无效 suppress。
- **R-1 `BaseMediaCodecSynchronous.process()` 输出 buffer 为空不再死循环**:`getOutputBuffer()`
  返回 `null`(index 被并发 flush/release 失效)时改为 `break` 退出本轮 drain,不再用同一 index
  无限自旋;外层 worker 循环下一轮经 `ensureActive()` 正常响应取消。修复潜在 CPU 自旋与释放期阻塞。
- **R-2 `Camera2WithoutPreviewActivity.onDestroy` 调用 `release()`**:不再只 `stopCameraThread()`;
  改调 `Camera2ComponentHelper.release()`,取消 helper 自有 `cameraScope` 并关闭设备,修复
  `onStop` 重新初始化后协程与 Activity 泄漏。同时在 `release()` 补充公开生命周期契约(宿主须在
  `onDestroy`/`onDestroyView` 调用)。
- **R-3 `Camera2ComponentHelper.switchCamera` 连续切换保持关闭/打开流程完整**:新请求不再取消
  已进入关闭/打开流程的任务;切换请求通过 `Mutex` 串行处理,并在打开设备前读取最新目标镜头,
  确保旧设备 `onClosed` 完成后才打开新设备。`BaseCamera2Fragment` 同时按 ToggleButton 的
  `isChecked` 明确请求前置/后置镜头,避免连续点击丢失最后一次选择。
- **R-4 codec worker 与生命周期操作串行化**:`BaseMediaCodec` 使用共享可重入锁串行执行同步 worker
  的完整 `process()` 迭代以及 `flush()`/`release()`；同步 `release()` 在取消 worker 后会等待当前 codec
  迭代退出再释放底层对象，不再与 `dequeue/queue/releaseOutputBuffer` 并发。生命周期状态继续避免主动
  关停被误报为 codec 失败或正常 EOS，并新增并发回归测试。
- **异步音频编码停止不再产生伪错误**:`BaseMediaCodecAsynchronous` 的输入/输出回调与 release 使用
  同一 codec 操作锁,释放开始后忽略已排队的迟到回调,并保证输出 buffer 在回调异常时仍会归还;
  `MicRecorder` 将主动 `AudioRecord.stop()` 唤醒 `read()` 产生的负状态识别为正常退出。Audio Demo
  改用 `stopRecordAndJoin()`,停止 AAC/OPUS/PCM 时不再记录 `AudioRecord.read error=-3` 或释放后的
  `MediaCodec IllegalStateException`。
- **AAC 文件播放停止不再访问已释放的 MediaExtractor**：`AacFilePlayer.stop()` 改为确定性的挂起停止；
  先停止 AudioTrack 以唤醒阻塞写，再通过 `releaseAndJoin()` 等待 codec worker 完全退出，最后释放
  MediaExtractor 和 AudioTrack。修复 worker 与 `MediaExtractor.release()` 竞争导致
  `readSampleData()` 抛出 `IllegalStateException`。初始化失败和无有效音轨也会完整回收外部资源。
  - **破坏性变更**：`AacFilePlayer.stop()` 现在必须从协程或其它挂起上下文调用。
- **PCM/OPUS 文件播放边界修复**:Audio Demo 的 PCM 播放按最后一次 `read()` 的实际长度写入，避免尾包
  重放复用缓冲中的旧样本；`OpusFilePlayer` 将文件自然结尾识别为最后一个 payload 的合法边界，不再记录
  `Can't find start code` 伪错误或丢弃末帧。OPUS 输入文件确定关闭，完成状态改用原子变量，播放队列等待
  可取消，队列状态日志降为 Debug 并限频为每 50 帧最多一条，自然完成时核对提交/播放帧数。
- **R-5 空闲解码不再刷屏(部分修复)**:`process()` 仅在真正 drain 到输出时才打印 "Decode cost"
  日志,消除流静默时每秒约 20 条日志;更正 `AacDecoder.onInputData` 过时注释。**说明**:空输入仍
  提交 0 字节 buffer 归还输入槽——按 Codex 建议,消除该 churn 的结构性改动(先等数据再 dequeue /
  pending-index 状态机 + 取消/flush/EOS 测试)因风险较高**暂缓**,待补测试后再做。
- **R-7 相机初始化失败清理**:`initializeCameraAndAwait` 在 `openCamera` 成功但后续 setup
  (`setImageReaderForPhoto`/`setPreviewRepeatingRequest`)抛异常时关闭对应设备,并在 `NonCancellable`
  清理区等待其 `onClosed`(最长 3s)后再重抛,避免残留 CAS 登记或立即重试撞上仍在关闭的设备。
- **R-8 `MicRecorder.stopRecordAndJoin` 守卫前置**:自调用守卫 `require(job !== 当前 Job)` 移到
  `stopped` CAS 与 `audioRecord.stop()` **之前**,自调用 fail-fast 不再半停止录音器。**注意**:仅拦截
  直接自调用;`runBlocking` 嵌套的间接自调用仍无法在此安全处理。
- **R-6 `ZipUtil.unzip` 不再静默残留备份**:当条目路径被已有**目录**占用时,前置 `require(!isDirectory)`
  响亮拒绝(不再把非空目录改名为备份后 `delete()` 静默失败残留 `.unzip-backup-*.tmp`);成功路径的
  备份删除失败也改为记日志而非忽略返回值;新增目录冲突回归测试。
- **R-10 `HttpLoggingInterceptor` 请求体日志截断保持内存与处理量有界**:
  `captureRequestBodyForLogging` 在写入 256 KiB+1 探测字节时先置 `truncated`,再抛出无堆栈哨兵以
  提前终止 body 生成;即使 `writeTo()` 吞掉该异常,截断状态也不会丢失。补充精确边界、吞异常及
  提前终止生产的回归测试。
- **CAM2-2 相机打开阶段 `onDisconnected` 关闭设备并抛异常**:打开期间断连现在 `device.close()` 并以
  `IllegalStateException` resume(带 `isActive` 守卫防二次 resume),不再仅打日志(TODO)。
- **CAM2-6 相机线程/执行器随视图释放**:`stopCameraThread()` 追加 `singleExecutor.shutdown()`;
  helper 使用可在 `release()` 中取消的自有 scope,不再把 Camera 操作挂到 Activity lifecycle;
  `BaseCamera2Fragment.onDestroyView()` 释放 helper,且每次 `onViewCreated` 重置幂等状态,支持同一
  Fragment 实例的多次 View 重建。
- **CAM2-7 移除 `onStop` 主线程 `sleep(100)`**:`stopRepeating()` 改用 `stopRepeating()+abortCaptures()`
  串行关闭,不再固定睡眠阻塞 UI 线程,消除前后台快速切换时的 ANR 风险。
- **CAM2-8 相机挂起操作可取消**:`createCaptureSession` 改为 `suspendCancellableCoroutine`,取消后
  配置完成的 session 会关闭;`openCamera` 同步捕获权限/CameraAccess 异常,并在取消后关闭迟到的
  `onOpened` 设备。打开设备状态改由 `AtomicReference` 管理,登记及按设备身份清理均使用 CAS,
  防止 Camera HandlerThread 的迟到回调覆盖或清除主线程上的新设备状态。
- **CX-2 `captureForBytes` 始终关闭 `ImageProxy`**:`onCaptureSuccess` 用 `image.use{}` 保证关闭;
  UI 操作改走 `viewLifecycleOwner.lifecycleScope`,错误路径不再用 `requireActivity()`(Fragment 可能已
  detach),按视图生命周期守卫后再回调 `onImageSaved`,修复 ImageProxy 泄漏与 detach 后崩溃。
- **CX-3 触碰 View/binding 的协程改用 `viewLifecycleOwner.lifecycleScope`**:相机回调(可能离页后触发)
  保留 `lifecycleScope` 但在 `withContext(Main)` 内 `if (!isAdded || view == null) return`,修复
  「进入相机→立即返回」时向已销毁视图回调导致的崩溃。
- **CX-5 `CameraFragment` 相机绑定改用 `viewLifecycleOwner`**:`bindCameraUseCases()` 原将 use-case
  绑定到 Fragment(`this`),View 销毁但 Fragment 保留时相机仍绑定、持有旧预览 Surface;改为绑定
  `viewLifecycleOwner`(与 `VideoFragment` 对齐)并在函数入口加 `if (!isAdded || view == null) return`
  守卫;相机切换动画结束后的延迟 UI 恢复改由当前 View 的 `lifecycleScope` 执行,修复动画中途离页后
  访问已清空 binding 的崩溃,以及跨 View 重建的 Surface 泄漏/相机占用。
- **LB-1 `ByteBuffer.copy()` / `copyAll()` 保留字节序**:复制时对目标 buffer 调用 `order(order())`,
  修复小端 buffer 复制后字节序被重置为大端导致的静默数据损坏。
- **LB-3 `ByteArray.toAsciiString()` 明确严格 ASCII 契约**:原实现 `it.toInt().toChar()` 对 ≥`0x80`
  的字节符号扩展成 U+FF80..U+FFFF 乱码;改为逐字节 `and 0xFF` 后要求 `0..127`,非 ASCII 字节
  fail-fast 抛 `IllegalArgumentException`(含索引与十六进制值),并补 KDoc 与单元测试。对 0..127 输入
  行为不变。**行为变更**:含高字节的输入由静默乱码变为抛异常。
- **HTTP-2 `HttpRequest` 并发安全**:不再共享并复用同一个可变 `Retrofit.Builder`;改为保存不可变
  header 快照,每次 `getRetrofit(baseUrl)` 新建 builder,避免并发不同 `baseUrl` 时构建出错误 Host。
- **AUD-1 `BaseMediaCodec` 确定性释放(T4)**:新增 `suspend fun releaseAndJoin()`,先
  `cancelAndJoin` codec worker 再取消 `ioScope` 并幂等释放 codec(`releaseCodecOnce()` 原子只执行一次);
  含自 join 守卫。旧 `release()` 保留同步释放语义和 JVM 签名,但先取消 worker/scope 再释放 codec;
  需要“返回即 worker 已退出”的调用方迁移到 suspend 入口。
- **AUD-2 `AacDecoder.onInputData` 可取消(T4)**:阻塞 `queue.take()` 改为
  `queue.poll(50ms)`,协程取消可及时唤醒退出;无数据时仍提交空 input buffer,确保每个从 MediaCodec
  dequeue 的输入槽都被归还,避免输入槽耗尽后永久停解。
- **AUD-3 `MicRecorder` 确定性停止(T4)**:新增 `suspend fun stopRecordAndJoin()`,先 `stop()` 让
  native `read()` 返回,再 join 录音任务并通过 encoder wrapper 的 `releaseAndJoin()` 等待编码器释放;
  `onStop` 幂等且只在资源释放完成后回调。旧 `stopRecord()` 保留同步释放兼容语义。
- **AUD-4 Stream Player 并发串行化**:`AacStreamPlayer`/`OpusStreamPlayer` 用私有锁 + generation
  串行化 init/decode/flush/stop,`dropFrameCallback` 移出锁;修复 `audioDecoder`/`csd` 无锁 TOCTOU。
- **AUD-5 解码器初始化失败回滚**:init/`play()` 成功才提交 `csd0`(OPUS 一并 csd1/csd2);失败回滚并释放,
  维持不变量「`csd0 != null` ⇔ decoder 就绪」,消除下一帧 `!!` 崩溃路径。
- **AUD-6 `MicRecorder` 读缓冲复用**:改为固定容量 `ShortArray(bufferSize/2)`,每帧仅切片;
  修复原逐帧 `copyOfRange` 覆写导致缓冲永久收缩。
- **AUD-7 `AudioRecord.read` 负错误码处理(T8)**:`>0` 编码/回调、`==0` 继续、`<0` 记日志并停止;
  录音循环 rethrow `CancellationException`,不再吞异常静默停止。
- **AUD-8 `process()` 异常不再伪装正常 EOS(T8)**:catch 顺序 `CancellationException`(rethrow)→
  `MediaCodec.CodecException`(先于 `IllegalStateException`)→ `IllegalStateException` → 泛型
  `Exception`,均 `return false` 终止;错误经独立 `notifyCodecFailure()` 上报,不再 `return true` 忙循环。
- **ABN-1 `KeepAliveReceiver.onReceive` 不再用 `GlobalScope`**:改用 `goAsync()` + 局部
  `CoroutineScope(SupervisorJob())`,`finish()` 置于 `finally`(约 10s 窗口),rethrow
  `CancellationException`;移除 `@OptIn(DelicateCoroutinesApi)`。修复广播提前结束/异步任务泄漏。
- **AR-1 `DisplayCutoutManager` 不再进程级单例**:保留 `SingletonHolder` 继承和既有 JVM bridge,
  但覆写 `getInstance(activity)` 为每次返回独立实例,不再固定持有首个 Activity 导致泄漏
  (本类无可变共享状态)。公开 API/ABI 不变。
- **CPB-1 `CircleProgressbar` 无限动画随生命周期取消**:`onDetachedFromWindow` 取消动画,
  `onAttachedToWindow` 在仍为 indeterminate 时恢复,`setIdle/setFinish/setError` 首行取消动画,
  `setIndeterminate` 仅在 View 已 attach 时启动,修复构造后未 attach 或 detach 后切状态仍持续运行的耗电。
- **CPB-2 `CircleProgressbar` 支持 `wrap_content`**:新增 `onMeasure`,按图标 + 进度环 + padding
  计算期望尺寸,修复 `wrap_content` 退化为 0×0 不可见。
- **CAM2-4/5 相机错误与方向回退**:`openCamera`/`switchCamera` 捕获并上报权限及 CameraAccess 错误;
  JPEG 方向在 display 或 sensor orientation 缺失时使用安全默认值,不再因 `-1`/null 崩溃。
- **CAM2-9/10 编码回调与背压**:`CameraAvcEncoder` 在 configure 前注册 callback,API 21+ 使用专用
  HandlerThread 并在释放时退出;输入队列最多保留 5 帧,拥塞时丢弃最旧帧。队列现为私有实现细节。
- **ABN-2/3/4 androidbase 健壮性**:`LeoTextureView` 的 MediaCodec callback 在 configure 前注册并在
  API 21+ 使用可释放的专用线程;Watermark 对空文本、非正字号和零间距安全返回/钳位;`WifiUtil` 仅
  持有 application context。
- **AR-2/3/4/5/6/8 android-restricted 修复**:vivo 刘海设备使用正确实现并按 density 计算 dp;
  `ApplicationManager` 延迟获取 Application,反射失败保留 cause 并给出初始化提示;读取 build.prop
  自动关闭流;`DeviceUtil` 仅持有 application context。
- **AUD-11/12 录音与 AAC 输出校验**:`MicRecorder` 在录音前检查初始化及实际 recording state,权限或
  状态失败时只释放和回调一次;`AacEncoder` 在 csd0 缺失或不足 2 字节时丢弃输出,不再生成全零 ADTS。
- **CX-6/7 CameraX 空值与扩展缓存**:媒体预览和 URI 实际路径缺失时记录并安全返回;
  `ExtensionsManager` future 按 `ProcessCameraProvider` 缓存复用,失败后允许重试,视图销毁后不再回调 UI。
- **CPB-4 Drawable tint 移出绘制热路径**:图标在赋值或 tint 变化时 `mutate()` 并更新颜色,不再每帧
  `setTint()`。
- **HTTP-5 HTTP 诊断兼容性**:`BaseProgressObserver.onError` 记录完整 throwable;响应体判断改用公开
  API 复刻 HEAD、204、304、Content-Length 和 chunked 语义,不再依赖 OkHttp internal API。
- **LB-4 ByteBuffer 扩展测试**:覆盖 remaining 读取、copy/copyAll 内容与源状态恢复、大小端继承和空
  buffer。

### 新增 (Added)

- **`ScreenCapture.Builder.setMp4OutputFile(File?)`**：在交给 `ScreenDataListener` 的裸流之外,
  额外写一份 MP4（仅 `BY_IMAGE_2_H26X` 模式）。默认 `null`,不产生 MP4；监听器收到的内容一字未改,
  现有调用方不受影响。由 `MediaMuxer` 封装,轨道从编码器报告的 `MediaFormat` 开启。
  - **目标目录必须可写**。录制期间数据写入同目录临时文件，录制器完成封装并释放后才替换目标。
    进程中途被杀可能留下临时文件，旧目标保持不变，裸流不受影响。
  - **API 21-23 上请求 MP4 会把 H265 降级为 H264**：`MediaMuxer` 自 API 24 起才能写 HEVC 轨道。
    仅对设置了本项的调用方生效。实际编码格式可从 `Screenshot2H26xStrategy.encodeType` 读回。

- **HTTP-4 `BaseProgressObserver.cancel()` / `isDisposed`**:暴露取消入口,调用方可在页面销毁时
  终止订阅,避免向已销毁界面回调。
