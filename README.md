# 听界 EchoGuard

排号是一个完整的标识。等 A38 的人听到 B38、A380 或「38 号窗口」时，应该能安心留在座位。听界在手机本地读取广播内容，把自动提醒、需要核对、保持安静分开处理。拍照识票、添加任务和查看近期排号都由使用者发起。排号可能漏识别或听错，重要叫号请同时看现场显示屏或询问工作人员。

## 当前 Android 演示版

安装「听界·国赛」可与原包共存。调试构建使用独立应用 ID `com.echoguard.app.national`。模型在手机本地运行，不需要识别服务的账号。联网权限用于可选的跨设备功能。

1. 打开「设置」里的「音频实验室」。选「相邻号」并点击「识别并对照」。同一段合成广播只解码一次，改选 D27、D29 和 D290 可直接重新匹配。没有现场收音，也不会发送实验提醒。
2. 回到首页，选择「安静等候」。输入 D27，选择排号或车次。只有排号走严格排号核对。输入框的「+」、键盘完成及「保存并核对下一项」只保存，主动点击「开启」或「保存并开始监听」才会申请收音。
3. 安静等候只显示命中内容，不自动播放任务声音。环境警报另按设置运行。暂停、删除或结束最后一项有效任务会停止麦克风并清空回放。其他模式下清空任务仍可能继续监听环境声。
4. 没把握时点首页的「看刚才的排号」。程序读取近 5 秒的缓存，检测到明显停顿时最多读 7 秒，可能包含前一位顾客的号码。默认只显示两路读法相同的部分，可以展开未确认的读法。没有完整字母就不推测，不能将「38」理解成「A38」。不另开麦克风、不生成提醒、不把这次核对写入历史。结果在切到后台、清空缓存或点击后最多 15 秒时消失。

用 JDK 17 与 Android SDK 35，在项目根目录执行以下命令。首次构建可能联网获取构建依赖。手机和手表程序分别构建。完整源码包已备齐 Android 运行模型和 AAR。此包包含构建所需的 Android 模型、AAR、Gradle Wrapper 与验算所需的对照源码。

~~~powershell
.\gradlew.bat -PnationalInstall=true :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :wear:assembleDebug
python -X utf8 scripts/queue_eval/verify_all.py --kotlin
~~~

手机安装文件位于 `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`。国赛包保留 15 段应用内示范样音，排除 debug 下的测试入口、索引和额外方言录音。构建仍为调试签名，仅用于演示。不要给演示包附加 `-PexperimentAssets=true`。该参数用于本地准备好评测素材后的独立实验包。

## 证据和限制

| 问题 | 已有记录 | 能够说明什么 |
|---|---|---|
| 严格核对是否有用 | [手机同一批 324 个输入](docs/experiments/android-pairs/README.md) | 在 9d5f64d 的单机流式测试中，108 条叫号的提示从 68 增至 82，216 条干扰的误提示从 42 降至 0。82 条中只有 19 条是自动提醒。 |
| 收益受个别号码影响吗 | [逐号剔除与分层重抽](docs/experiments/paired-robustness/README.md) | 去掉任一号码，提示变化仍为正，自动提醒变化仍为负。分层重抽仅描述这批号码的权重变化。 |
| 外放后是否还能听见 | [20 个收音窗口](docs/experiments/android-pairs/AIR.md)和[电平对照](docs/experiments/digital/README.md) | 只有 5 种声音。两种设置各 4 次真叫号都只提示了 1 次，带噪 A38 全漏。未保留环境录音或现场转写。 |
| 换一批声音会怎样 | [餐厅 672 条](docs/experiments/restaurant/README.md)和[第二个合成器 576 条](docs/experiments/roles/README.md) | 严格核对在两组里都少报了干扰，也漏掉更多真叫号。不能把合成语音结果外推成现场可靠率。 |
| 旁人说话会不会误报 | [480 段普通话朗读](docs/experiments/ordinary-speech/README.md) | 六个目标分别测试。任一目标误提示的文件从 50 减到 0。未测真实连续场景。 |
| 迟按核对有何影响 | [按键时机与读号](docs/experiments/recall/README.md) | 分开报告能看到完整号码、字母未读清、错读和没有线索。主动查看与自动提醒分开计。 |
| 软件能否按预期停止 | [虚拟 Android 验收](docs/experiments/emulator/README.md) | 停麦清理、过期通知、票据候选、主动核对和流量记录，不能代替实体设备测量。 |

[复核说明](scripts/queue_eval/README.md)区分现有记录校验、重新执行 Kotlin 判定、从声音重跑、重新连接手机四个步骤。[真人对照工具](scripts/field/README.md)用于下一轮知情自愿试验，当前没有受试者结果。
[现场试用表](scripts/usability/现场试用.html)及[主持手册](scripts/usability/README.md)可在浏览器中独立打开。它记录知情同意、真实经历、四项任务、反馈与同人复测。公开汇总仅统计另行获得允许的轮次，不在网页自动存档。请勿提交内部备份和个人票据。

## 这个源码包包含什么

- 当前改动基于项目原有实现。工程快照 5cdc697。这是匿名 Android 构建包，不是完整 Git 历史。项目自有部分沿用 [LICENSE](LICENSE)，外部预训练模型和依赖见 [THIRD_PARTY.md](THIRD_PARTY.md)。本次没有训练语音基础模型，也不能将外部库视为团队编写。
- app 为 Android 手机端，wear 为手表与伴侣屏，shared 为跨端共用代码。app/src/national 只用于演示资源，实验包使用 app/src/experiment 和 debug 探针。国赛调试包与系统正式发布签名分开。未打包私钥、设备日志、签名配置或本机 local.properties。
- 从解压后的 EchoGuard 目录启动。Windows 建议路径尽量短，例如 D 盘根目录下的 EchoGuard。用 Android Studio 导入并设置 Android SDK 或配置 ANDROID_HOME 与 JAVA_HOME。先执行上方构建命令，确保依赖就绪。使用系统默认调试密钥签名。不同电脑签名通常不同，重新编译的 APK 不应覆盖存有数据的同名应用。
- docs/experiments 保存各组复算记录。comparison 保存 6254cf4 的 9 个判定文件，只用于验证 493 条历史决定。benchmark-audio 保存 169 段开发样音与 clean 下的 108 段未混音合成原句。另有 15 段产品内置演示文件，切勿累计为独立样本。
- 桌面端只保留复算需要的 C# 接口源码，不含 Windows 客户端或原生运行库。未分发公开朗读、DEMAND 录音和派生混音、额外方言样例。历史方言探针依赖未附的音频，国赛构建和正文验算不调用它。现场采集只保留匿名判定和统计，不附麦克风录音及现场文字。
- 快速检查只需 Python 3.10 或以上版本。运行 `python -B -X utf8 scripts/queue_eval/verify_all.py`。增加 --kotlin 需先完成 Android 单测编译。重跑声学解码及实体手机试验另需按[实验说明](scripts/queue_eval/README.md)准备对应环境和素材，不在验算时自行触发。
