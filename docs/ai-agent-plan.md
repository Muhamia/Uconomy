# Uconomy AI Agent 扩展 · 实现计划

## 实施进度

- [x] **切片 1（已完成）**：依赖与权限 / 数据库 v4 / AiSettings / SecretStore / ChatClient(SSE) /
      ToolRegistry / ToolExecutor / ContextBuilder / ChatEngine / AiRepository / ui/chat /
      设置页 AI 分组 / 导航与启动页 / 迁移测试
- [x] **切片 2（已完成）**：补齐 9 个工具（统计 / 搜索 / 习惯 / 修改 / 删除 / 记忆）、HabitAnalyzer、MemoryStore、工具调用链展示
- [x] **切片 3（已完成）**：AI 记忆页（查看/编辑/清空/撤销）、手动压缩（摘要气泡 + archived）、压缩边界保护
- [x] **切片 4（已完成）**：WorkManager 漏记提醒（本地判定 + 模型措辞 + 模板兜底）、独立通知渠道、点击直达 AI 会话并预填提问

实测：切片 1 275 / 切片 2 312 / 切片 3 322 / 切片 4 329 / 卡片编辑 **331** 个单测全部通过，`:app:assembleDebug` 打包成功。

已知偏差（相对初版计划）：

1. 卡片编辑已补齐（金额 / 分类 / 时间 / 备注，BottomSheet）；收支方向与删除目标仍不可改。
2. WorkManager 只用于漏记提醒；它必须与精确闹钟配合，不能单独承担 20:00 触发。
3. 路由 `chat` 暂不带 `sessionId`，会话由 `ChatViewModel` 自行选择最近一个。
4. 四个切片与卡片编辑全部完成；剩余可选项：离线演示模式、后悔度（已搁置）。

---

> 依据 16 项访谈共识。目标：在不破坏现有纯本地记账链路的前提下，加一个可整体关闭的 AI 层。

## 0. 硬约束

1. AI 只调 `LedgerRepository` 公开函数，**不碰 DAO / Room**。
2. 写账目一律走「待确认卡片」，工具本身不落库。
3. `DailyReminderRunner` 的确定性提醒链不能被 AI 拖慢或拖崩：AI 部分异步 enqueue，失败静默。
4. 关闭 AI 开关 = 零网络、零后台、抽屉无入口；已存数据全部保留。
5. 新增内容优先纯函数，全部可在 JVM 单测，不依赖模拟器。

---

## 1. 依赖与工程配置

### `gradle/libs.versions.toml`

```toml
okhttp = "4.12.0"
serialization = "1.7.3"
work = "2.9.1"

okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
kotlinx-serialization-json = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-json", version.ref = "serialization" }
androidx-work-runtime-ktx = { group = "androidx.work", name = "work-runtime-ktx", version.ref = "work" }

kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
```

### `app/build.gradle.kts`

- `plugins { alias(libs.plugins.kotlin.serialization) }`
- `implementation(libs.okhttp)` / `implementation(libs.kotlinx.serialization.json)` / `implementation(libs.androidx.work.runtime.ktx)`

### `AndroidManifest.xml`

- 新增 `android.permission.INTERNET`。
- `allowBackup` 改为引用备份规则：新增 `res/xml/backup_rules.xml` 与 `res/xml/data_extraction_rules.xml`，排除 `ai_settings.xml`（Key 密文不随备份迁移）。
- 不新增 Worker 的 `<provider>`：WorkManager 走 `androidx.startup` 默认初始化。

---

## 2. 数据库 v4

### `ai_sessions`

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | INTEGER PK 自增 | |
| `title` | TEXT NOT NULL | 默认取首条用户消息前 20 字 |
| `summary` | TEXT NOT NULL DEFAULT '' | 压缩摘要；空串表示未压缩 |
| `summaryUpToMessageId` | INTEGER NOT NULL DEFAULT 0 | 摘要覆盖到的消息 id |
| `createdAt` | INTEGER NOT NULL | |
| `lastMessageAt` | INTEGER NOT NULL | 右侧会话列表排序依据 |

索引：`(lastMessageAt)`

### `ai_messages`

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | INTEGER PK 自增 | |
| `sessionId` | INTEGER NOT NULL | 逻辑外键，不建 FK（删会话手写事务） |
| `role` | TEXT NOT NULL | `user` / `assistant` / `tool` / `system` |
| `content` | TEXT NOT NULL DEFAULT '' | 文本正文 |
| `toolCallsJson` | TEXT NULL | assistant 的 `tool_calls` 数组 |
| `toolCallId` | TEXT NULL | tool 消息对应的 `tool_call_id` |
| `actionsJson` | TEXT NULL | 待确认卡片数组（含 status） |
| `archived` | INTEGER NOT NULL DEFAULT 0 | 1 = 已压缩，不进上下文 |
| `createdAt` | INTEGER NOT NULL | |

索引：`(sessionId, createdAt)`

### 迁移

- `MIGRATION_3_4`：两条 `CREATE TABLE IF NOT EXISTS` + 两个索引；纯新增表，旧数据零影响。
- `UconomyDatabase`：`version = 4`，`entities` 增加两实体，`.addMigrations(..., MIGRATION_3_4)`。
- 提交新导出的 `app/schemas/…/4.json`，**不动 1/2/3.json**。
- `MigrationTest` 增加 v3→v4，并在 v1→v4 / v2→v4 用例里串上。

### 新增文件

```
data/local/entity/AiSessionEntity.kt
data/local/entity/AiMessageEntity.kt
data/local/dao/AiChatDao.kt          // 会话 CRUD、按 sessionId 分页、updateActions、archiveBefore
data/local/Mappers.kt                // 追加两组映射
data/model/AiChat.kt                 // AiSession / AiMessage / PendingAction / ActionStatus
```

> 所有消息查询必须带 `sessionId`，不提供全表「最近 N 条」。

---

## 3. `data/ai/` 模块

| 文件 | 职责 | 关键约束 |
|---|---|---|
| `AiSettings.kt` | 仿 `AutoRecordSettings`：prefs `ai_settings` + `StateFlow` + `current` | `enabled`、`missedReminderEnabled`、`startPage`、`baseUrl`、`model`、`privacyAccepted`、`totalPromptTokens`、`totalCompletionTokens`、`lastMissedRemindDate` |
| `SecretStore.kt` | Keystore 生成不可导出 AES-256，AES-GCM 加密 apiKey 后 Base64 存 prefs | 不打印；`clear()`；`masked()` 只返回 `sk-****abcd` |
| `ChatClient.kt` | OkHttp POST `{baseUrl}/chat/completions`，`stream=true`，解析 SSE | `Flow<ChatStreamEvent>`：`TextDelta` / `ToolCallDelta(index,id,name,argsFragment)` / `Usage` / `Completed` / `Failed`；**按 index 合并** |
| `ToolRegistry.kt` | 11 个 `ToolSpec(name, description, parameters)` | 日期 `YYYY-MM-DD`，金额单位元；分类名用枚举（启动时从 `categories()` 取） |
| `ToolExecutor.kt` | 读工具调 Repository；写工具返回 `PendingAction` | 异常转 `{"error":"中文说明"}`，不抛给 UI |
| `HabitAnalyzer.kt` | 纯函数：`List<Bill>` + `today` + `days=14` → `HabitProfile` | 有记录天数 ≥7；某分类出现天数 ≥70%；平均每日 ≥1 条；按强度排序 |
| `MissedRecordPlanner.kt` | 纯函数：`HabitProfile` + 今日账单 → `MissedCandidate?` | 今日该分类 0 条；最多 1 个；当日去重 key |
| `MemoryStore.kt` | `filesDir/ai_memory/profile.md` | 4KB 上限，超限返回错误；`AtomicFile` 写入 |
| `ContextBuilder.kt` | 拼请求 | 纯函数：system（人格/规则/记忆/消费画像/日期）+ 摘要 + 最近 10 条未归档 + 工具结果 |
| `ChatEngine.kt` | 一轮对话状态机，**最多 5 轮工具循环** | 注入 `ChatClient` 接口，测试用假实现 |
| `Compressor.kt` | 手动压缩 | 取最近 10 条以外的未归档消息 → 摘要 → 写 `session.summary` + `archived=1`；失败不动数据 |
| `AiRepository.kt` | 对话域唯一入口 | 会话 CRUD、发消息、确认卡片、压缩、token 累计 |

### 11 个工具

- 读：`list_bills`、`summarize`、`category_breakdown`、`trend`、`search_bills`、`list_categories`、`spending_habits`
- 写（出卡片）：`propose_add_bill`、`propose_update_bill`、`propose_delete_bill`
- 记忆：`write_memory`

### 消费画像 `WalletSnapshot`

每次请求注入：今天日期/星期、本月收入/支出/结余、本周支出、近 7 天支出 Top5 分类、待归类条数。约 300 token。

---

## 4. `ui/chat/`

| 文件 | 内容 |
|---|---|
| `ChatRoute.kt` | ViewModel 注入 + 状态收集 + 一次性 Effect |
| `ChatViewModel.kt` | `ChatUiState(sessions, currentSessionId, messages, streamingText, toolTrace, pendingActions, isSending, error, tokenUsage)`；事件：Send / Stop / Compress / NewSession / SwitchSession / RenameSession / DeleteSession / ConfirmAction / DismissAction / SuggestionClicked |
| `ChatScreen.kt` | 顶栏（返回/标题/压缩/新会话/记忆）+ 消息列表 + 输入区；空态 4 个快捷提问（含「给我一点省钱建议」） |
| `SessionDrawer.kt` | 右侧抽屉：会话列表、重命名、删除 |
| `PendingActionCard.kt` | 三种卡片；可编辑字段；删除卡标红 + 二次确认；确认后「已记账」 |
| `ToolCallChip.kt` | 回答下方可展开的工具调用链 |
| `StreamingText.kt` | 50ms 批量 flush |

**右侧抽屉**：`ModalNavigationDrawer` 只按 `LocalLayoutDirection` 决定方向。用 `CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl)` 包住 drawer 与内容，再在内容根部恢复 `Ltr`。两端都要恢复，否则文本/图标镜像。

---

## 5. 设置页

`ui/settings/SettingsScreen.kt` 新增「AI」分组（插在「通用」之前）：

| 项 | 行为 |
|---|---|
| AI 功能开关 | 关闭时置灰下方各项；刷新抽屉与启动页回退 |
| 启动时打开 | 选择「首页 / AI 对话」 |
| 漏记提醒 | 开关 + 说明「每天最多 1 次模型调用，跟随归类提醒时间」 |
| API 配置 | 二级页 `AiConfigScreen.kt`：baseUrl / model / apiKey（掩码）+ 四个预设 + 测试连接 + 清除 |
| AI 记忆 | `AiMemoryScreen.kt`：查看/编辑/清空 `profile.md` |
| 累计用量 | 只读 token 统计 |
| 隐私同意 | 首次开启时弹一次；未同意不联网 |

`SettingsViewModel` 增加事件，不改现有自动记账分支。

---

## 6. 导航与启动页

```kotlin
val startDestination = when {
    startRoute != null -> Routes.HOME                      // 通知点击：栈底仍是首页
    aiConfig.enabled && aiConfig.startPage == CHAT -> Routes.CHAT
    else -> Routes.HOME
}
```

- `Routes.CHAT = "chat?sessionId={sessionId}"`。
- `drawerDestinations` 改为函数：`aiConfig.enabled` 才追加「AI 对话」。
- CHAT 为栈底时，`ChatRoute` 内 `BackHandler` → `navigate(HOME) { popUpTo(CHAT) { inclusive = true }; launchSingleTop = true }`。
- **抽屉切换的 `popUpTo` 不能再用 `findStartDestination()`**（栈底会变）。显式 `popUpTo(Routes.HOME) { saveState = true }`，并处理 HOME 不在栈中的兜底分支，否则切换后白屏。
- 漏记通知点击：`EXTRA_START_ROUTE = chat(autoPrompt = "今天有没有漏记的？")`，进入后自动发送该条用户消息。

---

## 7. 漏记提醒链路

```
DailyReminderRunner.run()
  ├─ 原有：排下一次 → 查待归类 → 发通知（不变）
  └─ 末尾：ai.enabled && ai.missedReminderEnabled && 今日未提醒
             → enqueueUniqueWork("ai_missed_record", KEEP, OneTimeWork)
```

`notification/AiMissedRecordWorker.kt`：

1. 从 `(applicationContext as UconomyApplication).container` 取依赖。
2. `HabitAnalyzer` → `MissedRecordPlanner`；无候选 `Result.success()`。
3. 有候选 → `withTimeout(20_000)` 调模型生成一句文案（输入只含候选分类、今日条数、习惯数字、偏好片段）。
4. 成功发通知；超时/异常/无网 → 模板文案（本地拼，0 调用）。
5. 只有真正发出去才写 `lastMissedRemindDate`。

`ReminderNotifier.notifyMissedRecord(category, text)`：独立渠道 `missed_record`，点击进 AI 会话。

---

## 8. 测试计划（全部 JVM）

| 测试文件 | 覆盖 |
|---|---|
| `data/ai/HabitAnalyzerTest.kt` | 7 天门槛、70% 阈值、平均条数、跨月、空数据、排序 |
| `data/ai/MissedRecordPlannerTest.kt` | 今日已有不提醒、多候选取最强、当日去重 |
| `data/ai/ContextBuilderTest.kt` | 记忆注入、摘要 + 最近 10 条、archived 不出现、超长裁剪、日期格式 |
| `data/ai/SseParserTest.kt` | 半包/多包、多行 `data:`、`[DONE]`、tool_calls 按 index 合并、usage、错误帧 |
| `data/ai/ToolRegistryTest.kt` | 11 个 schema 名称唯一、必填字段、日期/金额格式 |
| `data/ai/ToolExecutorTest.kt` | Robolectric + 内存 Room：读工具真实数据、写工具不落库、异常转 error JSON |
| `data/ai/CompressorTest.kt` | 摘要写入、archived 标记、失败不改数据、二次压缩边界 |
| `data/ai/ChatEngineTest.kt` | 5 轮上限、多工具结果回填、卡片聚合 |
| `data/ai/AiSettingsTest.kt` | 默认值（AI 关、漏记开）、持久化、startPage 回退 |
| `data/ai/SecretStoreTest.kt` | 加解密往返、掩码、清除、密文不含明文 |
| `ui/chat/ChatViewModelTest.kt` | 发送→卡片→确认落库→卡片状态、停止生成、压缩触发 |
| `data/local/MigrationTest.kt` | 追加 v3→v4 |

验收：`.\gradlew.bat :app:testDebugUnitTest` + `:app:assembleDebug`。

---

## 9. 四个垂直切片

### 切片 1 · 端到端最小闭环

依赖 → `AiSettings` + `SecretStore` → DB v4 → `ChatClient`(SSE) → `ToolRegistry`（仅 `list_bills` + `propose_add_bill`）→ `ToolExecutor` → `ContextBuilder`（无记忆）→ `ChatEngine` → `ui/chat` 基础界面 + 新增卡片 → 设置页 AI 开关 + API 配置页 → 抽屉入口。

完成标志：填 Key → 说「昨天吃饭 50」→ AI 调 `propose_add_bill` → 卡片 → 确认后首页出现该账单（`source = ai`）。

### 切片 2 · 全部工具与归因

补齐其余 9 个工具、`WalletSnapshot` 注入、工具调用链展示、`spending_habits`。

完成标志：「这个月为什么超支」得到带数字的归因回答。

### 切片 3 · 记忆、压缩、多会话

`MemoryStore` + `write_memory` + 记忆页 → `Compressor` → 右侧会话抽屉 → 隐私同意 + token 统计。

完成标志：说「我房租每月 1 号 3000」→ 写入记忆 → 杀进程重进仍知道；压缩后上下文只剩摘要 + 10 条。

### 切片 4 · 漏记提醒与启动页

`HabitAnalyzer` + `MissedRecordPlanner` → Worker → 新通知渠道 → `DailyReminderRunner` 挂钩 → 启动页设置与返回逻辑 → 通知点击进 AI 会话。

完成标志：造 7 天数据 → 20:00 收到「疑似漏记」通知 → 点击进入 AI 并自动提问。

每个切片结束：全量单测 + 编译 + 更新 `README.md`（新增第 14 章，目录加锚点）。

---

## 10. 交付前自查

1. **tool_calls 增量合并**：不同厂商格式不同，首个非空 id 兜底。
2. **流式渲染卡顿**：50ms 批量 flush。
3. **抽屉 popUpTo 白屏**：栈底可变后必须显式指向 HOME 并有兜底。
4. **RTL 包装泄漏**：内容根部与可交互组件都要恢复 LTR。
5. **后台花费无感知**：每天最多 1 次调用，UI 明示。
6. **allowBackup**：不排除就会把 Key 密文随备份带走。

---

## 11. 明确不做

- 后悔度调查（已搁置）。
- 语音输入、图片识别、多模态。
- 离线演示/假模型兜底（已确认不做）。
- 多协议适配器（只做 OpenAI 兼容）。
- 云同步、账号体系。
- AI 直接执行删除：永远走卡片 + 二次确认。
