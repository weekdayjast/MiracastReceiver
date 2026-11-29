# 已记录的待修复问题

## PR #51：停止清理结果与异步状态（P2，待修复）

记录日期：2026-11-29。来源：PR #51，审查提交 `c23844d`，合并提交 `6004019`。

1. `WfdSystemMain.kt` 的 disable 路径未汇总 `clearLocalServices` / `removeGroup` 的失败、异常和超时，可能保留此前 `setWFDInfo` 写入的 `success`。应等所有必要清理完成后再发布最终结果，并测试失败及超时。
2. `CastReceiverService.kt` 的 `wifi_display_on=1` 分支中，厂商执行器的异步成功回调仅检查 `!stopping && ok`，可能覆盖期间产生的 `p2pFailure`（如 Wi-Fi 已关闭或建组失败）。应优先保留失败状态，并测试回调期间网络状态变化。

以上两项暂不在 issue #24 的华为 Cast+ 回归修复中处理。
