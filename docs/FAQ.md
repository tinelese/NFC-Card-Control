# 常见问题 · FAQ

### 安装成功，为什么没有连接？ · Installed but disconnected?

核对小米智能卡版本名和版本码、LSPosed 授权和全部作用域，再按框架提示重启。打开「设置 → 诊断与维护」查看状态。Check both wallet version fields and all three scopes. Restart as directed by the framework.

### 为什么刚选完卡，自动切换没有发生？ · Why did my selection stay active?

手动选择有优先期，原生验证和定向入口也会保留钱包控制。测试智能选卡前先等待手动优先结束。A manual choice takes priority. Wait for that period to end before testing automatic selection.

### 简洁刷卡关闭后会怎样？ · What happens with simple swipe off?

小米原生页可以出现，智能选卡仍可工作。发现卡面滞后时请分别记录激活结果、动画、关闭重开后的卡片以及门禁响应。The native screen can remain visible during smart selection. Report the displayed card, the card after reopening and the reader outcome separately.

### 没有记录只能试两张吗？ · Is there a two-card limit?

可以尝试三张或更多符合条件的普通门卡。交通卡与银行卡不加入轮试。见[选择逻辑](SMART_SELECTION.md)。More than two eligible access cards are supported. Transit and payment cards are excluded from exploration.

### 如何清理记录？ · How do I remove learning data?

打开「设置 → 诊断与维护 → 清空学习数据」。此操作无法撤销。清理后重新检查状态。This removes module learning data. It leaves existing wallet cards in place.

### 能否关闭悬浮控制？ · Can I turn the floating panel off?

可从面板或通知停止。停止后仍可从应用进入卡片页。Stop the panel through its controls or notification. The app remains available.

### 如何订阅版本？ · How can I follow releases?

在 GitHub 仓库的 Watch 菜单选择 Custom 和 Releases。Select Releases in the repository’s custom watch settings.
