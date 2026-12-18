# 验证与真机记录 · Testing

云端工作流运行两个构建变体的 JVM / Robolectric 测试、Release Lint、APK 打包和模块约束检查。可从 Actions 的 verification 下载报告。发布核验还检查正式签名、版本、权限和签名前后包内容。构建通过仍需真机验证。

## 真机最小回归

使用有权限的普通门卡 A、B，先确认小米钱包自身可以工作。准备一处已学习的读卡器，另备实体卡。保留原有学习记录。

| 场景 | 操作 | 逐项记录 |
|---|---|---|
| 覆盖升级 | 安装同包名候选版，按提示重启 | 版本、授权、已有学习和自定义卡面 |
| 应用 → 钱包 | 钱包停在 B，关闭页面，从应用选 A，等确认，再开钱包 | 原生页首次显示、返回应用、再次打开后的卡片 |
| 钱包 → 应用 | 在原生页换回 B，再查看应用 | 两端一致，旧回调未改回 A |
| 普通刷卡页 | 关闭简洁刷卡，手动优先结束后从错误卡开始 | 首贴的请求、激活、动画、实际门禁结果 |
| 连续切换 | 保留原生页，交替使用两个已学习场景，再同卡复刷 | 卡面更新、动画结束、未发生重复激活 |
| 简洁刷卡 | 开启后复测相同路线 | 卡片结果与原生页弹出情况 |
| 锁屏与恢复 | 息屏、亮屏、退到后台、重新打开 | 原生认证保留，旧页面不抢回选择 |
| 未学习场景 | 有条件时用三张普通门卡，多次移开再靠近 | 尝试顺序、手动打断、成功后停止 |

每轮记录系统、钱包版本、模块版本、简洁开关、起始卡、预期卡、实际激活卡、页面显示和门禁响应。时间用相对秒数。无需上传原始日志。能耗比较需固定设备、路线、亮屏时长与刷卡次数，单独记录空闲期和使用期。

Record phone model and software versions without serial numbers. Track the requested card, confirmed activation, visible animation and physical outcome separately. Repeat with simple swipe on and off. Report redacted results through the compatibility form.
