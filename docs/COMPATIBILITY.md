# 兼容性 · Compatibility

| 项目 | 目标或要求 | 验证范围 |
|---|---|---|
| Android | 13 及以上，最低 API 33 | 安装门槛，目标 API 36，编译 API 37 |
| LSPosed | libxposed API 102 | 模块入口、静态作用域和热重载声明已检查 |
| 小米智能卡 | 26.10.09.4.f，版本码 4230 | 同时匹配版本名和版本码。其他版本暂未适配 |
| 系统与 NFC 服务 | 小米系统，目标 Android 17 / NFC 17（37） | 需分别检查框架、钱包和 NFC 服务 |
| 普通门卡 | 钱包允许独立激活 | 参与受限重试和读卡器学习 |
| 交通卡 | 符合条件的卡片可参与评分 | 不进入门卡轮试 |
| 银行卡、需验证或常驻卡 | 使用原生流程 | 不参与独立激活 |

## 真机记录 · Device results

| 版本 / Build | 系统 / System | 双向选卡 / Two-way selection | 关闭简洁刷卡后首贴 / First tap with simple swipe off | 连续切卡动画 / Repeated transitions |
|---|---|---|---|---|
| 1.0.0 (148) | Xiaomi · Android 17 · 迁移前 / Previous application ID | 通过 / Pass | 通过 / Pass | 通过 / Pass |

以上结果来自迁移前同版 v148 的真机反馈。新包的应用身份、模块授权及存储位置已变更，尚未在真机复测。双向选卡包括从应用选卡后打开小米刷卡页核对，以及从小米刷卡页选卡后返回应用核对。首贴和连续动画在保留原生刷卡页的情况下验证。覆盖升级、锁屏、各类门禁放行和耗电量没有单独的测试结论。请按[验证步骤](TESTING.md)补充其他组合，省略序列号、卡号和地点。

These results refer to build 148 before the application ID change. The new installation has not been retested on hardware. A device tester confirmed selection in both directions between the app and Xiaomi Wallet, automatic selection on the first tap with simple swipe off, and consecutive switch animations. These results cover the reported phone and build. In-place upgrades, locked-screen behavior, individual reader outcomes and battery use have no separate measurements here. Other wallet versions and non-Xiaomi systems are outside the current target.
