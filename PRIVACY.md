# 隐私与权限 · Privacy

智能选卡在设备端执行。模块与小米钱包、系统框架和 NFC 服务协作，宿主应用和系统服务各有自己的数据处理方式。

| 信息或权限 | 用途与控制 |
|---|---|
| 卡片标识、名称、选卡时序 | 显示候选、核对实际激活、关联本机学习记录。仅在已授权的设备上使用 |
| Wi-Fi、蓝牙、基站与位置线索 | 依据系统可用性和配置辅助判断现场。减少可用线索可能降低识别能力 |
| 读卡器请求与交易反馈 | 区分当前请求、未知结果和可确认的学习。诊断中可能包含协议标识 |
| 图片 | 选择、裁剪并保存卡面。请使用有权使用的图片 |
| 悬浮窗、通知、特殊用途前台服务 | 用户主动启用悬浮面板时展示控制和停止入口。可从面板或通知停止 |
| 模块环境权限 | 签名级自定义权限。模块与宿主通过受限接口交换状态 |

从「设置 → 诊断与维护 → 清空学习数据」删除模块学习记录，操作不可恢复。请留意清理结果。停用模块不会自动清空记录。清理学习记录会保留钱包原有卡片和位置。卸载前请考虑本地设置和卡面可能丢失。

公开反馈请把卡片改为 A、B，把时间改成相对秒数。移除 AID、卡号、无线地址、基站、坐标、地点、设备标识、账号、通知和完整日志。截图拍摄前清理状态栏，分享前检查图片元数据。

Learning runs on the device. Nearby radio signals, reader observations and card choices can carry sensitive context. Disable the floating panel through the panel or notification. Clear learning data in 设置 → 诊断与维护. Redact identifiers and locations before sharing anything. Host services have their own data practices.
