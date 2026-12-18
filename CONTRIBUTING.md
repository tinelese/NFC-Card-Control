# 参与项目 · Contributing

先阅读[许可](LICENSE)和[隐私说明](PRIVACY.md)。使用相应的 Issue 模板描述复现步骤，安全问题请参阅[安全反馈](SECURITY.md)。

- 每个改动聚焦一个问题，补充能复现旧行为的测试。使用虚构卡名和合成数据。
- 涉及选卡时分别检查手动优先、原生验证、重复事件、迟到回调和离场。界面改动检查深浅主题、大字体及返回行为。
- 请勿提交厂商 APK、反编译材料、真实卡片、个人诊断、密钥或生成的构建产物。仅提交有权按项目条款分发的内容。
- 在拉取请求中列出行为变化、验证范围和未测试事项。由云端 CI 执行构建与回归。对外功能变化请同步两份 README。

Keep each change focused, include a regression test with synthetic data and document remaining device checks. Preserve native verification and manual selection. Submit only material you can distribute under the project terms.
