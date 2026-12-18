# 构建与发布 · Building

项目使用 JDK 21、Gradle Wrapper 9.5.1、Android Gradle Plugin 9.2.1、Android 37.0 平台和 Build Tools 36.0.0。依赖从 Google Maven 和 Maven Central 获取。无需小米 APK、设备日志或签名文件即可运行云端构建。

| 工作流 | 用途 |
|---|---|
| [Build and test](../.github/workflows/ci.yml) | 主分支与拉取请求运行双变体单测、Lint、未签名 Release 构建及模块校验 |
| [Test APK](../.github/workflows/build.yml) | 手动构建临时调试包，供隔离测试使用 |
| [Documentation](../.github/workflows/docs.yml) | 检查文档链接、本地图片、双语入口、版本记录与模板 |
| [Release](../.github/workflows/release.yml) | 手动演练只读核验。正式标签在公开仓库中核验通过后发布已有草稿 |

CI 使用 [scripts/build.sh](../scripts/build.sh)。构建报告和未签名 APK 分开保存，用户应从 Releases 获取已签名的安装包。

## 维护者流程

1. 同步版本号、包内说明、变更记录和对应版本的中英文发布说明。在目标提交通过 CI 后保存 unsigned 产物。
2. 在受控签名环境中签署该提交的 APK，使用 tinelese 正式证书。新应用独立签名，不附带测试证书轮换链。仓库和 Actions 不接收签名私钥、密码或原始钱包材料。APK 内嵌提交号，单独提供同名校验文件，以免把依赖提交号的摘要写回该提交。
3. 用已签名的同一文件完成设备回归，登记已验证组合，再核对档案和校验文件。如提交发生变化，重新构建并复核产物。
4. 以完整提交 SHA 为目标建立草稿，只附正式 APK、同名 .sha256 与 CHANGELOG.md。手动运行 Release 进行核验。
5. 仅在完成公开审核后推送对应版本标签。工作流重跑 CI 并比对草稿、签名和包内文件。发生偏差时保留草稿并调查原因。

Use the pinned wrapper in a cloud runner with ANDROID_HOME set. Release builds are unsigned by default. Signing happens separately. A manual Release run only verifies a prepared draft. Publishing requires a matching version tag in the public upstream repository.
