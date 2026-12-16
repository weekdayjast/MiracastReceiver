# 已记录的待修复问题

## 116：iPad mini 2 / iOS 12.5.8 在宣告 4K 镜像能力时黑屏（待修复）

记录日期：2026-12-16。接收端为 116（SONY KD-75X85L），v1.2.20、UxPlay 后端，包含本地提交 `4deb1c5`。发送端为用户提供的 iPad mini 2，iOS 12.5.8，屏幕镜像，User-Agent 为 `AirPlay/387.2`。

接收端宣告 3840×2160 时，iPad 成功建立 IPv6 AirPlay 控制和视频 TCP 连接，播放页打开但黑屏。日志有 `mirror running: 1`，未见视频尺寸、编码格式或解码器启动记录。停止并重新连接后仍黑屏。

在隔离构建中将 AirPlay 宣告尺寸限制为 1920×1080 后，用户重新连接并确认画面恢复。22:18:16 的日志记录镜像输入为 810×1080、H.264，使用 `OMX.MTK.VIDEO.DECODER.AVC` 成功解码首帧。对照包构建、Release Lint 和 185 项单元测试通过。

目前仅确认改变宣告分辨率可以影响该设备的结果，尚未确认具体协议根因。不能据此认定电视不能解码 4K，或仅归因于 iPad 性能。后续需对比两种尺寸下的握手和视频首包，检查旧版 iOS 的能力协商兼容性，再决定是否按客户端适配或提供兼容选项。

按用户要求撤回统一限制 1080p 的实验，恢复此前支持宣告 4K 的 Gallery 修复版，保留 DLNA 发现、相册切图和 UIBC 修复。实验改动未提交到主分支。本问题仍待修复，恢复后旧 iPad 黑屏可能再次出现。

诊断日志保存在工作区 `_review55-14b73cd/moon116/ipad-mini-black.log`，1080p 对照构建位于 `_review55-14b73cd/ipad1080/`。

## PR #51：停止清理结果与异步状态（P2，待修复）

记录日期：2026-11-29。来源：PR #51，审查提交 `c23844d`，合并提交 `6004019`。

1. `WfdSystemMain.kt` 的 disable 路径未汇总 `clearLocalServices` / `removeGroup` 的失败、异常和超时，可能保留此前 `setWFDInfo` 写入的 `success`。应等所有必要清理完成后再发布最终结果，并测试失败及超时。
2. `CastReceiverService.kt` 的 `wifi_display_on=1` 分支中，厂商执行器的异步成功回调仅检查 `!stopping && ok`，可能覆盖期间产生的 `p2pFailure`（如 Wi-Fi 已关闭或建组失败）。应优先保留失败状态，并测试回调期间网络状态变化。

以上两项暂不在 issue #24 的华为 Cast+ 回归修复中处理。

## 116：AirPlay 镜像照片后半屏反色（待实机复验）

2026-11-29，在 116（SONY KD-75X85L）测试提升 AirPlay 镜像清晰度时，用户反馈屏幕中间出现分割线、一半正常一半反色，重启电视后恢复。该候选版本动态调用 `SurfaceHolder.setFixedSize()`，随 iPhone 镜像切换 `998×2160` 和 `3840×2160` 的 RGB Surface 缓冲。重启后的系统截图颜色正常，现有日志不足以确认异常发生在解码、合成还是面板输出阶段。

已撤回这项未提交的缓冲尺寸改动，恢复跟随布局的显示缓冲，并保留 `AirPlayDisplay` 输入尺寸日志。回退后的开发包已覆盖安装到 116，接收服务及 Cast+ 初始化正常。Cast+ 音频焦点修复不受影响。半屏反色的根因和回退后的实机稳定性仍需确认；AirPlay 提高清晰度的方案暂不视为完成。v1.2.18 不包含这项动态缓冲尺寸改动，也不宣称半屏反色已解决。

## 116：AirPlay 镜像输出降采样及分辨率标注（待修复）

记录日期：2026-11-30。环境：116（SONY KD-75X85L，Android 12），v1.2.18 旧包名兼容构建，UxPlay 后端，iPhone 屏幕镜像。

页面显示“源分辨率 998×2160、显示分辨率 499×1080”。实测数据如下：

| 层级 | 尺寸 | 证据 |
| --- | --- | --- |
| 镜像输入及解码 | 998×2160 | `AirPlayDisplay` 输入日志、`VideoRenderer` 和系统媒体指标 |
| 应用界面 | 1920×1080 | `dumpsys display` 的 `mOverrideDisplayInfo` |
| 实际 EGL 输出缓冲 | 499×1080 | `VideoPipeline` viewport 日志；SurfaceFlinger `activeBuffer=[499x1080:512,RGBx_8888]`，512 为缓冲 stride |
| 电视物理面板 | 3840×2160 | `dumpsys display` 的 `mBaseDisplayInfo` |

当前 UxPlay 渲染适配经 `VideoPipeline` 把解码画面绘制到随 SurfaceView 布局变化的缓冲。1080p 界面内竖屏镜像等比适配为 499×1080，输出阶段先降采样，再由电视显示系统放大到物理面板，造成细节损失。问题已定位到当前项目的 OpenGL → Android Surface → 显示合成路径；现有证据不能认定为 UxPlay 上游协议或解码缺陷。

`PlayerActivity.currentDisplaySize()` 读取的是 View 的宽高，因此页面“显示分辨率”实际表示界面中的渲染区域，并非物理面板分辨率。后续应明确区分镜像输入、渲染缓冲和物理面板尺寸；仅调整显示数字不能消除降采样。

此前动态调用 `SurfaceHolder.setFixedSize()` 提升缓冲尺寸的方案，因测试期间出现半屏反色已撤回，不能直接恢复。后续需验证安全的高分辨率输出方案，覆盖竖横屏切换、照片打开/退出、重连及长时间播放，同时排查半屏反色的触发条件。本次仅记录，不修改渲染逻辑。
