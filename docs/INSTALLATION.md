# 安装与升级 · Installation

先核对[适配范围](COMPATIBILITY.md)。请使用已有使用权限、能在小米钱包正常刷卡的卡片。首次试用时随身带好原卡。

1. 到 [Releases](https://github.com/tinelese/NFC-Card-Control/releases) 下载同一版本的 APK 和 SHA-256 文件。开发构建使用其他签名。
2. 在下载目录核对文件，再使用 Android SDK Build Tools 检查签名。以下以 1.0.0 为例。

```sh
sha256sum -c NFC-Card-Control-v1.0.0.apk.sha256
apksigner verify --verbose --print-certs NFC-Card-Control-v1.0.0.apk
```

正式签名证书 SHA-256 为 `571c62e5608013f4d2e6a6d8d9ece4badb330a0459806a8e6c9782e964a8bd3c`。

3. 安装后在 LSPosed 启用「NFC 卡片控制」，确认静态作用域为小米智能卡（`com.miui.tsmclient`）、系统框架（`system`）和 NFC 服务（`com.android.nfc`）。按框架提示重启相关进程或设备。
4. 打开「设置 → 诊断与维护」，确认模块连接和组件版本。智能选卡总开关沿用小米智能卡设置。悬浮控制需要单独开启。
5. 手动选一张普通门卡，打开小米刷卡页核对，返回应用再看一次。测试自动选择时先结束手动优先，并确保有可用的场景或读卡器记录。

## 旧版迁移

正式包的应用 ID 为 `io.github.tinelese.nfccardcontrol`。早期安装可能也显示 1.0.0（148），请通过应用信息中的包名区分。旧包与本包是两个独立应用，无法覆盖升级。仅此一次需要迁移。

1. 记录原有设置，保留自定义封面原图。先在 LSPosed 中停用旧模块，停止旧悬浮窗并重启设备。
2. 安装新包，仅为新模块授予以上三个作用域。按需重新授予悬浮窗和通知权限。不要同时启用两个版本。
3. 重新设置偏好与卡面。本次迁移没有自动转移学习记录，可能需要重新学习。保留旧安装直至确认新包可用。卸载旧版会删除其应用数据。
4. 若需回退，先停用新模块并重启，再启用仍保留的旧版。以后请从同一应用 ID 的正式发行版更新。

## English

Install `io.github.tinelese.nfccardcontrol` separately. Earlier builds can display the same version number. Save your settings and cover originals, stop the old overlay, disable the previous module and restart. Enable only the new module in all three scopes and restart as prompted. Settings, covers and learning history do not migrate automatically. Keep the old installation disabled until the new one works.

Verify the checksum and signing certificate above. Open 设置 → 诊断与维护, enable smart selection in Xiaomi Smart Card and check manual selection with an authorized access card. Keep a physical fallback.
