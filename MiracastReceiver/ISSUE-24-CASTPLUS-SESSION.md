# Issue #24：v1.2.17 华为无线投屏连接后断开

## 反馈与定位

来源：https://github.com/weekdayjast/MiracastReceiver/issues/24

nova 10 / HarmonyOS 4.2 在 v1.2.16 可使用控制中心无线投屏，升级 v1.2.17 后仍能发现接收端，但连接后电视偶尔闪一下，手机显示投屏中约 1–2 秒后断开。图库和其他投屏方式正常。

`69d5cec` 引入统一 session 后，`PlaybackSessions.begin()` 会为所有协议申请应用音频焦点；监听到 `AUDIOFOCUS_LOSS` 或 `AUDIOFOCUS_LOSS_TRANSIENT` 时执行 `stop()`，进而关闭页面并断开当前发送端。

本地原始 `HuaweiCastPlusEngine.jar` 中的 `com.huawei.hisight.hisight.media.decoder.audio.a.b()` 在启动音频解码时另行调用 `AudioManager.requestAudioFocus(listener, STREAM_MUSIC, AUDIOFOCUS_GAIN_TRANSIENT)`，停止时用自己的 listener 释放焦点。因此 Cast+ 启动音频会与统一管理器的独立焦点请求冲突，管理器可能把 SDK 的正常焦点接管当成整个会话被抢占，主动断开投屏。

原 session 统一改动中的华为设备验证日志包含 `WfdSessionHandler` / `RtpReceiver`，覆盖的是标准 Miracast。它不能代替 nova 10 使用的华为 Cast+ SDK 路径验证。

## 修复

- Cast+ 继续参加统一 session 仲裁，仍会在 AirPlay、DLNA、Miracast 或 Google Cast 接管时关闭页面并断开旧连接。
- Cast+ 的音频焦点由原始 SDK 申请和释放；统一管理器不再为它另行申请，也不以应用音频焦点申请结果阻止它打开播放页。
- 切入 Cast+ 时释放之前的应用焦点请求，按请求代次隔离延迟回调，避免旧焦点丢失事件断开 Cast+ 或后续的新会话。
- 其他协议保留应用焦点申请、申请失败时拒绝播放，以及有效焦点丢失时停止播放的行为。

## 验证

新增 `PlaybackFocusControllerTest`，覆盖 Cast+ 音频启动、应用焦点不可用、其他协议切入 Cast+、Cast+ 被其他协议替换、旧焦点回调迟到、正常焦点丢失、应用焦点申请失败。

JDK 17 下运行 `:app:testDebugUnitTest -PuseUxPlay`：152 个测试全部通过（新增 7 个，无失败或跳过）。

`:app:assembleRelease -PuseUxPlay` 及 `lintVitalRelease` 通过，生成 ARM32、ARM64 和通用未签名 APK。构建使用仅暴露 API 36 的临时 SDK 视图，绕开本机旧版 Lint 对已安装 API 37.0 元数据的解析错误；未修改系统 SDK，构建结束后恢复原 `local.properties`。本修复尚未发布。

已将 ARM32 修复包覆盖安装到测试电视 `192.168.2.116`（SONY KD-75X85L，Android 12），使用原包名 `com.weekd.miracastreceiver` 和匹配的签名保留设置；启动后开启 Cast+，首页显示“Cast+ 接收已就绪”。这只验证了安装和初始化，尚未确认手机端实际投屏结果。

实际 nova 10 / 索尼 K-85XR51Z 验证尚待完成。回归测试时应覆盖：首次无线投屏持续播放及声音、手机主动断开后重连、Cast+ 与 AirPlay / DLNA / Miracast 双向切换，以及图库照片和视频投送。

PR #51 的两项 P2 问题独立记录于 `KNOWN-ISSUES.md`，本次未修改其代码。
