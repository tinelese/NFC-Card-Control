# 智能选卡 · Smart selection

![选卡流程](../assets/diagrams/smart-selection-zh.svg)

## 先看候选资格

钱包允许刷卡、无需原生验证、无常驻激活要求的门卡或交通卡才可能进入评分。普通门卡另有独立的候选集合，用于读卡器请求匹配、门卡学习与多卡尝试。银行卡保留原生流程。手动选卡优先，已触摸的页面不会被旧请求重新拉回。

## 有记录时

读卡器请求与现场线索各有时效。模块会检查候选是否仍在卡片列表中、现场是否变化、用户是否刚做过选择。出现冲突时可能保留当前卡。简洁刷卡控制原生感应页是否显示，智能选卡另有总开关。

## 没有学习记录时

假设有 A、B、C 三张符合条件的门卡。第一次从 A 开始，结果未知时移开手机再靠近，可能尝试 B。再次有效靠近时还可以尝试 C。顺序取决于候选排序、已有证据及排除项。明确成功、手动选择或场景变化可以结束本轮。

- 一轮最长 45 秒，常规重贴需离场 350 毫秒至 12 秒。再次贴近后会短暂等待具体协议请求。
- 持续贴住时，新的有效读卡证据也可能触发有限尝试。卡片不会按定时器不断轮换。
- 原生页明确拒绝一次切换后，若短暂断场恢复并再次收到完整的同目标请求，模块会复核原感应、卡片状态和用户操作，最多补交一次。超时或结果不明时不会据此补交。

## 激活、显示与学习

服务接收请求、确认目标卡、页面显示、门禁放行分别判断。模块手动选卡在芯片回读或有效原生记录确认后同步默认卡和最近使用记录。已打开的普通原生页会在重新可见时复核显示。动画不能证明门禁放行。缺少结果的尝试也不能直接作为一次成功学习。

## 哪些记录可以学习

![本机学习流程](../assets/diagrams/learning-zh.svg)

[DailyLearning](../app/src/main/java/io/github/tinelese/nfccardcontrol/core/DailyLearning.java) 根据感应身份、证据来源和采集记录去重。它使用刷卡当时的现场，不用离开后采集的信号补齐。仅有基站或随身设备时，缺少能区分场景的特征。

| 收到的信号 | 处理路径 |
|---|---|
| 仅激活成功 | 不生成刷卡样本 |
| 首次交互有可用实测特征 | 可保留试用关联，供下次匹配，门禁结果仍未知 |
| 手动换卡后出现可归因的交易 | 建立定向关联，保留交易结果的真实状态 |
| 同场景的多次上报 | 至少两次有效且独立的观察一致、没有竞争卡冲突时，才可推断关联。重复回调不能增加到访次数 |
| 明确解析成功或失败 | 成功时使用有效现场建立可信样本。失败时纠正近期观察，不写入成功样本 |

[LearningPersistence](../app/src/main/java/io/github/tinelese/nfccardcontrol/hook/LearningPersistence.java) 对本地数据限制容量并检查格式。持久化上限包括 240 条样本、240 条行程与 120 条待复核观察。用户可以查看、纠正或清理学习数据。

## English

Eligible transit cards can participate in scoring. Only ordinary access cards enter multi-card exploration, which supports more than two cards. A fresh approach or qualified reader evidence can select another card. A manual choice takes priority. A successful activation alone does not establish a successful transaction. Inspect the physical reader separately.
