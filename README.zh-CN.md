<div align="center">

<img width="108" alt="NFC Card Control" src="assets/branding/icon.png">

# NFC 卡片控制

[English](README.md) &nbsp; · &nbsp; [简体中文](README.zh-CN.md)

**靠近读卡器时自动选卡，随时可以在小米钱包手动切换。**

[![Release](https://img.shields.io/github/v/release/tinelese/NFC-Card-Control?color=08796e)](https://github.com/tinelese/NFC-Card-Control/releases/latest) [![Build and test](https://github.com/tinelese/NFC-Card-Control/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/tinelese/NFC-Card-Control/actions/workflows/ci.yml) ![Android](https://img.shields.io/badge/Android-13%2B-08796e) [![LSPosed](https://img.shields.io/badge/LSPosed-API%20102-08796e)](https://modules.lsposed.org/module/io.github.tinelese.nfccardcontrol/) [![License](https://img.shields.io/badge/Apache%202.0-with%20Commons%20Clause-365b60)](LICENSE)

[下载 APK](https://github.com/tinelese/NFC-Card-Control/releases/latest) &nbsp; · &nbsp; [LSPosed 模块市场](https://modules.lsposed.org/module/io.github.tinelese.nfccardcontrol/) &nbsp; · &nbsp; [安装指南](docs/INSTALLATION.md) &nbsp; · &nbsp; [兼容性](docs/COMPATIBILITY.md) &nbsp; · &nbsp; [常见问题](docs/FAQ.md) &nbsp; · &nbsp; [问题反馈](https://github.com/tinelese/NFC-Card-Control/issues/new/choose)

</div>

这是一个面向小米手机的 LSPosed 模块。它结合本次读卡器请求和本机学习记录，从钱包已有卡片中选出合适的一张。你可以保留小米刷卡页，双击电源键打开独立刷卡页，或在当前应用上方展开悬浮面板。

> **先看小米智能卡版本。** 当前适配 **26.10.09.4.f（4230）** 和 LSPosed **API 102**。Android 13 是安装下限。启用前请同时核对小米智能卡的版本名和版本码。

> **从旧版迁移时请先核对包名。** 两版均显示 1.0.0（148）。先停用旧模块并重启，再单独安装并授权 `io.github.tinelese.nfccardcontrol`。请阅读[迁移说明](docs/INSTALLATION.md)。

<!-- device-gallery-start -->
## 实机界面

界面截自真机运行的演示版，卡片和学习记录均为虚构数据。悬浮面板在演示应用内展示。手机边框和状态栏为示意图。

<p align="center">
  <img width="31%" alt="卡片首页" src="assets/screenshots/home.webp">
  <img width="31%" alt="自动学习" src="assets/screenshots/learning.webp">
  <img width="31%" alt="独立刷卡页" src="assets/screenshots/swipe.webp">
  <br>
  <sub>卡片首页 &nbsp; / &nbsp; 自动学习 &nbsp; / &nbsp; 独立刷卡页</sub>
</p>

<p align="center">
  <img width="31%" alt="个性卡面" src="assets/screenshots/customization.webp">
  <img width="31%" alt="悬浮面板" src="assets/screenshots/overlay.webp">
  <img width="31%" alt="深色模式" src="assets/screenshots/dark-mode.webp">
  <br>
  <sub>个性卡面 &nbsp; / &nbsp; 悬浮面板 &nbsp; / &nbsp; 深色模式</sub>
</p>

<!-- device-gallery-end -->

每张卡都能单独裁剪封面、设置场景图标。界面可选浅色、深色或跟随系统。学习页把最近的刷卡记录分成现场关联、协议关联和待复核观察，方便追查一次选卡的依据。

## 从安装到第一次刷卡

1. 先在小米钱包确认一张获授权的普通门卡可以使用，随身保留实体卡。下载正式 APK 和配套的 `.sha256` 文件，按[安装指南](docs/INSTALLATION.md)核对摘要和签名证书。
2. 在 LSPosed 启用模块，勾选小米智能卡（`com.miui.tsmclient`）、系统框架（`system`）和 NFC 服务（`com.android.nfc`），按提示重启。
3. 打开 **设置 → 诊断与维护** 确认连接，在小米智能卡里开启智能选卡。**简洁刷卡** 单独控制原生页显示，关闭后仍能自动选卡并看到切卡动画。
4. 在应用里选卡，打开小米刷卡页核对。再从钱包切回另一张，返回应用检查。等手动优先期结束后再试自动选卡，单独确认门禁是否放行。

## 一次靠近，如何选卡

![钱包资格、读卡器请求和本机场景共同决定保持、切换或有限尝试](assets/diagrams/smart-selection-zh.svg)

假设小区大门和车库共用一组 Wi-Fi。现场记录能缩小范围，却可能无法区分两个入口。一次完整、有效且指向唯一目标的读卡器请求，可以让模块在这次感应中试用目标卡。证据仍有冲突时，可以保持当前卡。手动选择优先。

| 卡片类型 | 场景评分 | 读卡器匹配与多卡尝试 |
|---|---|---|
| 符合条件的普通门卡 | 参与 | 参与 |
| 交通卡 | 符合条件时参与 | 不参与 |
| 银行卡、需验证或常驻激活的卡 | 由钱包处理 | 不参与 |

**还没有学习记录？** 有三张合格门卡时，可以按 **A → B → C** 依次尝试。结果未知时，将手机移开 **350 毫秒至 12 秒**，在 **45 秒** 的同一轮内重新靠近。新的读卡器请求仍可能支持继续使用当前卡。明确成功会结束本轮，卡片不会按定时器循环切换。

**如何确认切卡？** 钱包接收请求后，模块通过芯片回读或有效原生记录核对目标卡。手动切换确认后，同步钱包默认卡和最近使用记录。刷卡页可以单独刷新显示，无需重复激活。是否放行仍以门禁响应为准。

## 手机如何学习

![按明确成功、结果未知和明确失败分别处理刷卡证据](assets/diagrams/learning-zh.svg)

- **采集** · 使用感应发生时的有效现场。同一次采集重复回调只算一次。单纯激活卡片不会生成刷卡样本。
- **佐证** · 首次关联可为下次试用提供线索。没有其他卡冲突时，两次独立且一致的有效观察可以形成推断样本。预测本身不能证明交易成功。
- **纠正** · 明确的失败结果可以纠正近期观察。可在学习页复核关联，或通过 **设置 → 诊断与维护 → 清空学习数据** 删除学习记录。钱包中的卡片会保留。

学习在本机进行。根据配置和系统可用性，模块可能使用 Wi-Fi、蓝牙、基站与位置线索。可选的悬浮面板使用前台服务和通知。反馈问题前请隐去卡片标识、无线地址和地点。 [隐私与权限](PRIVACY.md)

## 源码导读

| 入口 | 关注点 |
|---|---|
| [SmartCoordinator](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/SmartCoordinator.java) · [SelectionFusion](app/src/main/java/io/github/tinelese/nfccardcontrol/core/SelectionFusion.java) | 感应生命周期、手动优先与信号冲突 |
| [TapExplorer](app/src/main/java/io/github/tinelese/nfccardcontrol/core/TapExplorer.java) · [ActivationController](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/ActivationController.java) | 重贴窗口、候选资格与激活确认 |
| [DailyLearning](app/src/main/java/io/github/tinelese/nfccardcontrol/core/DailyLearning.java) · [LearningPersistence](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/LearningPersistence.java) | 证据质量、样本纠正与存储上限 |
| [SwipePage](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/SwipePage.java) | 原生页面可见性和列表重建后的卡面同步 |

[架构](docs/ARCHITECTURE.md) · [选卡细节](docs/SMART_SELECTION.md) · [构建](docs/BUILDING.md) · [测试](docs/TESTING.md) · [贡献](CONTRIBUTING.md) · [安全反馈](SECURITY.md) · [更新日志](CHANGELOG.md)

## Star History

<a href="https://www.star-history.com/#tinelese/NFC-Card-Control&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=tinelese/NFC-Card-Control&amp;type=Date&amp;theme=dark">
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=tinelese/NFC-Card-Control&amp;type=Date">
    <img alt="Star History · NFC Card Control" width="100%" src="https://api.star-history.com/svg?repos=tinelese/NFC-Card-Control&amp;type=Date">
  </picture>
</a>

## 致谢与许可

感谢 LSPosed、libxposed、Robolectric 团队，以及在真实读卡器上反复验证并反馈页面表现的测试者。项目由 [tinelese](https://github.com/tinelese) 独立维护，与小米官方无关联。

项目源码按 [Apache License 2.0 with Commons Clause](LICENSE) 提供。销售限制以许可证中对 Sell 的定义为准。依赖项许可见[第三方声明](THIRD_PARTY_NOTICES.md)。
