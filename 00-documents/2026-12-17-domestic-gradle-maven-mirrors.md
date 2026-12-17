# Gradle 与 Maven 国内镜像配置

日期：2026-12-17。仅调整下载来源和仓库顺序，不升级 Gradle、插件或依赖版本。

## 下载来源

- Gradle 9.4.0：华为镜像 `https://mirrors.huaweicloud.com/gradle/gradle-9.4.0-bin.zip`。
  `distributionSha256Sum` 使用[官方校验值](https://gradle.org/release-checksums/)：
  `60ea723356d81263e8002fec0fcf9e2b0eee0c0850c7a3d7ab0a63f2ccc601f3`。
- 插件仓库：阿里云 Google、Central、Gradle Plugin 镜像在前，原官方仓库在后。插件的 Google
  镜像只查询 Android、Google、AndroidX 相关 group，减少其它插件的无效查询。
- Maven 依赖：阿里云 Google、Central 镜像在前；Public 镜像只负责 `com.tencent.mars`。
  腾讯 Maven Public 镜像只查询 `com.leovp.android`、`io.karn`、`com.github.*`，作为 JitPack
  依赖的国内镜像。Google、Maven Central、原 JitPack 和既有 Sonatype snapshots 来源在后。
- 独立消费端工程 `10-configs/ffmpeg-runtime-consumer-test` 同步使用上述镜像。
  其 `mavenLocal()` 保持最优先，用于消费验证脚本发布到临时本地仓库的模块，不产生网络下载。

镜像地址依据[阿里云说明](https://help.aliyun.com/zh/document_detail/436767.html)核对；移除原先的
清华候选地址和混作 Maven 仓库的腾讯 Gradle 发行包目录；腾讯 Maven Public 只保留上述定向用途。

## 回退边界

[Gradle 原生依赖解析](https://docs.gradle.org/current/userguide/declaring_repositories_basics.html)
按仓库声明顺序查找。镜像未提供模块元数据时继续查询后续官方仓库。另为 Google、Central、
Gradle Plugin 镜像及腾讯 JitPack 镜像设置对应上游的 `artifactUrls`，覆盖镜像有元数据但缺少
JAR/AAR 文件的情况；Public 镜像的 mars-xlog 文件已核实可用，没有杜撰其上游地址。
`artifactUrls` 只补文件来源，不额外搜索 POM；网络超时或服务器错误也不保证自动跨仓库重试。
当前使用 Gradle 9.4.0 支持的 API；将来升级工具链应核对其
[弃用与迁移规则](https://docs.gradle.org/current/userguide/upgrading_version_9.html)。

[标准 Wrapper](https://docs.gradle.org/current/userguide/wrapper_plugin.html)只有一个发行包 URL。
华为镜像不可用时，可将 `gradle/wrapper/gradle-wrapper.properties` 的 `distributionUrl`
改回以下官方地址，并保留同版本校验值：

```properties
distributionUrl=https\://services.gradle.org/distributions/gradle-9.4.0-bin.zip
```

本次没有修改 Wrapper 启动脚本或增加自定义下载器。未来升级 Gradle 时应同时更新 URL 中的版本
与官方 SHA-256，不能把 9.4.0 的校验值用于新版本；历史版本升级 stash 未恢复或改动。

## 本机核验

JDK 17、SDK 36、NDK 29 与 CMake 3.22.1 可用。配置变更前工作区干净，原有本地配置未覆盖。

候选镜像检查发现：腾讯地址对 Python 下载返回正确 ZIP，但对仓库原有 Java Wrapper 下载器返回
不足 1 KB 的脚本内容，官方 SHA-256 校验因此失败。没有放宽校验或把该响应当作发行包使用。
南京大学镜像通过相同下载器完整下载 137842516 字节，校验与官方一致；随后标准 `./gradlew --version`
也实际完成镜像下载与校验，并报告 Gradle 9.4.0。

主工程最终验证命令：

```bash
flock /tmp/android-review-gradle.lock ./gradlew \
  assembleDebug :demo:assembleDevDebug :demo-dex:assembleDebug ktlintCheck detekt \
  --rerun-tasks --max-workers=1 --console=plain --info
```

独立消费端空壳 App 验证：

```bash
ANDROID_HOME=/path/to/android-sdk flock /tmp/android-review-gradle.lock ./gradlew \
  -p 10-configs/ffmpeg-runtime-consumer-test :app:assembleDebug \
  -PffmpegVersion=mirror-validation \
  --refresh-dependencies --rerun-tasks --max-workers=1 --console=plain --info
```

首轮主工程另加 `--refresh-dependencies`，完成镜像更换后的远端元数据与文件校验。结果 exit 0，
`BUILD SUCCESSFUL in 10m 6s`，1411 个任务实际执行；不以此替代随后文件兜底与过滤补充后的最终验证。

实际执行另加载本机临时 init 脚本，仅打印生效的仓库与文件兜底地址，不替换或修改仓库。日志已显示插件
与 AGP 从阿里云镜像查询、下载或根据校验值复用本地文件；不把所有缓存文件表述为重新下载。
首轮中，`io.karn:notify:1.4.0` 在 Google、Central、Public 三个国内镜像均未找到元数据，随后从
原 JitPack 源下载，实际验证了镜像缺失后的上游兜底。`DeviceCompat` 首轮也从 JitPack 解析；
补齐定向腾讯镜像后，最终运行中其 POM、module 元数据与 AAR，以及 XXPermissions 的 POM/AAR，
均优先从腾讯镜像核对或复用。运行时仓库清单也打印出对应的 `artifactUrls` 上游地址。
消费端未指定 FFmpeg 模块，不发布任何产物；仅验证其仓库、插件与空壳编译，不宣称重新完成六种
Native capability 消费用例。加入文件级兜底和 group 过滤后重新执行最终编译，避免以修改前的
成功记录替代最终配置验证。

最终主工程结果：exit 0，`BUILD SUCCESSFUL in 2m 37s`，1411 个任务实际执行；全体激活模块的
Debug 组装、`:demo:assembleDevDebug`、`:demo-dex:assembleDebug` 均通过。根项目及 36 个子项目的
ktlintCheck / detekt 全部实际执行通过，没有以 UP-TO-DATE 代替本轮检查。
消费端空壳工程结果：exit 0，`BUILD SUCCESSFUL in 37s`，33 个任务实际执行。

日志位于本机 `/tmp/android-domestic-mirrors-wrapper-final-dec17.log`、
`/tmp/android-domestic-mirrors-build-dec17.log`、`/tmp/android-domestic-mirrors-build-final-dec17.log`
和 `/tmp/android-domestic-mirrors-consumer-dec17.log`。本轮没有执行单测、仪器测试或真机测试，
不把组装成功表述为运行期验证；现有 Gradle 弃用提示仍存在。

最后核对配置内容哈希与实际构建时一致，git diff --check 与新增文档格式检查通过。
变更保留在工作区，未暂存、提交或推送；没有修改版本目录、本地配置、AGENTS.md、Claude 配置、
Native 二进制或历史升级 stash。

## 后续调整：改用华为镜像

用户随后明确要求 Gradle 从华为镜像下载。仅将发行包 URL 从南京大学改为
`https://mirrors.huaweicloud.com/gradle/gradle-9.4.0-bin.zip`，版本和官方 SHA-256 保持不变，
Maven 仓库配置未再修改。

实际执行 `flock /tmp/android-review-gradle.lock ./gradlew --version --console=plain`，完整下载
华为镜像发行包并通过既有官方校验，exit 0，输出 Gradle 9.4.0，revision 为
`b631911858264c0b6e4d6603d677ff5218766cee`。日志：本机 `/tmp/android-huawei-wrapper-dec17.log`。
此项验证下载完整性及启动；前述编译和质量检查属于同版本 Gradle 下的上一阶段记录，未重复执行。
