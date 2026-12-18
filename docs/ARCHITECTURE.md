# 架构 · Architecture

| 边界 | 主要代码 | 职责 |
|---|---|---|
| 模块界面 | [MainActivity](../app/src/main/java/io/github/tinelese/nfccardcontrol/MainActivity.java)、[CardActivity](../app/src/main/java/io/github/tinelese/nfccardcontrol/CardActivity.java) | 卡片列表、学习记录、设置与独立刷卡页 |
| 框架与进程 | [NfcModule](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/NfcModule.java)、[Contract](../app/src/main/java/io/github/tinelese/nfccardcontrol/core/Contract.java) | 识别目标进程和版本，使用静态作用域 |
| 钱包协调 | [SmartCoordinator](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/SmartCoordinator.java) | 管理感应、手动优先、卡片修订和过期回调 |
| 候选决策 | [SmartEngine](../app/src/main/java/io/github/tinelese/nfccardcontrol/core/SmartEngine.java)、[TapExplorer](../app/src/main/java/io/github/tinelese/nfccardcontrol/core/TapExplorer.java) | 评分、现场连续性和有限的多卡尝试 |
| 执行与确认 | [ActivationController](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/ActivationController.java)、[XiaomiCardBackend](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/XiaomiCardBackend.java) | 提交前复核，区分拒绝、接受、芯片回读与原生记录 |
| 原生页面 | [SwipePage](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/SwipePage.java) | 根据可见性、焦点和列表变化更新卡面。页面更新不重复发起硬件切换 |
| 本机学习 | [LearningPersistence](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/LearningPersistence.java) | 校验、恢复和保存学习状态 |

## 时序边界

1. 每次靠近、选卡尝试和用户选择各有身份。异步完成时重新核对当前状态。
2. 缺少可信证据时保留未知状态。显示卡面和获得门禁放行分别记录。
3. 更新在主线程合并处理。页面不可见时等待窗口事件，页面释放时移除监听。
4. 只有经过确认的卡片才用于更新最近使用记录。手动操作或定向入口会限制自动同步。

The coordinator owns selection state. The backend verifies card eligibility and the page reflects the confirmed selection. Host versions are checked independently of Android installation requirements. See [selection rules](SMART_SELECTION.md) and [test coverage](TESTING.md).
