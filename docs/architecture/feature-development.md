# 功能扩展与回归导航

Life Archive 是单 APK 的模块化 Android 工程。先按需求定位改动点，再查对应的领域契约、实现和测试。[ADR-001](adr-001-android-architecture.md)记录架构决策，[根构建脚本](../../build.gradle.kts)的 `checkArchitecture` 检查实际依赖。以下按当前源码组织，计划中的功能另见[功能版图](../plans/overall-feature-roadmap.md)。

## 从需求找代码

| 改动方向 | 首先查看 | 需要保持的行为 | 相关测试 |
| --- | --- | --- | --- |
| 增加业务入口或跨域跳转 | [BusinessHostViewModel](../../app/src/main/kotlin/com/elio/lifearchive/BusinessHostViewModel.kt)、[DualBusinessHost](../../app/src/main/kotlin/com/elio/lifearchive/DualBusinessHost.kt) | 宿主协调导航，各 feature 通过回调或领域契约协作。默认进入 Life，切换业务保留各自状态 | BusinessHostViewModelTest、BusinessHostUiTest |
| 见域初始化、重试、维护换代 | [JianyuSessionController](../../app/src/main/kotlin/com/elio/lifearchive/JianyuSessionController.kt) | 首次进入才获取运行时，同代复用会话。打开期间若发生换代，释放过期会话。宿主销毁由原 ViewModel 结束作用域 | BusinessHostViewModelTest |
| 修改笔记列表过滤、排序或索引投影 | [IndexedLibraryNote](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/IndexedLibraryNote.kt)、[StoredLibraryRepository](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/StoredLibraryRepository.kt) | 每库独立缓存，按笔记 ID 和版本失效。旧投影不能提供正文。文件、数据库、恢复与门锁由存储层统一协调 | IndexedLibraryNoteTest、LibraryStorageTest |
| 修改检索排序、摘要或链接 | [KnowledgeMatching](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/KnowledgeMatching.kt)、[NoteExcerpt](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/NoteExcerpt.kt)、[LibraryLinks](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/LibraryLinks.kt) | 关键词搜索和自动推荐使用不同规则。原文偏移的 BOM 校正保留在存储层。链接歧义和相对路径由原有移动、恢复测试覆盖 | NotesStorageTest、LibraryStorageTest |
| 调整 Life 引用、预览或回到原文 | [LifeKnowledge](../../domain/jianyu/src/main/kotlin/com/elio/jianyu/domain/LifeKnowledge.kt)、[LifeKnowledgeAdapter](../../app/src/main/kotlin/com/elio/lifearchive/LifeKnowledgeAdapter.kt)、[LifeCitations](../../app/src/main/kotlin/com/elio/lifearchive/LifeCitations.kt) | 适配器负责读取和库代次检查。引用处理只接收快照。发送前校验来源版本、哈希和展示文本，只有阅读跳转允许重新定位 | LifeCitationsTest、BusinessHostUiTest、LifeKnowledgeTurnTest |
| 改对话界面、资料选择、输入状态 | [DialogRoute](../../feature/jianyu/src/main/kotlin/com/elio/jianyu/ui/screens/dialog/DialogRoute.kt)、[DialogContextState](../../feature/jianyu/src/main/kotlin/com/elio/jianyu/ui/screens/dialog/DialogContextState.kt)、[DialogContextSelectionDialog](../../feature/jianyu/src/main/kotlin/com/elio/jianyu/ui/screens/dialog/DialogContextSelectionDialog.kt)、[DialogLocalState](../../feature/jianyu/src/main/kotlin/com/elio/jianyu/ui/screens/dialog/DialogLocalState.kt) | Route 持有页面生命周期和副作用。候选按来源类型和 ID 区分，来源换版后旧摘录与敏感确认失效 | DialogSelectionTest、DialogDraftMemoryTest、DialogLifeSelectionTest |
| 调整圆桌参考资料、重试、联网检索 | [ConversationContexts](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/ConversationContexts.kt)、[RoundtablePolicy](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtablePolicy.kt)、[RoundtableWebRetrieval](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableWebRetrieval.kt) | [RoundtableViewModel](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableViewModel.kt)拥有会话和任务。资料使用记录写入成功后才消费对应草稿。重试按原消息快照分组，联网决策与查询共享本轮预算和超时 | ConversationRecordsTest、ConversationContextsTest、RoundtablePolicyTest、RoleConversationHistoryTest |
| 变更公共 AI 文本协议或接入模型 | [AiModels](../../domain/ai/src/main/kotlin/com/elio/jianyu/network/AiModels.kt)、[ProviderRequests](../../data/ai/src/main/kotlin/com/elio/lifearchive/data/ai/ProviderRequests.kt)、[ProviderTextStream](../../data/ai/src/main/kotlin/com/elio/lifearchive/data/ai/ProviderTextStream.kt) | [SharedAiRuntime](../../data/ai/src/main/kotlin/com/elio/lifearchive/data/ai/SharedAiRuntime.kt)统一配置、凭据池、会话绑定、取消和重试。首次输出后禁止自动重发，截断不能报告完成 | ProviderProtocolTest、SharedGatewayTest、ProviderRequestExecutorTest |

## 选择扩展位置

复杂业务文件尽量控制在 300～500 行。超过 600 行时，先列出独立变化的职责和各自依赖，再决定拆分位置。单一职责的小文件可以保持简短。不要为了行数压缩代码、重复持有状态或把同一事务拆成多次提交。

| 入口 | 具体改动位置 | 回归重点 |
| --- | --- | --- |
| [NotesStorage](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/NotesStorage.kt) | [NoteStorageSession](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/NoteStorageSession.kt) 管理同一库的门锁、日志、批处理和索引。[StoredNotesRepository](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/StoredNotesRepository.kt) 负责单篇读写。[LibraryOrganization](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/LibraryOrganization.kt)、[LibraryRelocation](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/LibraryRelocation.kt) 和 [LibraryTransfer](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/LibraryTransfer.kt) 分别处理整理、路径与链接、导入导出 | 改名保留 ID，草稿按版本确认。中断后检查重开和回滚 |
| [StoredNotesSync](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/StoredNotesSync.kt) | 同步清单与文件变更留在同步实现。[NotesBackupParticipants](../../data/notes/src/main/kotlin/com/elio/lifearchive/data/notes/NotesBackupParticipants.kt) 处理笔记与同步回收站的快照 | 备份由外层协调器持锁。同步和回收站校验共用当前库的文件哈希缓存 |
| [RoundtableViewModel](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableViewModel.kt) | [RoundtableSessions](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableSessions.kt) 负责切换会话和参与者。[ConversationRecords](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/ConversationRecords.kt) 关联正式议题及消息。[ConversationMaterials](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/ConversationMaterials.kt) 处理确认资料、附件和成果 | 切换后旧加载结果不能覆盖新会话。普通用户消息不携带角色重试快照 |
| [RoundtableFollowUps](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableFollowUps.kt) | 手动续答、交叉讨论与重试共用 ViewModel 的任务入口。[RoundtableSequences](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableSequences.kt) 管理一轮执行和重试分组。[RoundtableAnswers](../../data/jianyu/src/main/kotlin/com/elio/jianyu/viewmodel/RoundtableAnswers.kt) 执行单角色请求 | 保留取消、预算、原问题快照与待处理消息清理顺序 |
| [DialogLifeSelection](../../feature/jianyu/src/main/kotlin/com/elio/jianyu/ui/screens/dialog/DialogLifeSelection.kt) | Life 片段和预览随会话 ID、内容代次重建。[DialogOverlays](../../feature/jianyu/src/main/kotlin/com/elio/jianyu/ui/screens/dialog/DialogOverlays.kt) 管理消息操作和保存弹窗 | 自动推荐不写入手选列表。重复或超过预算的片段不改变原选择 |
| [JianyuAppRuntime](../../data/jianyu/src/main/kotlin/com/elio/jianyu/JianyuAppRuntime.kt) | [JianyuRuntimeFactory](../../data/jianyu/src/main/kotlin/com/elio/jianyu/JianyuRuntimeFactory.kt) 装配候选运行时。Provider 持有代次、租约和恢复任务 | 显式重试需检查候选数据库，维护期间重开仍由原有流程核对 |
| [ExecutionRunCoordinator](../../domain/jianyu/src/main/kotlin/com/elio/jianyu/execution/ExecutionRunCoordinator.kt) | [ExecutionParticipantRunner](../../domain/jianyu/src/main/kotlin/com/elio/jianyu/execution/ExecutionParticipantRunner.kt) 负责单个参与者的执行与写入检查。[CollaborationFollowUps](../../domain/jianyu/src/main/kotlin/com/elio/jianyu/collaboration/CollaborationFollowUps.kt) 处理自由追问与定向回复 | 停止后不再写入，重试沿用原预算。旧轮次与当前轮次的参与者分开处理 |
| [CompanionOverlayService](../../app/src/main/kotlin/com/elio/lifearchive/CompanionOverlayService.kt) | [CompanionWindowLayout](../../app/src/main/kotlin/com/elio/lifearchive/CompanionWindowLayout.kt) 负责窗口位置与触摸参数。[CompanionOverlayMenus](../../app/src/main/kotlin/com/elio/lifearchive/CompanionOverlayMenus.kt) 构建菜单。[CompanionChatActions](../../app/src/main/kotlin/com/elio/lifearchive/CompanionChatActions.kt) 串行保存草稿并发送 | 窗口重开保留草稿，初始化滑块不移动角色 |

## 两条常用改动路径

**增加一种笔记筛选条件**。从 [LibraryRepository](../../domain/notes/src/main/kotlin/com/elio/lifearchive/domain/notes/LibraryRepository.kt) 的 `NotesQuery` 开始，给现有调用方保留默认行为。在 `IndexedLibraryNote.matches` 验证条件组合，再接入页面状态。若自动推荐也需要该条件，单独核对 `KnowledgeQuery` 和 `searchKnowledge`。列表摘要与对话可发送片段的来源校验不同，不能直接把摘要送给模型。

**给已有业务增加 AI 用途**。先检查 [AiGateway](../../domain/ai/src/main/kotlin/com/elio/lifearchive/domain/ai/AiGateway.kt) 和已有 `AiUseCase`。业务层决定上下文、用户确认和会话标识，公共层负责传输。以假网关验证发送内容、取消和失败回执。需要改模型协议时，再用合成响应检查请求体、增量和完成条件。见域圆桌另有专用传输与请求预算，修改公共网关时需区分这两条调用路径。

## 验证

云端日常运行 `cloud/check`。只改生产源码时它通常只编译，按上表补跑相关模块单测。以下命令覆盖六个模块及依赖检查。查看 501～600 行的文件路径可运行 `cloud/gradlew checkArchitecture --info`。

```bash
cloud/gradlew checkArchitecture :app:testDebugUnitTest :domain:jianyu:test \
  :data:notes:testDebugUnitTest :data:ai:testDebugUnitTest \
  :data:jianyu:testDebugUnitTest :feature:jianyu:testDebugUnitTest
```

同步集成测试用 `testImplementation` 引入真实笔记库，生产代码通过领域接口访问。新增模块或依赖时核对允许的模块及配置范围。涉及同步往返、真机交互或真实模型服务时，单独记录对应验证范围，参见[验证说明](../testing/README.md)。
