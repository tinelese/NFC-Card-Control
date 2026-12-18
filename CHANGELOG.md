# 更新记录 · Changelog

## 1.0.0 (148)

- 从应用切换普通卡片后，在激活确认时同步小米刷卡页和钱包最近使用记录，保留后续手动操作。
- 关闭简洁刷卡时，原生页重新可见或重建列表会复核卡面。处理短暂离场后明确拒绝的请求，限制同目标重试。
- 支持本机学习、多张普通门卡尝试、独立刷卡页、悬浮控制、自定义卡面和主题。补充模块简介与许可信息。
- 统一应用标识为 io.github.tinelese.nfccardcontrol。请先停用早期版本，按[迁移说明](docs/INSTALLATION.md)单独安装并重新授权。

This release uses a new application ID. Disable the previous module and install separately. Confirmed selections now synchronize the native swipe screen and recent wallet cards. The module handles short interruptions, respects manual choices and limits retries. This release includes local learning, multi-card exploration, swipe shortcuts, custom covers and themes.
