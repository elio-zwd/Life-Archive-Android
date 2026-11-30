# Life、见域与伙伴的运行时边界

2026-11-30 确认。沿用 [ADR-001](adr-001-android-architecture.md) 的单 APK 和模块化单体。三个域平级的判据是每个域都能独立进入，其余依赖由当前操作决定。普通冷启动仍打开 Life，沿用已有交互。

## 启动和数据所有权

| 请求 | 需要的能力 | 失败范围 |
| --- | --- | --- |
| 打开 Life、保存草稿或同步 | Life 存储运行实例、恢复协调器及其公开接口 | Life 报告恢复或写入结果。单域失败后仍能进入见域和伙伴。 |
| 普通见域对话 | 见域会话，发送时使用公共 AI | Life 库未打开或不可用时仍能独立对话。 |
| 从桌面直达伙伴对话、设置，或启动桌面服务 | 伙伴仓库和目标入口需要的系统资源 | 首次进入伙伴无需构建 Life 存储。页面与桌面服务复用同一个伙伴仓库。 |
| 引用笔记、保存见域回复 | 见域提供本轮输入或输出，Life 提供查询、版本检查和条件写入 | 资料不可用只影响本次操作。再次保存沿用稳定身份，资料变更须重新确认。 |

宿主解析目标并装配公开能力。各域持有自己的就绪状态、任务和持久数据。创建宿主、解析系统 Intent 或准备跨域接口时，只持有取得目标能力的方式；执行操作时再获取实例。见域适配负责维护、会话租约、换代和释放，宿主消费可用状态。

Life 的现有设置随 Life 备份，读取和恢复仍经过同一个 StorageGate。同一活动库只有一个存储实例，先接好恢复协调器再公开仓库。伙伴直达时只需要显示配色。允许宿主保存一份可丢弃的启动提示，仅含昼夜模式和文档配色，由权威设置成功读取或写入后更新。缓存缺失或恢复未完成时使用默认配色。恢复完成后采用最终生效的值，缓存自身不进入备份。

## 调度

- 笔记域协调条件写入、草稿和同步，保留已有提交结果和冲突语义。
- 公共 AI 持有服务商配置、Key 和请求执行能力。见域和伙伴分别拥有自己的上下文、取消、重试与结果；某个域恢复时保留其他域的任务和全局凭据。
- 伙伴会话任务归伙伴域，主页面、App 内小窗、系统悬浮分别管理窗口资源。按具体资源协调并发；若今后出现模型额度争用，再据实确定排队和过期策略。
- 已有独立备份继续工作，联合备份按[既定阶段](../plans/phase-5-knowledge-base.md)推进。

## 首批实现和验收目标

1. 拆开 App 启动与 Life 就绪状态，覆盖默认 Life、恢复到见域、伙伴直达以及活动中再次收到系统入口请求。
2. 让跨域桥接延迟取得 Life 能力。Life 故障时能离开该域；普通见域、伙伴可用，涉及 Life 的操作返回明确结果。
3. 收拢见域会话适配，保留原有导航状态、维护换代和释放顺序。复用各域已有任务协调机制。
4. 电脑回归核验非 Life 入口的笔记运行实例构造与初始化次数、故障隔离、见域另存的恢复换代和幂等性，并运行架构检查和 Debug 构建。真实服务与目标手机的行为分别记录。

## 实施与验证（2026-12-01）

已由 App 按最终系统入口启用各域，伙伴直达优先于历史见域选择；Life 首次进入后保留页面，加载或失败时仍可用原切换入口。见域租约、换代和释放已收拢到专属适配，资料操作延迟获取 Life，显示偏好损坏不阻断有效笔记。实现入口为 [MainActivity](../../app/src/main/kotlin/com/elio/lifearchive/MainActivity.kt)、[LifeRuntimeAccess](../../app/src/main/kotlin/com/elio/lifearchive/LifeRuntimeAccess.kt) 和 [JianyuSessionAdapter](../../app/src/main/kotlin/com/elio/lifearchive/JianyuSessionAdapter.kt)。

跨域请求到达时，已有初始化、已受理恢复或已知待恢复日志会及时返回不可用，未完成恢复由 Life 主动重试。获准后才开始的恢复仍由原 StorageGate 和 epoch 校验处理，不宣称可用性检查与存储门锁原子化；恢复后重新确认，重复另存沿用稳定身份。[入口回归](../../app/src/test/kotlin/com/elio/lifearchive/ThreeDomainEntryTest.kt)、[跨域回归](../../app/src/test/kotlin/com/elio/lifearchive/LazyLifeKnowledgeTest.kt)和[显示提示回归](../../app/src/test/kotlin/com/elio/lifearchive/DisplayPreferencesHintTest.kt)覆盖这些边界。

最终电脑检查通过架构、Debug APK、设备测试 Kotlin 编译及 Lint。纯 JVM 备份测试 10 项；Robolectric 的 App／偏好／见域资料回合分别为 57／10／2 项，合计 79 项，均无失败、错误或跳过。App Lint 为 0 错误、58 警告，偏好模块为 0／0。测试 XML 位于对应模块 `build/test-results/`，Lint 位于 `build/reports/lint-results-debug.xml`；完整日志为本机 `D:/Temp/life-three-domain-verified-20261201.log`，APK 为 `app/build/outputs/apk/debug/app-debug.apk`。本轮未操作设备、使用真实模型服务或重验系统悬浮权限、输入法、触摸和真机视觉。

## 选型参考

- AppFlowy 由不同处理器承接文档和聊天，通过适配器提供文档查询。Thunderbird 将跨功能调用的稳定接口与内部实现分开，由应用装配实现。[AppFlowy 装配](https://github.com/AppFlowy-IO/AppFlowy/blob/8fcee27d9bd93aad4ee0191d5d8d915d6a9a4e93/frontend/rust-lib/flowy-core/src/deps_resolve/folder_deps/mod.rs#L58-L72) · [Thunderbird ADR-0009](https://github.com/thunderbird/thunderbird-android/blob/71efdf0f33dc579823386cae0cb991b8d9dca92b/docs/engineering/adr/0009-api-internal-split.md#L23-L47)
- Firefox Android 提前提供后台唤醒所需的依赖，在首屏完成后预热其他存储。Signal 为有顺序要求的任务单独设置队列，并在业务任务上指定过期条件。[Firefox Android 启动](https://github.com/mozilla-firefox/firefox/blob/d1313403a14814ffd4a0b1625b65ab6abd27d558/mobile/android/fenix/app/src/main/java/org/mozilla/fenix/FenixApplication.kt#L493-L532) · [Signal 任务队列](https://github.com/signalapp/Signal-Android/blob/2dd57038758b7630c028dcfd5eaf4e27acc0b11a/app/src/main/java/org/thoughtcrime/securesms/jobmanager/Job.java#L501-L508)
- NewPipe 在不同窗口间复用播放服务。这对应伙伴域已有的共享仓库与分别管理的窗口资源。[NewPipe 播放服务](https://github.com/TeamNewPipe/NewPipe/blob/437228f9c9710c73fba411c2c7e193a31e8bcaa3/app/src/main/java/org/schabi/newpipe/player/PlayerService.java#L133-L175)
