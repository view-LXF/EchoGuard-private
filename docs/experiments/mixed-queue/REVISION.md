# 更正叫号、同尾号和过期音频

本轮以 [8000abe5](https://github.com/view-LXF/EchoGuard-private/commit/8000abe5d9b2cb2b309928a49eed54bfe23f27aa) 为起点。一个人同时监听 38 和 A38 时，识别器可能先交出“请38号顾客”，下一次才交出“请A38号顾客”。严格模式下，同一串数字的任务等终句再决定。中途移除竞争项也不会释放已暂缓的半句。明确叫到两位顾客时保留两个结果。038 和 38 保持不同。

[首轮复现](https://github.com/view-LXF/EchoGuard-private/actions/runs/50609425701)和[修复后复测](https://github.com/view-LXF/EchoGuard-private/actions/runs/50609726011)覆盖先导提示、更正、序数、窗口和全角字母。[第二轮反例](https://github.com/view-LXF/EchoGuard-private/actions/runs/50610200792)补充了删除竞争任务、口语字母、连续更正和互换降噪候选。

## 同一批文本，两个平台

[固定输入生成器](../../../scripts/queue_eval/ticket_matrix.py)枚举 10 到 99、保留或补一位前导零，分别加 A、B、D、H 或不加字母。900 个号码各生成以下四种句子，每句单独比对同尾的 10 个任务。每个平台 36,000 对中 2,700 对应自动提醒，33,300 对应无提示。其他号按固定顺序选取一个不同的前缀。两端逐条对照同一份 UTF-8 输入，SHA-256 为 `bc4699b44b8b8e44a6b390c122cadee3f1c41cc990c50ea0ca4efedf375a2b6e`。

| 句型 | 例句 | 期望结果 |
| --- | --- | --- |
| 直接叫号 | 请38号顾客取餐 | 只提醒 38 |
| 去其他窗口 | 请38号顾客到A38号窗口取餐 | 只提醒 38 |
| 指路 | 请到38号取餐窗口 | 全部保持安静 |
| 明确改号 | 请A38号顾客，更正为38号顾客取餐 | 只提醒 38 |

[两端实跑](https://github.com/view-LXF/EchoGuard-private/actions/runs/50610023085)中，旧 Android 对已撤销的号误自动 900 次，另有更正后的纯数字号 180 次漏报。旧 Windows 对已撤销的号误自动 900 次。修复后两端各 36,000 对均符合预期。这里用完整句子的主路规则，未测语音识别、噪声、延迟或人群差异。流式测试另用样本位置模拟两次改写、静尾和超时。孤立任务已经响过后才出现的口头更正，无法撤回之前的声音。

## 为什么需要三版逐行复查

[ffaf396](https://github.com/view-LXF/EchoGuard-private/actions/runs/50610404581)提前筛掉候选后重新进入了重读分支。限定为对已选定的一对候选做最后检查，可以拒绝已撤回或仅指地点的证据，并保留原来的重试时机。三版都独立编译，使用相同存档。下表每格依次为判定、路径和重试标志。

| 输入、监听目标 | 8000abe5 | ffaf396 | [恢复后](https://github.com/view-LXF/EchoGuard-private/actions/runs/50611816971) |
| --- | --- | --- | --- |
| initial · v1_32_A · 32 | MISS / incomplete / false | MISS / incomplete / true | MISS / incomplete / false |
| followup · v1_356_A · 356 | MISS / incomplete / false | MISS / incomplete / true | MISS / incomplete / false |
| followup · v1_356_H · 356 | MISS / none / false | MISS / none / true | MISS / none / false |
| roles · s086_a753_pos_call_presto · A753 | REVIEW / queue_retry / true | MISS / none / true | REVIEW / queue_retry / true |

前三行只改变了实际转写的重试标志，理想文本未变。1,460 对恢复到完整摘要 `46da6b4a97c8fbaad9e0be784fb73f04452499c9cf9b41061850d69d7b1d99ec`。失败版摘要 `e783215b8e4930241b64f494e828b75f5de72a442bc2c98abcda63e63ecb056c` 单独复现。早期 [c8b9ef1 的四个“闻到”误判](README.md)有不同成因，另测 20 对。

最后一行来自另 1,741 对，发生了[实际漏报](https://github.com/view-LXF/EchoGuard-private/actions/runs/50611106466)。辅助读法里有“敬I七五三号顾客”，慢速重读为“敬爱七五三号顾客”。把噪声中的孤立字母当成另一个明确叫号会否决这次核对。现在额外的票号冲突判断要求有清楚的叫号开头或分隔。带明确引导的 I753 继续阻止 A753 核对，未依据监听目标补字母，重读不允许自动播放。

[回归脚本](../../../scripts/queue_eval/mixed_regression.py)也固定了外部五组的样本顺序、编号、目标和正负标签。相对 8000abe5 全部逐项恢复。相对更早的规则，`ho_k_9207` 和 `v1_13_positive_pcafe` 的真号仍从自动降为辅助核对。实际合成语音转写中，仍有 30/104 个同尾号误核对、1/232 个错字母误核对，第三组字母真号仍漏 30/48。Windows 旧版音频实验的 9/33 没有重测，不更新这个数字。

## 程序验证范围

- Android 通过任务快照、采集代次和单调时间限制重听。排号变更后，旧帧、语音预读和主动查看不能进入新排号窗口。通用回听与环境声音检测有各自的用途。关闭监听会清空缓存。系统通知的操作有效期为 15 秒，历史反馈仍校验当前任务。
- Windows 用独立的单调时间判断 15 秒回放期限。删改、暂停、到期会擦除对应原声和增强音频。页面在解码后再次检查时限。Linux 上的 Mono 编译、规则检查与 Node 模拟时钟不覆盖实际 WebView2 宿主、声卡或系统音量恢复。
- 在已有分支的工作流中，`[queue-ci]` 运行冻结数据、双端文本矩阵和历史回归，`[desktop-ci]` 编译桌面源码并运行核心与页面检查，`[android-ci]` 核对 Sherpa AAR、编译手机模块并跑手机和手表单测。验证不上传 APK、EXE 或录音。

## 仍需实测

先做[原来的单任务短表](field/README.md)，对照真实叫号的错报、漏报、首次延迟和重复提示。再做[多任务补表](field/COMPETING.md)。多任务结果与单任务、文本穷举和历史语音转写分别报告。尚无真人结论，也没有测得相对其他产品的准确率优势。
