# 见域本地 Skill 检索

见域普通文字对话可以在「我的 → 设置 → Skill 资料检索」选择本地模型或云端 Gemini。旧安装与旧备份默认使用本地模型。设置随见域完整备份保存。每轮确认的检索方式、角色回答模型和思考档位在发送后固定。

## 资料索引

本地模式使用随 APK 打包的 BGE Small 中文 INT8 模型和 ONNX Runtime 1.27.0。模型版本为 [Xenova 转换版 75c43b0](https://huggingface.co/Xenova/bge-small-zh-v1.5/tree/75c43b069aac4d136ba6bc1122f995fedcfd2781)，原模型授权及校验值随包保存。电脑索引和安卓问题向量使用同一 tokenizer 与权重。云端模式使用原有 Gemini 向量索引，并由 Gemini 计算新问题的向量。

索引记录原文文件和小节位置。本地向量与关键词按文件合并排名。资料组包优先使用预算内的整篇原文，其余按命中小节与可容纳的相邻小节选取。回复卡片在当前运行中显示全文、小节和预算略过项。本地模型、推理和索引不可用时仍生成角色回答，并提示本轮没有附带自动 Skill 资料。

Windows 10 x64 使用 PowerShell 7。Python 环境提供 numpy、onnxruntime 1.27.0 和 tokenizers 0.22.2。重建脚本读取本仓库的模型和资料资产。

~~~powershell
pwsh.exe -NoProfile -File .\tools\skill-knowledge\Build-LocalSkillIndex.ps1 -Help
pwsh.exe -NoProfile -File .\tools\skill-knowledge\Build-LocalSkillIndex.ps1
pwsh.exe -NoProfile -File .\tools\skill-knowledge\Build-LocalSkillIndex.ps1 -Verify
~~~

## 角色回答

2026-12-01：沿用输入区「极简／标准／深度」和既有设置键，旧配置默认标准。选择在发送时固定，同时用于普通角色回答与 Life 资料问答的回答深度说明及请求参数；标题、检索和内部固定策略仍各自独立。DeepSeek 三档分别发送原生 `low/high/max`；Gemini 分别为 `minimal/medium/high`，不接受 minimal 的模型降为 low。共享 GenerateContent 路径中 2.5 Flash Lite 改用正思考预算 `512/2048/4096`，其余使用对应模型支持的 level，二者不同时发送。未显式指定档位的其他业务保持原策略。

上述映射依据 [DeepSeek Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion/)与 [Google 思考模式说明](https://firebase.google.com/docs/ai-logic/thinking)。2.5 Flash 旧 ID 按官方迁移后的模型使用 level，但旧 ID 的实际服务兼容、真实回答质量和截断行为仍需配置 Key 后验收。电脑端以 `ThinkingRequestPayloadTest`、`ConversationThinkingSettingsTest`、`LifeKnowledgeTurnTest` 和 `ComposerThinkingIntensityTest` 检查真实请求序列化、旧配置、发送时快照与入口切档，不调用模型服务。

Gemini 和 DeepSeek 每个角色每次发送或显式重试各提交一次主回答。本地截取近期历史，复用通过校验的旧摘要。每份请求携带一份角色主文件正文。Gemini 流式连接断开且已取得原交互 ID 时，可查询一次原结果。达到输出上限时保留正文并标为「回答已截断」，用户可以在输入框继续追问。显式开启的联网检索、云端 Skill 向量查询和首轮成功后的标题单独记录。

小米 14 Ultra 真机验收使用 `LocalSkillRetrievalDeviceTest`。在飞行模式下验证随包模型及索引能找出并组包原文，记录冷检索和 20 次热检索的耗时。真实角色回答另使用已配置的 Key 验证阶段、请求次数和截断后的追问。
