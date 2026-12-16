Copyright © 2026 Muhamia. All rights reserved.

# Uconomy · 记账 App（Compose 前端 + Room 后端）

> 本仓库是一个**本地优先**的记账 App（可选 AI 对话）：`data/` 是数据层（Room + Repository + Flow），`ui/` 是 Compose 前端。
> 严格遵循 Android 官方 [应用架构指南](https://developer.android.google.cn/topic/architecture?hl=zh-cn)：
> UI 只调用 Repository 的公开函数，不直接碰数据库。
>
> 当前进度：传统记账、通知自动记账、每日归类提醒均已完成；**AI 对话（Agent）全部落地**——抽屉「AI 对话」、多会话、流式回答、13 个工具、待确认卡片（金额/分类/时间/备注可编辑，可在卡片内新建分类）、**设置问答与设置代改（确认卡片）**、**截图识别记账（多模态）**、长期记忆与手动压缩、漏记提醒 Worker、API Key 加密配置；通知自动记账每生成一笔会发一条「已生成一笔自动记账」通知。
> 首页饼图与折线图支持点击放大查看（折线图可切换收入/支出、每个点显示金额）；AI 的细节与边界见 [第 14 章](#14-ai-对话agent)。
>
> **要改自动记账 / 提醒相关代码，直接看 [第 13 章](#13-自动记账通知录入--待归类--每日提醒)**: 那里按调用顺序列了每个函数的作用与它在工作流中的位置。
> **前台支付漏记已修复**（微信复用通知 id + 「已支」简写两个原因），修复过程与定位方法见 [13.9](#139-曾经漏记的原因已修复并实测通过)。

---

## 目录

- [1. 这个项目是什么](#1-这个项目是什么)
- [2. 快速开始](#2-快速开始)
- [3. 架构说明](#3-架构说明)
- [4. 目录结构](#4-目录结构)
- [5. API 契约总览](#5-api-契约总览)
- [6. 数据模型与数据库设计](#6-数据模型与数据库设计)
- [7. 校验规则与异常](#7-校验规则与异常)
- [8. 关键实现决策](#8-关键实现决策)
- [9. 测试](#9-测试)
- [10. 扩展指南](#10-扩展指南)
- [11. 常见问题](#11-常见问题)
- [12. 前端页面（Compose UI）](#12-前端页面compose-ui)
- [13. 自动记账（通知录入 → 待归类 → 每日提醒）](#13-自动记账通知录入--待归类--每日提醒)
- [14. AI 对话（Agent）](#14-ai-对话agent)
- [附：设计书契约对照](#附设计书契约对照)

---

## 1. 这个项目是什么

一个**本地优先**的记账 App：没有自建服务器，账目只存本机（Room + SQLite）。
除用户主动开启的 AI 对话外，应用不产生任何网络请求；开启 AI 后，对话内容、截图与账单摘要会发送给**用户自己配置**的模型服务商，费用由用户承担。

| 能力             | 说明                                                                                                                                                        |
| ---------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 账单增删改查     | 金额、分类、时间、收支方向、备注、来源、状态                                                                                                                |
| 通知自动录入去重 | `externalKey` 全局唯一，重复推送只保留一条                                                                                                                  |
| 待归类流程       | 通知录入 → `pending` → 用户归类 → `confirmed` → 参与统计；误读取的条目可整条删除                                                                            |
| 分类管理         | 预设与自定义分类一视同仁，均可改名/换图标/删除，变更自动同步账单；图标可输入任意合法 emoji（不限内置面板）                                                  |
| 区间查询         | 周 / 月 / 年 / 任意区间 / 某一天，全部 `Flow` 自动刷新                                                                                                      |
| 关键字搜索       | 金额 / 日期 / 备注 / 分类，范围可选本周 / 本月 / 本年（默认本月），结果随数据变化自动刷新                                                                   |
| 统计             | 首页展示收支合计与结余、饼图分类占比、折线图趋势（自动补齐空桶）；图表可点击放大，折线图每个点显示金额                                                      |
| 通知自动记账     | 读取微信/支付宝支付通知 → 生成「待归类」账单（含前台支付）；解析不出金额的落「无法识别」；每生成一笔延迟 1 秒发一条「已生成一笔自动记账」通知               |
| 每日归类提醒     | 到点若有待归类账单则发一条汇总通知，点击直达待归类页                                                                                                        |
| AI 对话（可选）  | 抽屉「AI 对话」：自然语言记账（先出待确认卡片，卡片编辑可新建分类）、查账 / 归因 / 消费习惯、**设置问答与代改（先出卡片）**、长期记忆、手动压缩；可整体关闭 |
| AI 截图记账      | 从相册选一张支付/账单截图 → 视觉模型识别时间、金额、商户 → 生成同样的待确认卡片（多笔各一张）；截图不入库，发送后询问是否删除原图                           |
| AI 漏记提醒      | 每天最多一次：按消费习惯判断今天是否漏记，模型只负责措辞，失败用模板兜底                                                                                    |
| 功能未开启提示   | 冷启动时若「自动记账」与「AI 对话」未开启（其一或全部），弹窗提示缺失项：关闭 / 不再显示（永久生效）/ 去设置                                                |

**设计原则**：同一份数据 + 同一组参数 = 确定的结果；后端不格式化金额、不弹提示、不保存展示状态（排序偏好、图表类型都由 UI 决定）。
**AI 边界**：AI 只调 `LedgerRepository` 与 `SettingsGateway` 的公开函数，写账目 / 改设置一律先出卡片、由用户确认；关闭 AI 后入口隐藏、后台不跑、零网络。
截图记账同样遵守这条边界：图片只在本轮回传一次，不写进账单、会话记录或本地文件。

---

## 2. 快速开始

### 2.1 环境要求

| 项目           | 版本                             | 说明                                  |
| -------------- | -------------------------------- | ------------------------------------- |
| JDK            | 17 或更高                        | 已在 JDK 21 上验证                    |
| Android SDK    | API 35（compileSdk / targetSdk） | minSdk 26，因此可直接使用 `java.time` |
| Gradle         | 8.9（由 wrapper 管理）           | 不用手动安装                          |
| Android Studio | Ladybug 及以上（可选）           | 命令行也能完成编译与测试              |

### 2.2 配置 SDK 路径

在项目根目录创建 `local.properties`（已在 `.gitignore` 中忽略）：

```properties
sdk.dir=D\:\\Android\\Sdk
```

或设置环境变量 `ANDROID_HOME` / `ANDROID_SDK_ROOT`。

### 2.3 编译与测试

```bash
# Windows PowerShell
.\gradlew.bat :app:assembleDebug        # 编译 APK
.\gradlew.bat :app:testDebugUnitTest   # 跑单元测试

# macOS / Linux
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

首次运行会下载 Gradle 发行版与依赖（wrapper 已指向国内镜像，见 `gradle/wrapper/gradle-wrapper.properties`）。

测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`

### 2.4 在 Compose UI 中接入

依赖链只有 `Database → Repository`，因此用**手工 DI**（官方 *Manual dependency injection* 指南）：
`AppContainer` 负责懒加载单例，`UconomyApplication` 里创建一次（**这两个类本仓库已提供**，
见 `di/AppContainer.kt` 与 `UconomyApplication.kt`，无需重复实现）。

UI 层取依赖：

```kotlin
val repo = (application as UconomyApplication).container.ledgerRepository
```

ViewModel 里调用，用 `Flow` + `stateIn` 交给 Compose：

```kotlin
class HomeViewModel(private val repo: LedgerRepository) : ViewModel() {

    // 今日账单：数据一变自动重发，UI 用 collectAsStateWithLifecycle() 接收
    val todayBills: StateFlow<List<Bill>> = repo
        .billsOfDay(System.currentTimeMillis())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // 本月概览
    val monthSummary: StateFlow<Summary?> = flow {
        emit(repo.summary(monthOf(System.currentTimeMillis())))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun addExpense(amount: Double, category: String) = viewModelScope.launch {
        try {
            repo.add(
                Bill(
                    amount = amount,
                    category = category,
                    time = System.currentTimeMillis(),
                    isIncome = false,
                ),
            )
        } catch (e: UconomyException) {
            // e.message 是可直接展示给用户的中文提示
        }
    }
}
```

> 写入用 `suspend`，必须在 `viewModelScope.launch` 等协程作用域中调用；
> 写入成功后无需手动刷新——Room 会通知相关 `Flow` 重新发射。

---

## 3. 架构说明

### 3.1 分层与依赖方向

```
┌──────────────────────────────────────────────┐
│ UI（Jetpack Compose + ViewModel，见 `ui/`）     │
└───────────────────┬──────────────────────────┘
                    │ 只调用 Repository 的公开函数
┌───────────────────▼──────────────────────────┐
│ LedgerRepository（data/repository）           │  业务规则、校验、事务、去重
│  · BillValidator    入参校验（纯函数）         │
│  · BillSearch       关键字匹配（纯函数）        │
│  · StatisticsCalculator  分桶计算（纯函数）    │
└───────────────────┬──────────────────────────┘
                    │ DAO 接口，返回 Flow / suspend
┌───────────────────▼──────────────────────────┐
│ Room（data/local）                            │  Entity、DAO、Database
└───────────────────┬──────────────────────────┘
                    │
┌───────────────────▼──────────────────────────┐
│ SQLite（设备本地文件 uconomy.db）              │
└──────────────────────────────────────────────┘
```

依赖**单向向下**：UI → Repository → DAO → SQLite。下层不感知上层，`data/model` 中的领域模型不依赖 Room，可以直接用纯 JVM 测试。

AI 层与记账层**并列而不是叠在上面**，它多了一个出口（网络），但写账目仍然回到同一入口：

```
ui/chat ──▶ AiRepository ──▶ ChatEngine ──▶ ChatClient（OkHttp / SSE，唯一网络出口）
                 │                 └──▶ ToolExecutor ──▶ LedgerRepository ──▶ DAO
                 │                                └──▶ SettingsGateway ──▶ AiSettings / AutoRecordSettings
                 └──▶ AiChatDao（会话与消息，独立于账单表）
```

- AI **不碰 DAO**：读账走 `LedgerRepository`，写账由 `AiRepository.confirmAction` 调 `LedgerRepository.add/update/delete`；
- 设置代改同样只经网关：`get_settings` 读当前快照，`propose_setting` 只产出卡片，确认时由 `AiRepository.confirmAction` 调 `SettingsGateway.apply`；网关与设置页共用同一份配置，影响提醒的键会立即重排闹钟；
- 会话与消息存 `ai_sessions` / `ai_messages`，与 `bills` 完全分离，删会话不影响账目；
- 关掉 AI 开关后，`ui/chat` 入口隐藏、`DailyReminderRunner` 不排 Worker、`AiRepository.send` 直接返回，网络出口不会被触达；
- 截图记账不改链路：`ScreenshotEncoder` 把图压成 data URL，`AiRepository.sendImage` 只在本轮 user 消息上带图，出口仍是 `ChatClient`。

自动记账在两处接入，方向仍然向下：

```
系统通知 ──▶ notification/UconomyNotificationListenerService ──▶ LedgerRepository.ingestNotification ──▶ DAO
                              └── Parsed 且 notifyEnabled ──▶ AutoRecordNotifyScheduler（1 秒后 Receiver → AutoRecordNotifier）
AlarmManager ──▶ notification/DailyReminderReceiver ──▶ DailyReminderRunner ──▶ LedgerRepository.pendingBills()
```

即：Android 组件层（`notification/`）只负责“拿事件、派发、排闹钟、调度并发送通知”，业务判断全部落在 Repository 与纯函数（`NotificationParser`、`ReminderPlan`、`AutoRecordNotice`）。详见[第 13 章](#13-自动记账通知录入--待归类--每日提醒)。

### 3.2 为什么没有 HTTP / 后端服务

Architecture 文档要求数据层作为「唯一可信数据源（SSOT）」暴露给 UI。记账数据只属于本机用户，没有多端同步需求（设计书未要求联网），因此：

- **没有**自建 REST API、没有服务器、没有账号体系——账目数据只在本机；AI 对话是客户端直连第三方模型，不属于本项目后端；
- Repository 的公开函数就是"接口契约"，设计书第 3 章定义的签名保持不变。结构性扩展集中在四处：分类图标 `emoji`（`Category.emoji`、`addCategory` / `updateCategoryEmoji`，随数据库 v3 引入；合法性判定集中在 `EmojiIcon`，与 UI 共用）；通知自动记账（`Bill.appSource`、`notification_events` 表、`ingestNotification` 等新函数，见[第 13 章](#13-自动记账通知录入--待归类--每日提醒)）；关键字搜索（`searchBills(range, keyword)` + 纯函数 `BillSearch`，见 [5.3](#53-查询返回-flow数据变化自动重发) / [10.10](#1010-调整搜索匹配规则)）；AI 对话（`ai_sessions` / `ai_messages` 两张表、`AiRepository` 与 13 个工具（含设置问答与代改），含截图识别的 `ChatMessage.imageDataUrl` + `ScreenshotEncoder`，见[第 14 章](#14-ai-对话agent) 与 [14.10](#1410-截图记账多模态)）；
- 将来若要做云同步，只需在 Repository 下方增加 `RemoteDataSource`，UI 层代码不用改。

### 3.3 单向数据流（UDF）配合方式

| 方向 | 机制                                                                          |
| ---- | ----------------------------------------------------------------------------- |
| 读   | `Repository` 返回 `Flow<T>`，Room 的 `InvalidationTracker` 在表变化时重新查询 |
| 写   | `suspend` 函数，挂起等待事务完成                                              |
| 结果 | 写入提交后，相关 `Flow` 自动发射最新值，UI 无需 `refresh()`                   |

---

## 4. 目录结构

```
app/src/main/java/com/uconomy/
├── UconomyApplication.kt            # 应用入口：持有 AppContainer
├── MainActivity.kt                  # 唯一 Activity：建立 Compose 内容树 + 通知跳转时清理本应用通知
├── di/
│   └── AppContainer.kt              # 手工 DI：Database / Repository / 自动记账与 AI 设置 / 设置网关 / 提醒调度（懒加载单例）
├── data/
    ├── model/                       # 领域模型（不依赖 Android / Room）
    │   ├── Bill.kt                  # 账单 + source/status/appSource 常量
    │   ├── Category.kt              # 分类 + 名称长度/保留名常量
    │   ├── Summary.kt               # 收入、支出、结余
    │   ├── Point.kt                 # 折线图时间桶
    │   ├── Range.kt                 # 左闭右开区间
    │   ├── Granularity.kt           # DAY / WEEK / MONTH
    │   ├── TimeRanges.kt            # weekOf / monthOf / yearOf / pastDays
    │   ├── Money.kt                 # 金额四舍五入（HALF_UP 到分）
    │   ├── IncomingNotification.kt  # 扁平化的通知入参 + IngestResult
    │   ├── NotificationEvent.kt     # 通知事件模型 + outcome 常量
    │   ├── AiChat.kt                # AiSession / AiMessage / PendingAction
    │   └── UconomyException.kt      # InvalidArgument / NotFound
    ├── local/                       # Room 层
    │   ├── entity/BillEntity.kt
    │   ├── entity/CategoryEntity.kt
    │   ├── entity/NotificationEventEntity.kt
    │   ├── entity/AiSessionEntity.kt
    │   ├── entity/AiMessageEntity.kt
    │   ├── entity/Projections.kt    # 统计查询的行投影
    │   ├── dao/BillDao.kt
    │   ├── dao/CategoryDao.kt
    │   ├── dao/NotificationEventDao.kt
    │   ├── dao/AiChatDao.kt         # 会话/消息（所有查询强制带 sessionId）
    │   ├── Mappers.kt               # Entity ↔ 领域模型
    │   ├── PresetCategories.kt      # 预设分类清单
    │   └── UconomyDatabase.kt       # @Database(version = 4) + 迁移 + 首次建库播种
    ├── ai/                          # AI 对话域（不碰 DAO，只经 LedgerRepository）
    │   ├── AiSettings.kt            # 开关 / 启动页 / 模型配置 + token 用量
    │   ├── SecretStore.kt           # Keystore AES-GCM 加密的 API Key
    │   ├── ChatProtocol.kt          # OpenAI 兼容 DTO + SSE 解析 + tool_calls 合并
    │   ├── ChatClient.kt            # OkHttp 流式请求 / 测试连接
    │   ├── ToolRegistry.kt          # 暴露给模型的工具 schema（含 get_settings / propose_setting）
    │   ├── ToolExecutor.kt          # 读直连仓库与设置快照，写只产出待确认卡片
    │   ├── SettingsGuide.kt         # 设置知识库 + 可代改键 + 跳转标记 + API Key 教程
    │   ├── SettingsGateway.kt       # 设置读写接口与 Android 实现（写后重排提醒）
    │   ├── ContextBuilder.kt        # system（含设置目录）+ 摘要 + 最近 10 条（保护工具调用完整性）
    │   ├── ChatEngine.kt            # 工具循环（最多 5 轮）
    │   ├── AiRepository.kt          # 对话域唯一入口（发送 / 卡片确认 / 设置确认 / 压缩 / 卡片内新建分类）
    │   ├── AiMemory.kt              # 长期记忆文件（4KB 上限、备份与撤销）
    │   ├── Compressor.kt            # 手动压缩：调模型生成摘要
    │   ├── HabitAnalyzer.kt         # 纯函数：消费习惯（≥7 天 / ≥70% / 日均≥1）
    │   ├── MissedRecordPlanner.kt   # 纯函数：今天是否漏记、该提醒哪个分类
    │   └── ScreenshotImage.kt       # 截图记账：长边 ≤1280 + JPEG 压缩 + base64（data URL）
    ├── settings/
    │   ├── AutoRecordSettings.kt    # 自动记账设置（SharedPreferences + StateFlow）
    │   └── NoticeGate.kt            # 「功能未开启」弹窗的「不再显示」标记
    └── repository/
        ├── LedgerRepository.kt      # ★ 对外唯一入口（含 ingestNotification / searchBills）
        ├── NotificationParser.kt    # 通知文本 → 金额/方向（纯函数）
        ├── BillValidator.kt         # 账单校验（纯函数）
        ├── BillSearch.kt            # 关键字匹配：金额/日期/备注/分类（纯函数）
        ├── EmojiIcon.kt             # 分类图标判定：ICU 分簇 + Emoji 属性（用 android.icu）
        └── StatisticsCalculator.kt  # 趋势分桶（纯函数）
├── notification/                    # 通知监听、记账通知与每日提醒（Android 组件层）
│   ├── UconomyNotificationListenerService.kt  # 监听服务 + NotificationAccess 权限检测
│   ├── NotificationScanLog.kt      # 通知自检（设置页数据源）
│   ├── ReminderPlan.kt             # 下次触发时刻/当日去重（纯函数）
│   ├── ReminderScheduler.kt        # AlarmManager 排闹钟
│   ├── ReminderNotifier.kt         # 通知渠道与汇总通知（每日提醒 / 漏记提醒）
│   ├── AutoRecordNotifier.kt       # 逐笔「已生成一笔自动记账」通知（独立高优先级渠道与 id）
│   ├── AutoRecordNotice.kt         # 纯函数：通知标题/正文拼装
│   ├── AutoRecordNotifyScheduler.kt # 1 秒延迟调度 + AutoRecordNotifyReceiver（避开微信通知）
│   ├── DailyReminderRunner.kt      # 到点编排：重排 → 数账单 → 发通知
│   ├── DailyReminderReceiver.kt    # 闹钟广播落点
│   ├── AiMissedRecordWorker.kt     # 漏记提醒：本地判定 + 模型措辞 + 模板兜底
│   └── BootReceiver.kt             # 开机/更新/改时间/改时区后重排
└── ui/                              # Compose 前端（每页 = Screen + ViewModel + Route）
    ├── theme/                       # Material 3 配色与主题
    ├── common/                      # 格式化、MoneyInput、TextInput、BillRow、DaySectionHeader、分类选择器、新建分类对话框（CategoryCreateDialog）、账单搜索栏（BillSearchBar/BillSearchEntry）、饼图/折线图、日期时间选择、一次性提示（TransientMessage）、功能未开启弹窗（FeatureNotice）
    ├── navigation/UconomyApp.kt     # 抽屉 + NavHost，集中管理全部路由
    ├── home/                        # 首页：今日/本月汇总、本月分类饼图、7 日趋势、搜索入口、最近账单（筛选/排序）
    ├── bills/                       # 账单：按月切换，列表 / 日历双视图，关键字搜索（本周/本月/本年）
    ├── pending/                     # 待归类：列出待归类账单，跳「去分类」，支持删除与撤销
    ├── classify/                    # 归类页：选分类 + 可改金额/备注 → confirmBill
    ├── unrecognized/                # 无法识别：补录 / 忽略（无金额的通知事件）
    ├── addbill/                     # 新增记账：收支切换、分类、金额、时间、备注（支持带参预填）
    ├── editbill/                    # 编辑记账：改分类/金额/时间/备注，可直接删除（账单页、首页条目进入）
    ├── categories/                  # 分类管理：预设与自定义分类均可改名/换图标/删除，图标支持自定义输入 emoji
    ├── chat/                        # AI 对话
    │   ├── ChatScreen.kt            # 消息流 + 卡片 + 工具链 + 摘要气泡 + 截图入口 + 设置跳转 / 「或」
    │   ├── ChatViewModel.kt         # 会话 / 发送 / 卡片 / 压缩状态 / 卡片内新建分类
    │   ├── SessionDrawer.kt         # 右侧会话抽屉
    │   ├── PendingActionCard.kt     # 待确认卡片（账单 / 设置变更）
    │   ├── ActionEditSheet.kt       # 卡片编辑表单（金额 / 分类 / 时间 / 备注，可新建分类）
    │   ├── ScreenshotDeleter.kt     # 删除原图：picker Uri → MediaStore Uri + 系统删除请求
    │   ├── AiConfigScreen.kt        # API 配置页
    │   ├── AiConfigViewModel.kt     # 预设选择 / 测试连接 / 清除 Key
    │   ├── AiMemoryScreen.kt        # AI 记忆页
    │   └── AiMemoryViewModel.kt     # 记忆读写 / 字节计数 / 撤销
    ├── settings/                    # 设置：一级入口页 + 自动记账 / AI 两个二级页
    │   ├── SettingsScreen.kt        # 一级页：自动记账 / AI / 分类管理 三个入口
    │   ├── AutoRecordSettingsScreen.kt  # 二级页：总开关、通知使用权、通知自检、记账通知、每日提醒、监听对象
    │   ├── AiSettingsScreen.kt      # 二级页：AI 开关、启动页、漏记提醒、删除截图询问、API 配置、AI 记忆、用量
    │   ├── SettingsComponents.kt    # 开关行 / 跳转行（各级页面共用）
    │   └── SettingsViewModel.kt     # 设置读写 + 提醒重排
    └── about/                       # 应用介绍 / 使用说明QA：随包发布的说明文本，离线可读
        ├── AboutContent.kt          # 内嵌的说明正文（三个章节）
        ├── AboutMarkdown.kt         # 简易 Markdown 解析：标题 / 段落 / 列表 / 行内加粗
        ├── AboutScreen.kt           # MarkdownTextScreen（共用长文页）+ AboutRoute，LazyColumn + 抽屉入口
        ├── FaqContent.kt            # 内嵌的常见问题（自动记账 / AI Agent 两节，共 4 组问答）
        └── FaqScreen.kt             # FaqRoute：使用说明QA 页，复用同一个长文排版

app/src/test/java/com/uconomy/
├── data/local/MigrationTest.kt          # 用真实 v1/v2/v3 库建表后交给 Room 打开
├── data/model/TimeRangesTest.kt
├── data/repository/
│   ├── RepositoryTestBase.kt            # Robolectric + 内存 Room
│   ├── BillValidatorTest.kt
│   ├── BillSearchTest.kt                # 关键字匹配规则（纯 JVM）
│   ├── StatisticsCalculatorTest.kt
│   ├── LedgerRepositoryBillTest.kt
│   ├── LedgerRepositoryCategoryTest.kt
│   ├── LedgerRepositoryIngestTest.kt    # ingestNotification 全分支
│   ├── LedgerRepositorySearchTest.kt    # searchBills 契约（区间/状态/排序/刷新）
│   ├── EmojiIconTest.kt                 # 图标判定（分簇 + Emoji 属性 + 区块兜底）
│   └── NotificationParserTest.kt        # 解析规则
├── data/settings/AutoRecordSettingsTest.kt
├── data/settings/NoticeGateTest.kt      # 「不再显示」标记：默认关、跨实例生效、不污染功能配置
├── data/ai/
│   ├── AiSettingsTest.kt                # 默认值 / 持久化 / token 累加
│   ├── SecretStoreTest.kt               # 加密存取 / 掩码 / 清除
│   ├── SseParserTest.kt                 # SSE 分片与 tool_calls 合并
│   ├── ToolRegistryTest.kt              # 工具 schema 契约（13 个）
│   ├── ToolExecutorTest.kt              # 读工具查库、写工具不落库、设置工具只出卡片
│   ├── ContextBuilderTest.kt            # 记忆 / 摘要 / 历史裁剪 / 设置目录注入
│   ├── ChatEngineTest.kt                # 工具循环与卡片聚合
│   ├── AiRepositoryTest.kt              # 发消息 / 确认（账单与设置）/ 压缩 / 删除会话
│   ├── SettingsGuideTest.kt             # 设置目录 / 值规范化 / 跳转标记 / 卡片文案
│   ├── AndroidSettingsGatewayTest.kt    # 写设置 / 重排提醒 / 拒绝未同意隐私与非法值
│   ├── HabitAnalyzerTest.kt             # 习惯阈值
│   ├── MissedRecordPlannerTest.kt       # 今天是否提醒
│   ├── MemoryStoreTest.kt               # 4KB 上限 / 撤销 / 清空
│   ├── CompressorTest.kt                # 摘要生成与失败兜底
│   └── ChatMessageSerializationTest.kt  # 纯文本 content / 带图 content 数组 / tool_calls 形状
├── notification/
│   ├── ReminderPlanTest.kt
│   ├── AutoRecordNoticeTest.kt          # 记账通知文案：方向/金额/来源/原文兜底
│   └── NotificationScanLogTest.kt
├── ui/about/AboutMarkdownTest.kt        # 应用介绍 / 使用说明QA 的 Markdown 解析
├── ui/bills/BillsViewModelTest.kt       # 账单页搜索（结果/汇总/范围/忽略日历选日）
├── ui/common/
│   ├── MoneyInputTest.kt                # 金额输入过滤
│   ├── TextInputTest.kt                 # 按 Unicode 码点截断/计长
│   ├── FormatTest.kt                    # 金额格式化
│   └── FeatureNoticeTest.kt             # 「功能未开启」弹窗文案：缺哪个提示哪个
├── ui/editbill/EditBillViewModelTest.kt
├── ui/home/HomeViewModelTest.kt
├── ui/chat/
│   ├── ChatViewModelTest.kt             # 发送状态、卡片确认、Key 状态、卡片新建分类
│   └── ScreenshotDeleterTest.kt         # picker Uri → MediaStore Uri 换算
└── ui/pending/PendingViewModelTest.kt

app/src/main/AndroidManifest.xml      # Application、MainActivity（竖屏）、监听服务、三个 receiver（每日提醒 / 开机重排 / 延迟记账通知）
app/schemas/                          # Room 导出的 schema 契约快照（当前 4.json），随版本一起提交
```

---

## 5. API 契约总览

所有**记账**函数都在 `com.uconomy.data.repository.LedgerRepository` 中；**AI 对话**域的入口是 `com.uconomy.data.ai.AiRepository`（会话、发送、卡片确认（账单与设置）、压缩，见[第 14 章](#14-ai-对话agent)）。
设计书第 3 章列出的函数签名与原文一致；
非设计书扩展（`searchBills`、通知自动记账相关函数）在各自小节单独标注。
时间一律为**毫秒时间戳**，金额一律为**元（Double）**，后端不做任何格式化或符号处理。

### 5.1 时间区间（`com.uconomy.data.model`）

```kotlin
fun weekOf(anchorMillis: Long): Range   // 所在自然周（周一 00:00 起）
fun monthOf(anchorMillis: Long): Range  // 所在自然月
fun yearOf(anchorMillis: Long): Range   // 所在自然年
fun pastDays(n: Int, now: Long = System.currentTimeMillis()): Range
```

- `pastDays(n)`：包含今天在内的最近 n 个自然日，`n > 0`，否则抛 `IllegalArgumentException`；
- 所有区间左闭右开 `[start, end)`；`Range(start, end)` 要求 `start < end`，否则构造即抛异常；
- 时区默认系统时区，内部按 `LocalDate.atStartOfDay(zone)` 计算，跨夏令时也不会偏移。

### 5.2 增、删、改（`suspend`）

```kotlin
suspend fun add(bill: Bill): Long    // 返回新条目 id；externalKey 重复时返回已有 id
suspend fun update(bill: Bill)       // 按 id 覆盖，id 必须已存在
suspend fun delete(id: Long)         // id 必须已存在，否则抛 NotFound
```

### 5.3 查询（返回 `Flow`，数据变化自动重发）

```kotlin
fun billsBetween(range: Range): Flow<List<Bill>>   // 区间内 confirmed，time 倒序
fun billsOfDay(dayMillis: Long): Flow<List<Bill>>  // 当天 confirmed，time 倒序
fun pendingBills(): Flow<List<Bill>>               // 待归类，time 倒序
suspend fun billById(id: Long): Bill?              // 不存在返回 null

/** 区间内按关键字搜索 confirmed；空关键字等价于 billsBetween。 */
fun searchBills(range: Range, keyword: String): Flow<List<Bill>>
```

排序约定：`time` 倒序，时间相同时按 `id` 倒序（结果稳定）。按金额排序、筛选收支属于 UI 展示逻辑，后端不提供。

`searchBills` 的匹配规则集中在纯函数 `BillSearch`（可单测，UI 与后端共用同一口径）：

- 关键字去首尾空白、去 `¥` 与千分位逗号后做**包含匹配**，忽略大小写；
- 命中**金额 / 日期 / 备注 / 分类名**任意一项即可：金额展开为 `1234.50`、`1234.5`、`1,234.50`，日期展开为 `2026/11/13`、`2026-11-13`、`2026年11月13日`、`2026/11`、`11/13`、`11月13日` 等常见写法；
- 金额与日期**在 Kotlin 侧展开**而不是下推 SQL：`CAST(amount AS TEXT)` 只有 `12.5` 一种形式，SQLite 的 `date()` 又受时区/版本影响，且无法单测；
- 搜索只返回 `confirmed` 条目（待归类不参与），结果按 `time` 倒序。

### 5.4 归类

```kotlin
suspend fun confirmBill(
    id: Long,
    category: String,
    amount: Double? = null,
    note: String? = null,
)
suspend fun revertToPending(id: Long)                    // 撤销归类
```

- 只对 `pending` 生效；对已确认条目调用**不做修改**（幂等）；
- `category` 必须存在，且方向与该条目的 `isIncome` 一致；
- `amount` 传 `null` 表示沿用原金额，传入时按账单规则重新四舍五入到分并校验 `> 0`（归类页允许改金额）；
- `note` 传 `null` 表示沿用原备注，传入时**整段覆盖**并校验长度 ≤ 200 字（归类页的备注框预填通知原文，用户可改成自己的备注）；
- 金额、备注与分类在**同一事务**内写入：任何一项失败都不会留下「金额/备注已改、但仍未归类」的中间态；
- `revertToPending` 把账单退回 `category = ""`、`status = "pending"`，供待归类页的「撤销」使用；账单不存在时抛 `NotFound`，对已经是 `pending` 的条目幂等。

### 5.5 分类管理

```kotlin
fun categories(isIncome: Boolean): Flow<List<Category>>  // sortOrder 升序
suspend fun addCategory(name: String, isIncome: Boolean, emoji: String): Long
suspend fun renameCategory(id: Long, newName: String)
suspend fun updateCategoryEmoji(id: Long, emoji: String)
suspend fun deleteCategory(id: Long): Int                // 返回变为未归类的账单数
```

- `isPreset` 只表示「首次建库时播种」，不代表只读：预设分类同样可以改名、换图标、删除；
- 名称去首尾空格后按 Unicode 码点计 1–10 字，同方向内唯一，「未归类」为保留名；
- `emoji` 必须是**一个** emoji（用户可自行输入，不再限于内置面板），判定见 `EmojiIcon`：先按 grapheme cluster 分簇，再查 Unicode 的 `Emoji` 属性，并对旧系统认不出的新 emoji 用 `U+1F000–U+1FAFF` 区块兜底；`👨‍👩‍👧`、`🇨🇳`、`1️⃣`、`👍🏽`、`🏴󠁧󠁢󠁳󠁣󠁴󠁿` 都合法，`A`、`汉`、`★`、`🍜🍔` 抛 `InvalidArgument`；UI 侧调用同一个函数做实时提示（非法时禁用保存按钮），因此不会出现「页面说合法、保存却报错」；
- 改名：同一事务内更新分类表 + 同步账单的 `category`；
- 删除：同一事务内把该分类下账单置为 `category = ""`、`status = "pending"`，再删分类；**账单不删除**。

### 5.6 统计（只统计 `confirmed`，金额四舍五入到分）

```kotlin
suspend fun summary(range: Range): Summary
suspend fun categoryAmount(range: Range, isIncome: Boolean = false): Map<String, Double>
suspend fun trend(range: Range, granularity: Granularity = Granularity.DAY): List<Point>
```

- `summary`：收入合计、支出合计、结余（`balance = income - expense`）；
- `categoryAmount`：键为分类名，**金额降序、同金额按分类名升序**（实际是 `LinkedHashMap`，迭代有序）；金额为 0 的分类不返回；不包含空字符串键与结余；
- `trend`：自然日 / 自然周（周一起）/ 自然月对齐；`periodStart` 可能早于 `range.start`；只累加落到 `Range` 内的账单；首尾桶可能不完整；**空桶补 0**；按时间升序。

### 5.7 通知事件（自动记账）

```kotlin
suspend fun ingestNotification(
    incoming: IncomingNotification,
    now: Long = System.currentTimeMillis(),
): IngestResult

fun pendingEvents(): Flow<List<NotificationEvent>>       // outcome = needs_manual，postedTime 倒序
suspend fun notificationEventById(id: Long): NotificationEvent?
suspend fun ignoreEvent(id: Long)                        // needs_manual → ignored
suspend fun linkEventToBill(eventId: Long, billId: Long)  // 补录完成后关联，幂等
fun captureCountOfDay(dayMillis: Long): Flow<Int>        // 当日捕获到的通知事件条数（设置页自检）
fun latestCaptureTime(): Flow<Long?>                     // 最近一次捕获的时间，null 表示从未捕获
suspend fun purgeResolvedEventsBefore(cutoff: Long): Int  // 清理已处理事件
```

`IngestResult` 的六个分支决定调用方（监听服务）是否需要做后续动作：

| 结果                      | 含义                                                | 是否写库              |
| ------------------------- | --------------------------------------------------- | --------------------- |
| `NotRelevant`             | 不是微信/支付宝，或文本不含交易关键字               | 否                    |
| `Stale`                   | `postedTime` 早于 10 分钟窗口                       | 否                    |
| `Duplicate(billId)`       | 该去重键（`notificationKey\|postTime`）已生成过账单 | 只刷新事件文本        |
| `Parsed(eventId, billId)` | 解析出金额与方向，已建 `pending` 账单               | 是                    |
| `NeedsManual(eventId)`    | 有交易特征但解析不出金额/方向                       | 事件表 `needs_manual` |
| `Ignored(eventId)`        | 命中退款/收益等已知可忽略关键字                     | 事件表 `ignored`      |

---

## 6. 数据模型与数据库设计

### 6.1 领域模型（`data/model`）

| 模型                   | 字段                                                                                               | 说明                                                                                                                                         |
| ---------------------- | -------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------- |
| `Bill`                 | `id, amount, category, time, isIncome, note, source, status, externalKey, appSource`               | 在 3.1.1 基础上增加 `appSource`（wechat / alipay，手动账单为 null）；`source = accessibility` 仅用于兼容历史数据（已停用，新数据不会再产生） |
| `Category`             | `id, name, isIncome, isPreset, sortOrder, emoji`                                                   | 在 3.1.2 基础上增加 `emoji`（列表/选择器图标），其余字段不变                                                                                 |
| `Summary`              | `income, expense` + 计算属性 `balance`                                                             | 结余只由此提供                                                                                                                               |
| `Point`                | `periodStart, income, expense`                                                                     | 折线图时间桶                                                                                                                                 |
| `Range`                | `start, end`                                                                                       | 左闭右开，构造时校验 `start < end`                                                                                                           |
| `IncomingNotification` | `notificationKey, packageName, title, text, postedTime`                                            | 监听层压平后的通知入参（`IngestResult` 也定义在此文件）                                                                                      |
| `NotificationEvent`    | `id, notificationKey, appSource, packageName, title, text, postedTime, outcome, billId, createdAt` | 一条“来自微信/支付宝且命中交易关键字”的通知                                                                                                  |

常量集中在 `Bill` / `Category` / `NotificationEvent` 的 `companion object` 里（`STATUS_CONFIRMED`、`SOURCE_NOTIFICATION`、`APP_SOURCE_WECHAT`、`OUTCOME_NEEDS_MANUAL`、`RESERVED_NAME`…），避免魔法字符串散落。

### 6.2 表结构（Room 导出，`app/schemas/…/4.json` 为当前契约快照；`1.json` / `2.json` / `3.json` 是升级起点的历史快照，`version` 分别为 1、2、3）

**bills**

| 列            | 类型    | 约束     | 说明                                                                         |
| ------------- | ------- | -------- | ---------------------------------------------------------------------------- |
| `id`          | INTEGER | PK 自增  | 新增传 0                                                                     |
| `amount`      | REAL    | NOT NULL | 元，恒为正                                                                   |
| `category`    | TEXT    | NOT NULL | 分类**名称**；pending 时为空串                                               |
| `time`        | INTEGER | NOT NULL | 交易发生时间（毫秒）                                                         |
| `isIncome`    | INTEGER | NOT NULL | 0 支出 / 1 收入                                                              |
| `note`        | TEXT    | NOT NULL | ≤ 200 字                                                                     |
| `source`      | TEXT    | NOT NULL | manual / notification / ai；另有历史值 accessibility（已停用，仅兼容旧数据） |
| `status`      | TEXT    | NOT NULL | confirmed / pending                                                          |
| `externalKey` | TEXT    | NULL     | 通知去重键                                                                   |
| `appSource`   | TEXT    | NULL     | wechat / alipay；手动录入为 NULL                                             |

索引：

| 索引                   | 服务场景                                                    |
| ---------------------- | ----------------------------------------------------------- |
| `UNIQUE(externalKey)`  | 通知去重；SQLite 允许多个 `NULL`，正好满足「可空且唯一」    |
| `(status, time)`       | 区间列表、日历、待归类页：过滤 + 排序一次走完，无临时表排序 |
| `(category, isIncome)` | 分类改名/删除时批量更新账单                                 |

**categories**

| 列          | 类型    | 约束     | 说明                                                                                                 |
| ----------- | ------- | -------- | ---------------------------------------------------------------------------------------------------- |
| `id`        | INTEGER | PK 自增  |                                                                                                      |
| `name`      | TEXT    | NOT NULL | 去首尾空格后 1–10 字                                                                                 |
| `isIncome`  | INTEGER | NOT NULL | 0 支出 / 1 收入                                                                                      |
| `isPreset`  | INTEGER | NOT NULL | 1 表示预设（可改名/换图标/删除，只标记来源）                                                         |
| `sortOrder` | INTEGER | NOT NULL | 小的在前                                                                                             |
| `emoji`     | TEXT    | NOT NULL | 分类图标，单个 emoji（1–16 个码点，如 `👨‍👩‍👧` 5 个、`🏴󠁧󠁢󠁳󠁣󠁴󠁿` 7 个；v3 新增，迁移后先为 `''`，再回填预设图标） |

索引：`UNIQUE(name, isIncome)`（同方向内唯一，跨方向允许同名）、`(isIncome, sortOrder)`（列表查询顺序）。

**notification_events**（v3 新增，通知自动记账的审计日志）

| 列                | 类型    | 约束     | 说明                                                                                     |
| ----------------- | ------- | -------- | ---------------------------------------------------------------------------------------- |
| `id`              | INTEGER | PK 自增  |                                                                                          |
| `notificationKey` | TEXT    | NOT NULL | 去重键 `StatusBarNotification.key\|postTime`（见 [13.2](#132-工作流-a通知--待归类账单)） |
| `appSource`       | TEXT    | NOT NULL | wechat / alipay                                                                          |
| `packageName`     | TEXT    | NOT NULL | 原始包名                                                                                 |
| `title`           | TEXT    | NOT NULL | 通知标题                                                                                 |
| `text`            | TEXT    | NOT NULL | 正文（`EXTRA_TEXT` / `BIG_TEXT` / 多行去重拼接）                                         |
| `postedTime`      | INTEGER | NOT NULL | 通知时间，同时作为账单交易时间                                                           |
| `outcome`         | TEXT    | NOT NULL | parsed / needs_manual / ignored                                                          |
| `billId`          | INTEGER | NULL     | 解析成功时关联的账单 id                                                                  |
| `createdAt`       | INTEGER | NOT NULL | 入库时间，用于清理策略                                                                   |

索引：`UNIQUE(notificationKey)`（同一条通知只处理一次）、`(outcome, postedTime)`（「无法识别」列表与当日计数都是“按结果过滤 + 按时间排序”）。

### 6.3 预设分类播种

`UconomyDatabase` 挂了一个 `RoomDatabase.Callback.onCreate`，在**建表事务内**用 `execSQL` 写入：

- 支出：餐饮、日用、交通、购物、居住、娱乐、医疗、教育、人情、快递（`sortOrder` 0–9）
- 收入：工资、奖金、红包、分红、股票、兼职（`sortOrder` 0–5）

每个预设分类都自带一个 emoji 图标（如餐饮 🍜、交通 🚌、工资 💼），与建表同一事务写入。

不通过 DAO 是因为 `onCreate` 阶段 DAO 尚未就绪；同一事务保证「有表必有分类」，不会出现空分类的中间态。

### 6.4 数据库版本与迁移

| 版本 | 结构变更                                                                    | 数据变更                                                   | 迁移            |
| ---- | --------------------------------------------------------------------------- | ---------------------------------------------------------- | --------------- |
| v1   | 初版：`bills` + `categories`（5 列，无图标）                                | 播种预设分类，末位为「其他」                               | —               |
| v2   | **无**（`1.json` 与 `2.json` 的建表语句逐字相同）                           | 预设末位「其他」→「快递」/「兼职」，并同步改写引用它的账单 | `MIGRATION_1_2` |
| v3   | `categories` 增 `emoji`；`bills` 增 `appSource`；新增 `notification_events` | 回填预设分类图标                                           | `MIGRATION_2_3` |
| v4   | 新增 `ai_sessions`、`ai_messages` 两张表                                    | **无**（旧表一列未动）                                     | `MIGRATION_3_4` |

历史快照 `1.json` / `2.json` **不可再改**——它们代表已发布到用户设备上的真实结构，改了迁移测试就失去基准。`MIGRATION_2_3` 补列走 `ensureColumn`（先查 `PRAGMA table_info` 再决定是否 `ALTER TABLE`），对「已经带 `emoji` 的中间状态」同样安全，重复执行不报错。

### 6.5 迁移脚本一览

| 迁移            | 内容                                                                                                               |
| --------------- | ------------------------------------------------------------------------------------------------------------------ |
| `MIGRATION_1_2` | 预设末位分类「其他」→「快递」/「兼职」，并同步账单里的 `category`                                                  |
| `MIGRATION_2_3` | `categories` 增加 `emoji` 列并回填预设图标；`bills` 增加 `appSource` 列；新建 `notification_events` 表及其两个索引 |
| `MIGRATION_3_4` | 新建 `ai_sessions` / `ai_messages` 两张表及各自索引；旧数据零影响                                                  |

改表结构时的固定步骤：Entity → Mappers → 领域模型 → `version + 1` + 新 `Migration` → `.addMigrations(...)` → 提交新 schema JSON。

---

## 7. 校验规则与异常

### 7.1 账单规则（`add` / `update` 共用）

| 规则                                                                  | 违反时抛出                           |
| --------------------------------------------------------------------- | ------------------------------------ |
| `add` 时 `id == 0`                                                    | `InvalidArgument`                    |
| `update` 时 `id > 0` 且记录存在                                       | `InvalidArgument` / `NotFound`       |
| `amount` 四舍五入到分后 > 0                                           | `InvalidArgument`                    |
| `time > 0`                                                            | `InvalidArgument`                    |
| `note.length <= 200`                                                  | `InvalidArgument`                    |
| `source ∈ {manual, notification, ai}`（另允许历史值 `accessibility`） | `InvalidArgument`                    |
| `status ∈ {confirmed, pending}`                                       | `InvalidArgument`                    |
| `confirmed` 必须有分类，且分类存在、方向匹配                          | `InvalidArgument`                    |
| `pending` 必须为空分类                                                | `InvalidArgument`                    |
| `notification` 必须带 `externalKey`                                   | `InvalidArgument`                    |
| `appSource` 为 null 或 ∈ {wechat, alipay}                             | `InvalidArgument`                    |
| `externalKey` 非空时全局唯一（重复则返回已有 id）                     | 冲突时 `InvalidArgument`（`update`） |

### 7.2 分类规则

| 规则                                                      | 违反时抛出        |
| --------------------------------------------------------- | ----------------- |
| 名称去空格后按码点计 1–10 字                              | `InvalidArgument` |
| 同方向内不重名                                            | `InvalidArgument` |
| 不能叫「未归类」                                          | `InvalidArgument` |
| `emoji` 不是单个 emoji（空、多枚、夹文字、非 emoji 字符） | `InvalidArgument` |
| 分类 id 不存在                                            | `NotFound`        |
| 账单分类不存在或方向不匹配                                | `InvalidArgument` |

### 7.3 异常体系

```kotlin
sealed class UconomyException(message: String) : Exception(message) {
    class InvalidArgument(message: String) : UconomyException(message)  // 入参不合法
    class NotFound(message: String) : UconomyException(message)         // id 不存在
}
```

都是**可预期**的业务异常，`message` 是可直接展示的中文提示。UI 里 `catch (e: UconomyException)` 提示用户即可；用密封类是为了能 `when` 穷举，而不是靠字符串判断。

---

## 8. 关键实现决策

| 决策                                                                                                           | 原因                                                                                                                                                                                                                                    |
| -------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 读用 `Flow`，写用 `suspend`                                                                                    | Room 自动追踪表变化，UI 不需要手动刷新，也不会漏刷新                                                                                                                                                                                    |
| 分类改名/删除用 `withTransaction`                                                                              | 两张表必须同时成功，避免账单指向不存在的分类                                                                                                                                                                                            |
| `externalKey` 去重先查、插入时再兜底捕获唯一约束异常                                                           | 通知可能并发重复推送；「查 + 插」之间有竞态，唯一索引才是最终防线                                                                                                                                                                       |
| 所有区间左闭右开                                                                                               | 相邻区间拼接不重不漏，`pastDays` 长度可精确验算                                                                                                                                                                                         |
| 用 `atStartOfDay(zone)` 而不是 `+ 24h`                                                                         | 夏令时当天只有 23/25 小时，加固定毫秒会让桶起点漂移                                                                                                                                                                                     |
| 金额用 `BigDecimal.valueOf` + `HALF_UP`                                                                        | `BigDecimal(double)` 会把二进制误差放大（`2.675 → 2.67`），`valueOf` 按十进制字面量构造，结果符合直觉                                                                                                                                   |
| 趋势分桶在 Kotlin 侧做                                                                                         | SQLite 日期函数无法表达「周一为一周起点」与夏令时；纯函数还可单测                                                                                                                                                                       |
| SQL 里不写死状态字面量                                                                                         | 状态作为参数传入，避免 SQL 与 `Bill` 常量不同步                                                                                                                                                                                         |
| `categoryAmount` 返回 `LinkedHashMap`                                                                          | `Map` 本身不保证顺序，用有序实现满足「金额降序 + 名称升序」的契约                                                                                                                                                                       |
| 预设分类在 `onCreate` 事务内播种                                                                               | 与建表同成同败，不会出现「有表无分类」                                                                                                                                                                                                  |
| 通知事件独立成 `notification_events` 表                                                                        | 事件没有金额和方向，放进 `bills` 要绕过一串校验，还会污染统计口径                                                                                                                                                                       |
| 解析不出金额/方向时不猜，落 `needs_manual`                                                                     | 记错金额比漏记更难发现；漏记至少能在「无法识别」页补救                                                                                                                                                                                  |
| `postedTime` 早于 10 分钟直接丢弃                                                                              | 首次授权后系统会回放通知栏里的旧通知，不设窗口会把历史交易拉进来                                                                                                                                                                        |
| 同一去重键（`notificationKey\|postTime`）只建一次账单                                                          | 通知被原地更新（postTime 不变）时只刷新事件文本；微信复用同一通知 id 推送的新交易会正常记账                                                                                                                                             |
| 闹钟只排「下一次」，触发后再算下一次                                                                           | 固定 24h 间隔在夏令时/换时区后会漂到 19:00 或 21:00                                                                                                                                                                                     |
| 下一次触发用严格大于（`>`）判断                                                                                | 触发瞬间会立刻重排；用 `>=` 会把同一时刻判成“今天未到点”，一天连发两次                                                                                                                                                                  |
| `DailyReminderRunner` 先排下一天再查库发通知                                                                   | 查询或发通知抛异常时提醒链不会断，最坏只少一次提醒                                                                                                                                                                                      |
| 只有通知真的发出去才记录 `lastRemindDate`                                                                      | 否则用户晚于提醒时间才授权通知权限，会因失败记录错过当天提醒                                                                                                                                                                            |
| `lastRemindDate` 不放进 `AutoRecordConfig`                                                                     | 它是运行状态而不是用户配置，放进去每次提醒都会触发一次无意义的界面刷新                                                                                                                                                                  |
| 键盘高度只由 `Scaffold(contentWindowInsets = WindowInsets.safeDrawing)` 计入一次，Manifest 固定 `adjustResize` | `safeDrawing` 已包含 IME 且与系统栏取并集，内容里再 `imePadding()` 会把键盘高度算两遍；不声明 `adjustResize` 时系统可能选 `adjustPan` 把整页上推，造成「过度上滑 + 键盘上方大片空白」                                                   |
| 分类图标用 grapheme 分簇 + Unicode `Emoji` 属性判定（`EmojiIcon`），不用码点区间                               | 一个用户感知的 emoji 可能是 1–8 个码点、且分散在多个区块（`☕` U+2615 与 `🍜` U+1F35C 相隔三万多）：区间判断会拒掉 `☕` `✈` `⭐`，按码点计长会拒掉 `👨‍👩‍👧`。属性表随系统版本冻结，因此对 `U+1F000–U+1FAFF` 整体放行，保证旧系统也能保存新 emoji |
| 搜索的金额/日期在 Kotlin 侧展开成多种文本再包含匹配                                                            | `CAST(amount AS TEXT)` 只有 `12.5` 一种形式，SQLite `date()` 又受时区与版本影响；纯函数还能覆盖 `1,234`、`11月13日` 这类输入并单独测试                                                                                                  |
| 搜索与列表共用 `billsBetween` 的同一个 Flow                                                                    | 新增/编辑/删除后搜索结果自动刷新，不会出现“搜索停在旧值”；也避免 SQL 与匹配器两套口径                                                                                                                                                   |
| 搜索态隐藏月份与日历、汇总改为结果合计                                                                         | 结果本身跨月，保留当月汇总会误导；平铺列表副标题带日期，避免看不出是哪一天                                                                                                                                                              |
| AI 写账目一律先出卡片                                                                                          | 模型幻觉会直接污染统计；卡片让用户用一次点击兜住，删除还要二次确认                                                                                                                                                                      |
| `tool_calls` 增量按 `index` 合并、id 取首个非空                                                                | 不同厂商的下发方式不同（有的每片带 id，有的只带 index），按 index 才稳定                                                                                                                                                                |
| 历史裁剪保护工具往返                                                                                           | `assistant(tool_calls)` 与对应 `tool` 结果被切开会被服务端直接 400；半截记录整段丢弃                                                                                                                                                    |
| 漏记提醒「本地判定 + 模型措辞」                                                                                | 判定必须可测、便宜、可离线；模型只负责把「餐饮今天 0 笔」写成像人话的提醒，失败用模板                                                                                                                                                   |
| 记账通知放在事务提交之后、且只对 `Parsed` 发                                                                   | 通知失败/无权限不能让已生成的账单回滚；`Duplicate` 与 `needs_manual` 都不该打扰用户                                                                                                                                                     |
| 每笔通知用 `billId` 派生独立 id，不共用每日提醒的固定 id                                                       | 逐笔记录必须都能单独看到；固定 id 会互相覆盖，撞上 1001/1002 还会把汇总提醒顶掉                                                                                                                                                         |
| 通知文案抽成纯函数 `AutoRecordNotice`                                                                          | 标题口径只有一处，可直接在 JVM 上单测，不依赖 Android 通知 API                                                                                                                                                                          |
| 卡片新建分类与分类管理页共用 `CategoryCreateDialog`                                                            | 两套表单必然漂移（名称长度、图标校验不一致），共用后不会出现「卡片能建、分类页拒绝」                                                                                                                                                    |
| 记账通知用独立 `IMPORTANCE_HIGH` 渠道（`auto_record_v2`）                                                      | 账单在后台已及时生成，但华为/荣耀等 ROM 会把 DEFAULT 渠道的后台通知压到应用前台才投递；高优先级渠道 + 系统后台白名单是应用侧唯一能做的改善，旧 DEFAULT 渠道在升级时删除                                                                 |
| 记账通知延迟 1 秒用 `AlarmManager` 而不是 `delay`                                                              | 监听服务里的 `delay` 会在服务被系统回收时丢掉通知；闹钟能唤醒进程，顺便与微信支付通知错开，避免两条通知挤在一起像重复                                                                                                                   |
| 顶部入口一律回到该页根节点（不 `saveState` / `restoreState`）                                                  | 从通知进入的「待归类」是压在首页之上的普通页面，`saveState` 会把它记成首页的子栈；之后点「首页」或「设置」时 `restoreState` 又把它恢复出来，表现为弹回待归类。放弃 tab 子栈恢复，换取可预测的导航                                       |
| 记忆只存不可计算的信息                                                                                         | 消费习惯实时从账单算，避免记忆文件与真实数据两份口径打架                                                                                                                                                                                |
| API Key 用 Keystore 加密并排除备份                                                                             | 换机后密文本来也解不开，但它不该离开设备；备份规则显式排除 `ai_settings.xml`                                                                                                                                                            |
| 关闭 AI 时抽屉入口隐藏而不是置灰                                                                               | 开关语义是「整块功能不存在」，避免用户误以为还能用                                                                                                                                                                                      |
| 截图塞进多模态 `content`，而不是另起一套 OCR 接口                                                              | 一套协议就够：模型看到图就能调现有工具，「写账先出卡片」的边界不用改                                                                                                                                                                    |
| 截图压到长边 1280 / JPEG 75                                                                                    | 手机原图 base64 接近 7MB，部分网关会直接拒绝且首字节很慢；OCR 只需要文字清晰                                                                                                                                                            |
| 识图模型独立配置、留空回退对话模型                                                                             | `deepseek-chat` / `qwen-plus` 这类纯文本模型不接受图片；逼用户换模型会牺牲文字对话体验                                                                                                                                                  |
| 删除原图只发 `createDeleteRequest`，不申请相册写权限                                                           | 平台不允许应用静默删除别的应用创建的图片；让系统弹确认既合规，也不必为删一张图背全量相册权限                                                                                                                                            |
| Photo Picker 的代理 Uri 先换回 MediaStore Uri 再删                                                             | picker Uri 只带临时读权限，直接交给系统会被拒绝；换成 `content://media/external/images/media/{id}` 才有机会成功，失败则降级提示手动删除                                                                                                 |

---

## 9. 测试

当前 **393 个用例全部通过**（`LedgerRepositoryBillTest` 28 / `LedgerRepositoryCategoryTest` 22 / `NotificationParserTest` 27 /
`LedgerRepositoryIngestTest` 17 / `TimeRangesTest` 15 / `BillValidatorTest` 15 / `ReminderPlanTest` 14 /
`AutoRecordSettingsTest` 9 / `EmojiIconTest` 8 / `BillSearchTest` 7 / `EditBillViewModelTest` 7 / `MigrationTest` 7 /
`StatisticsCalculatorTest` 6 / `NotificationScanLogTest` 6 / `AutoRecordNoticeTest` 6 / `LedgerRepositorySearchTest` 5 / `MoneyInputTest` 5 /
`TextInputTest` 5 / `FormatTest` 5 / `BillsViewModelTest` 5 / `AboutMarkdownTest` 6 / `PendingViewModelTest` 3 / `HomeViewModelTest` 2 /
`NoticeGateTest` 3 / `FeatureNoticeTest` 4 /
AI：`ToolExecutorTest` 31 / `AiRepositoryTest` 20 / `SseParserTest` 11 / `ContextBuilderTest` 11 / `AiSettingsTest` 10 /
`ChatViewModelTest` 10 / `HabitAnalyzerTest` 9 / `MemoryStoreTest` 8 / `CompressorTest` 8 / `SecretStoreTest` 7 /
`ToolRegistryTest` 7 / `MissedRecordPlannerTest` 7 / `ChatEngineTest` 6 / `ScreenshotDeleterTest` 6 /
`ChatMessageSerializationTest` 5），
全部在 JVM 上运行，无需模拟器。

```bash
.\gradlew.bat :app:testDebugUnitTest          # 跑全部
.\gradlew.bat :app:testDebugUnitTest --tests "com.uconomy.data.repository.*"
```

| 测试文件                       | 覆盖内容                                                                                                                                                                                                                                                                                                                                                           |
| ------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `TimeRangesTest`               | 周一为周首、跨月/闰年、`pastDays` 长度与参数校验、`Range` 左闭右开、夏令时时区                                                                                                                                                                                                                                                                                     |
| `BillValidatorTest`            | 金额四舍五入与合法性、时间、备注长度、source/status 取值、分类与状态一致性、通知必须带 key、add/update 的 id 规则                                                                                                                                                                                                                                                  |
| `StatisticsCalculatorTest`     | 按日/周/月分桶、空桶补 0、桶起点早于 `range.start`、跨年、四舍五入、区间外数据忽略                                                                                                                                                                                                                                                                                 |
| `LedgerRepositoryBillTest`     | 增删改查、`externalKey` 去重、方向匹配、排序与左闭右开、归类幂等与归类时改金额/备注（超长回滚）、`summary`/`categoryAmount`/`trend`                                                                                                                                                                                                                                |
| `LedgerRepositoryCategoryTest` | 预设分类播种、名称校验（含 emoji 按码点计长）、重名与保留名、定向隔离、预设分类改名/换图标/删除、改名同步账单、删除退回待归类、Flow 自动推送、多码点 emoji 序列（家庭/旗帜/keycap/肤色）可保存、非 emoji 图标被拒                                                                                                                                                  |
| `EmojiIconTest`                | 图标判定：单个 emoji 与多码点序列通过、`★`/`A`/`汉`/`§` 被拒、多个 emoji 报数量、空白与控制字符清理、区块兜底放行新 emoji、超长 ZWJ 链被拒                                                                                                                                                                                                                         |
| `LedgerRepositoryIngestTest`   | 解析成功建 `pending` 账单、重复通知只建一次、10 分钟窗口、`needs_manual`/`ignored` 分支、补录关联、事件清理、`notification_events` 与账单同事务                                                                                                                                                                                                                    |
| `NotificationParserTest`       | 聊天消息不相关、微信/支付宝文案、标题里的金额、余额/额度/尾号干扰项、方向判定（转账、自动扣款、提现）、退款类忽略、多币种与千分位                                                                                                                                                                                                                                  |
| `NotificationScanLogTest`      | 自检只留最近 30 条、正文过长截断、各 `IngestResult` 分支的判定文案、处理失败也不丢记录                                                                                                                                                                                                                                                                             |
| `AutoRecordNoticeTest`         | 通知标题的方向/千分位金额/来源拼装、未知来源省略括号、原文首尾空白清理、空原文退化为待归类提示                                                                                                                                                                                                                                                                     |
| `AutoRecordSettingsTest`       | 默认值（含记账通知开关）、写入后立即可读、跨实例持久化、时间越界拒绝、监听对象开关、`lastRemindDate` 不污染配置                                                                                                                                                                                                                                                    |
| `ReminderPlanTest`             | 今天已过点则排到明天、严格大于当前毫秒、跨天/跨月、夏令时跳变、当日去重键、本地日期格式                                                                                                                                                                                                                                                                            |
| `MigrationTest`                | 用真实历史结构建库后交给 Room 打开：v1→v4、v2→v4、v3→v4 三条升级路径的结构校验、预设改名同步账单、预设图标回填、历史 schema 快照未被改写                                                                                                                                                                                                                           |
| `EditBillViewModelTest`        | 编辑页预填、保存保留 `source`/`externalKey`/`appSource`、切换方向清空并换分类、二次确认后才删除、账单不存在或待归类时不可编辑                                                                                                                                                                                                                                      |
| `MoneyInputTest`               | 金额输入过滤：只留数字与首个小数点、小数最多两位、整数最多九位、允许 `.` 开头/结尾、纯符号归一化为空串                                                                                                                                                                                                                                                             |
| `TextInputTest`                | 按 Unicode 码点截断/计长：emoji 与变体选择符只占 1 个字，中文与英文混排不越界                                                                                                                                                                                                                                                                                      |
| `NoticeGateTest`               | 「不再显示」标记默认关闭、写入后跨实例仍生效、写入不改变自动记账 / AI 的功能开关                                                                                                                                                                                                                                                                                   |
| `FormatTest`                   | 金额千分位与两位小数、负数符号位置、收支正负号、图表金额「万」缩写、折线图单点标签保留必要小数                                                                                                                                                                                                                                                                     |
| `FeatureNoticeTest`            | 弹窗文案：两个都缺时按固定顺序拼接、只缺一个时只提示该项、两个都开时无提示内容                                                                                                                                                                                                                                                                                     |
| `HomeViewModelTest`            | 删除账单后列表与今日/本月统计同步刷新、点击条目直接发出带账单 id 的编辑跳转                                                                                                                                                                                                                                                                                        |
| `BillSearchTest`               | 关键字匹配：分类/备注/金额（整数、小数、千分位、`¥`）/日期（多种常见写法）、忽略大小写、空关键字全部命中、无关关键字不命中                                                                                                                                                                                                                                         |
| `LedgerRepositorySearchTest`   | `searchBills` 的区间左闭右开、只返回 `confirmed`（pending 与区间外不出现）、时间倒序、空关键字等价 `billsBetween`、写入后结果自动刷新                                                                                                                                                                                                                              |
| `BillsViewModelTest`           | 输入关键字后列表变搜索结果且汇总同步、清空恢复按月列表、切换搜索范围改变区间、搜索态忽略日历选日、日历选中日期后新增记账默认时间取该日 00:00（未选日期时仍用当前时间）                                                                                                                                                                                             |
| `PendingViewModelTest`         | 删除只移除目标待归类条目并给出「已删除」提示、重复删除只写错误提示且列表不复现、提示按系统时间计算剩余可见时长（切走再回来不重播）                                                                                                                                                                                                                                 |
| `AboutMarkdownTest`            | 应用介绍解析：标题 / 段落 / 列表分块、`*` 列表与不带空格的 `#`、硬换行续行并入上一块、行内加粗拆分、内置说明解析成三个章节且不残留标记、使用说明QA 解析成两个章节                                                                                                                                                                                                  |
| `AiSettingsTest`               | 默认值（AI 关、漏记提醒开、启动页首页）、写入后立即可读、跨实例持久化、识图模型留空回退、未知启动页回退、`chatCompletionsUrl` 兼容尾斜杠、空白 `baseUrl` / `model` 回退、token 用量按轮累加、`lastMissedRemindDate` 不进入配置快照                                                                                                                                 |
| `SecretStoreTest`              | 保存后原样读回、落盘是密文、掩码只露前三位与后四位、过短 Key 整体隐藏、保存空白等价清除、解不开的密文按未配置处理                                                                                                                                                                                                                                                  |
| `SseParserTest`                | 文本增量、`[DONE]`、usage 帧、`tool_calls` 按 index 合并（含缺 id、name 拆片）、非法 JSON 不抛异常                                                                                                                                                                                                                                                                 |
| `ToolRegistryTest`             | 恰好 13 个工具且名称唯一、账单写工具都以 `propose_` 开头、每个工具的 schema 有类型与描述、`required` 都出现在 `properties` 里、trend 粒度是受限枚举、日期字段描述统一写 `YYYY-MM-DD`                                                                                                                                                                               |
| `ToolExecutorTest`             | 读工具查真实库、写工具只产出卡片不落库、分类/金额/备注/日期校验、`get_settings` 返回当前值、`propose_setting` 只出卡片且规范化设置值、错误转 tool 结果                                                                                                                                                                                                             |
| `ContextBuilderTest`           | system prompt 内容（含设置目录与跳转协议）、记忆与摘要注入、只保留最近 10 条、裁剪不切断工具往返、半截记录整段丢弃、截图只挂在最后一条用户消息上且纯文本不注入截图规则                                                                                                                                                                                             |
| `SettingsGuideTest`            | 设置目录覆盖四类入口、布尔/时间/枚举规范化、跳转标记解析与去重、卡片文案、DeepSeek 获取 Key 教程                                                                                                                                                                                                                                                                   |
| `AndroidSettingsGatewayTest`   | 写设置后快照立刻可读、影响提醒的键触发重排、未同意隐私拒绝开启、非法值与非可改项不落盘                                                                                                                                                                                                                                                                             |
| `ChatEngineTest`               | 纯文本完成、工具往返三段消息、工具报错回给模型、5 轮上限、流式失败、只有卡片时补提示                                                                                                                                                                                                                                                                               |
| `ChatMessageSerializationTest` | 无图时 `content` 仍是字符串、有图时变 `text` + `image_url` 数组、`tool_calls`/`tool_call_id` 形状不变、`ping` 仍是纯文本、截图 data URL 前缀                                                                                                                                                                                                                       |
| `ScreenshotDeleterTest`        | picker Uri 取媒体 id（含省略 authority 的形态）、普通 MediaStore Uri 不被误判、尾部非数字不解析、换算后指向 `content://media/external/images/media/{id}`、非 picker Uri 原样返回                                                                                                                                                                                   |
| `AiRepositoryTest`             | 发消息落库与标题、卡片确认落库（`source = ai`）、忽略、编辑后用新值、压缩归档、删除会话、开关/Key 缺失、`ensureSession` 复用最近会话、消息过少时不压缩、已确认卡片不可再改、空输入不写库、截图轮次用识图模型且图片不进历史、截图卡片确认落库、多笔交易各一张卡、识图模型留空回退、未开启时发送截图直接失败、卡片编辑新建分类后可确认落库、新建分类非法输入返回失败 |
| `HabitAnalyzerTest`            | 7 天门槛、70% 天数、日均 ≥1 条、收入与窗口外数据排除、排序                                                                                                                                                                                                                                                                                                         |
| `MissedRecordPlannerTest`      | 数据不足不提醒、今天已记不提醒、多候选取最强、pending 与收入不算已记                                                                                                                                                                                                                                                                                               |
| `MemoryStoreTest`              | 4KB 上限拒绝保存、空白拒绝、撤销恢复、清空、跨实例可见                                                                                                                                                                                                                                                                                                             |
| `CompressorTest`               | 摘要生成、空消息不调模型、失败透出原因、合并旧摘要、超长截断                                                                                                                                                                                                                                                                                                       |
| `ChatViewModelTest`            | 发送状态流转、卡片确认后账单出现、截图发送后落库文字消息并复位识别态、发送后记录待删除 Uri 且「保留」可清空、关闭询问开关后不再记录、图片读取失败提示、Key 缺失提示、新建会话切换、卡片编辑新建分类按传入方向保存                                                                                                                                                  |

测试策略：

- **纯逻辑**（`BillValidator`、`StatisticsCalculator`、`TimeRanges`）用普通 JUnit，不需要 Android 环境，毫秒级完成；
- **Room 相关**用 **Robolectric + 内存数据库**（`UconomyDatabase.buildInMemory`），在 JVM 上真跑 SQLite，不需要模拟器，也不需要 `connectedAndroidTest`；
- 每个用例独立建库、用完即关，互不污染；
- **迁移测试**走另一条路：先用真实 v1 建表语句建一个文件库（`user_version = 1`），再让 Room 用正式配置打开。Room 在执行完 `Migration` 后会调用 `onValidateSchema`，结构对不上就抛 `Migration didn't properly handle`——所以它验证的就是「真机升级会不会崩」，而不是照着改过的 JSON 判卷；
- 需要按「天」断言的用例（`TimeRangesTest`、`RepositoryTestBase` 及其子类）一律显式传入 `ZoneId.of("Asia/Shanghai")`，断言不随机器漂移；但仓库内部切天用的是 `ZoneId.systemDefault()`，因此整套测试仍需在 UTC+8（如 `Asia/Shanghai`）环境下运行，换到其它时区前先把系统时区设成 UTC+8。

---

## 10. 扩展指南

### 10.1 新增账单字段（例如"账户"）

1. `BillEntity` 加列 → `Bill` 加字段（带默认值以保持向后兼容）；
2. `Mappers.kt` 补字段映射；
3. `UconomyDatabase` 版本号 +1，写 `Migration`：

```kotlin
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        ensureColumn(db, "bills", "account", "`account` TEXT NOT NULL DEFAULT ''")
    }
}
```

4. 在 `build()` 里 `.addMigrations(MIGRATION_4_5)`，并把新导出的 schema JSON（如 `5.json`）提交——**不要动旧版本的 JSON**；
5. 在 `MigrationTest` 里加一条「从旧版本建库 → Room 打开」的用例，确认升级不崩。

### 10.2 新增统计函数

1. 在 `BillDao` 加聚合查询（只返回 `status = confirmed` 的数据，状态用参数传）；
2. 需要分桶/复杂计算就加一个纯函数到 `StatisticsCalculator`（便于单测）；
3. `LedgerRepository` 加一个 `suspend` 函数，金额用 `Money.roundToCents` 兜底。

### 10.3 扩展 AI 能力

AI 模块已实现，细节见[第 14 章](#14-ai-对话agent)。扩展时按位置改，不要绕开这些边界：

| 想改的东西                  | 改哪里                                                                                                                                                                                                                                                                                            |
| --------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 新增一个工具                | `data/ai/ToolRegistry.kt` 加 spec，`ToolExecutor` 加分支；写账 / 写设置的工具用 `propose_` 前缀并返回卡片；`write_memory` 例外，只写记忆                                                                                                                                                          |
| 调整写操作语义              | `ToolExecutor` 只产出 `PendingAction`，账单落库 / 设置写入统一在 `AiRepository.confirmAction`                                                                                                                                                                                                     |
| 调整上下文                  | `ContextBuilder`（system prompt、最近 10 条、摘要拼接）                                                                                                                                                                                                                                           |
| 调整漏记判定                | `HabitAnalyzer`（习惯阈值）+ `MissedRecordPlanner`（今天是否提醒）                                                                                                                                                                                                                                |
| 调整记忆                    | `MemoryStore`（4KB 上限、备份与撤销）                                                                                                                                                                                                                                                             |
| 调整模型协议                | `ChatProtocol` / `ChatClient`，只做 OpenAI 兼容，不要扩散到其它层                                                                                                                                                                                                                                 |
| 调整截图识别                | 体积/画质改 `ScreenshotEncoder`；识别要求改 `ContextBuilder` 里的截图段落；请求形状固定在 `ChatMessageSerializer`                                                                                                                                                                                 |
| 换识图模型 / 接新的视觉厂商 | `AiConfig.visionModel` + API 配置页的「识图模型」；仍走同一个 `baseUrl` 与 13 个工具                                                                                                                                                                                                              |
| 调整「删除原图」行为        | `ScreenshotDeleter`（Uri 换算、系统删除请求）+ `AiConfig.askDeleteScreenshot`（是否询问）+ `ChatViewModel.pendingDeleteUri`（询问与结果状态）                                                                                                                                                     |
| 新增设置项                  | 在对应的 `AiSettings` / `AutoRecordSettings` 与设置页加一行，事件走 `SettingsViewModel.onEvent`；若要允许 AI 代改，同时加入 `SettingsGuide.settings`（自动进入 `get_settings` / `propose_setting` 的 schema），并在 `SettingsGateway.apply` 写回；涉及闹钟的记得 `reminderScheduler.reschedule()` |
| 调整设置知识库              | 只改 `SettingsGuide.SETTINGS_KB` 与 `API_KEY_GUIDE`；system prompt、工具描述、确认卡片与跳转按钮都引用同一份常量                                                                                                                                                                                  |

**不要**让 AI 直接访问 Room，也不要新增绕过 `LedgerRepository` 的写入口——否则校验、去重与统计口径会分叉。

### 10.4 接入云同步

在 Repository 下方加 `RemoteDataSource`，保持 `LedgerRepository` 的公开签名不变：

```
UI → LedgerRepository → ┬→ BillDao（本地，SSOT）
                        └→ RemoteDataSource（同步）
```

### 10.5 新增或调整 UI 页面

沿用现有模式，不需要改数据层：

1. 在 `ui/<page>/` 建 `XxxScreen`（无状态）、`XxxViewModel`（`uiState` + 一次性 `effects`）、`XxxRoute`（`viewModel(factory = …)` + `collectAsStateWithLifecycle`）；
2. 在 `ui/navigation/UconomyApp.kt` 的 `NavHost` 中注册路由；需要抽屉入口就加到 `drawerDestinations`；
3. 页面只通过 `LedgerRepository` 读写，展示偏好（筛选、排序、视图模式）留在 ViewModel。

`Screen（无状态 Composable）` ← `ViewModel（StateFlow）` ← `Repository（Flow）` 的 UDF 链路已铺好，
Repository 的 `Flow` 会自动推送变化，**不需要**任何手动刷新回调。

### 10.6 新增/调整通知解析规则

只改 `data/repository/NotificationParser.kt`，不要碰监听服务：

1. 关键词集中在这个文件顶部的几个 `Regex`：`TRANSACTION_KEYWORDS`（是否与钱有关）、`IGNORED_KEYWORDS`（直接忽略）、
   `INCOME_KEYWORDS` / `EXPENSE_KEYWORDS` / `STRONG_INCOME_KEYWORDS`（方向）、`AMOUNT_WITH_SYMBOL` / `AMOUNT_WITH_YUAN`（金额）；
2. 新增金额写法就加一条正则，**必须有一个捕获组**返回数字（`extractAmount` 用 `groupValues[1]`）；
3. 干扰项（余额、额度、尾号…）加到 `AMOUNT_CONTEXT_EXCLUSIONS`；
4. 改完在 `NotificationParserTest` 补一条真实文案用例，再跑 `:app:testDebugUnitTest --tests "*NotificationParserTest"`。

### 10.7 调整提醒行为

| 想改的东西                        | 改哪里                                                  |
| --------------------------------- | ------------------------------------------------------- |
| 默认提醒时间、默认开关            | `AutoRecordConfig` 的默认值 + `readFromPrefs()`         |
| 触发时刻的计算（跨天/夏令时）     | `ReminderPlan.nextTriggerAt`                            |
| 同一天是否重复提醒                | `ReminderPlan.shouldNotifyToday`                        |
| 闹钟类型、精确闹钟降级            | `ReminderScheduler.reschedule`                          |
| 通知文案、图标、点击跳转目标      | `ReminderNotifier.notifyPendingCount`                   |
| 什么条件下发通知（计数/去重顺序） | `DailyReminderRunner.run`                               |
| 设置项改动后是否立刻重排          | `SettingsViewModel.onEvent`（监听对象与记账通知不重排） |

新增系统事件（如日期变更）要同时改三处：`AndroidManifest.xml` 的 `BootReceiver` intent-filter、`BootReceiver.onReceive` 的 `when`、以及说明文档。

### 10.8 支持更多通知来源应用

1. `NotificationParser` 加 `PACKAGE_XXX` 常量、`appSourceOf` 分支、`Bill.APP_SOURCE_XXX` 与 `Bill.APP_SOURCES`；
2. `AutoRecordConfig` 加 `watchXxx` 字段 + `watches()` 分支 + `AutoRecordSettings` 的 getter/setter；
3. `NotificationEventEntity` 的 `appSource` 注释与 `Mappers` 无需改动（按字符串透传）；
4. 设置页加一个开关项即可，其余流程（去重、待归类、提醒）自动复用。

### 10.9 调整分类图标（emoji）的判定

只改 `data/repository/EmojiIcon.kt`，UI 与 Repository 会一起生效：

| 想改的东西                  | 改哪里                                                            |
| --------------------------- | ----------------------------------------------------------------- |
| 哪些码点算 emoji            | `isEmojiCodePoint`（`UProperty.EMOJI` + `EMOJI_FALLBACK_BLOCKS`） |
| 序列里允许哪些连接/修饰字符 | `isSequenceGlue`（ZWJ、VS15/16、keycap 组合符、tag 字符）         |
| 单个图标的码点上限          | `EmojiIcon.MAX_CODE_POINTS`                                       |
| 用户看到的错误文案          | `EmojiIconResult.errorMessage()`                                  |

改完在 `EmojiIconTest` 补一条用例，再跑 `:app:testDebugUnitTest --tests "*EmojiIconTest"`。
注意：判定依赖 `android.icu`，普通 JVM 单测里没有该实现，因此该测试必须用 `@RunWith(RobolectricTestRunner::class)`。
放宽判定时记得同步 `LedgerRepositoryCategoryTest` 里「非 emoji 被拒」的用例，否则两处口径会打架。

### 10.10 调整搜索匹配规则

用户能搜到什么是 `BillSearch` 的职责，账单页 UI 与 Repository 共用这一份规则：

| 想改的东西                              | 改哪里                                                        |
| --------------------------------------- | ------------------------------------------------------------- |
| 哪些字段参与搜索                        | `BillSearch.haystacks`（分类、备注、金额、日期）              |
| 金额的可搜写法                          | `BillSearch.amountTexts`（`1234.50` / `1234.5` / `1,234.50`） |
| 日期的可搜写法                          | `BillSearch.dateTexts`（完整日期、年月、月日）                |
| 输入预处理（`¥`、千分位逗号、首尾空白） | `BillSearch.normalize`                                        |

改完在 `BillSearchTest` 补一条真实关键字用例；若动到区间/状态语义，再补 `LedgerRepositorySearchTest`，
最后跑 `:app:testDebugUnitTest --tests "*BillSearchTest" --tests "*LedgerRepositorySearchTest"`。

---

## 11. 常见问题

**Q：为什么不开 HTTP 接口 / 不做 Spring Boot？**
A：记账数据只在本机，不需要服务端。官方架构指南要求数据层直接向 UI 提供数据，多一层自建 HTTP 只会带来端口、序列化、并发和隐私成本。AI 是唯一的外联：客户端直连用户自选的模型服务商（OpenAI 兼容接口），不经过 Uconomy 的服务器——本项目也没有任何服务器。

**Q：`categoryAmount` 返回 `Map`，怎么保证顺序？**
A：方法签名按设计书是 `Map<String, Double>`，内部用 `LinkedHashMap` 构造（先按金额降序、同金额按分类名升序排序再放入），迭代顺序即契约顺序。

**Q：`billsBetween` 为什么不支持按金额排序？**
A：排序偏好属于 UI 展示逻辑（设计书 3.8）。后端只保证 `time` 倒序 + `id` 倒序这一稳定基准，UI 拿到列表后自行 `sortedBy`。

**Q：为什么金额用 `Double` 而不是 `BigDecimal`？**
A：设计书指定 `Double`（REAL 列）。所有写入口都会四舍五入到分，所有聚合结果也会再四舍五入一次，把浮点误差限制在分以下，不会影响展示与统计一致性。

**Q：数据库升级会不会丢数据？**
A：不会——没有使用 `fallbackToDestructiveMigration()`。升级必须写 `Migration`，schema JSON 已纳入版本控制便于对比。

**Q：这个仓库有 UI 吗？**
A：有。`MainActivity` 负责建立 Compose 内容树，并在从通知进入时把目标路由交给 `UconomyApp`、清掉本应用通知；页面全部在 `ui/` 下，通过 `container.ledgerRepository`
取数据层；数据层本身仍然可以在无 UI 的情况下单独测试。

**Q：测试为什么不用模拟器？**
A：Robolectric 在 JVM 上模拟 Android 运行时，Room 用的是真实 SQLite 实现，既快又能覆盖真实 SQL（包括唯一索引、事务、`GROUP BY`）。

**Q：为什么我付款后没有自动记账？**
A：先看「设置 → 自动记账 → 通知自检」有没有这条通知。如果有、且显示 `已存在`，是去重键命中（微信复用同一条通知，已修复）；显示 `无法识别` 则是通知文案没被解析，去「无法识别」页补录并把原文反馈。只有完全没有这条通知，才说明通知没到达。完整排查见 13.9。

**Q：为什么“待归类”和“无法识别”是两个页面？**
A：`待归类` 里是**已经确定的账单**（有金额、有方向，只差分类）；`无法识别` 里是**通知事件**（有交易特征但金额/方向不成立）。后者不能进 `bills`——账单要求 `amount > 0` 且方向必填，硬塞进去只能靠猜，会污染统计。两者数据源分别是 `pendingBills()` 和 `pendingEvents()`。

**Q：自动记账为什么需要“通知使用权”，能不能用 runtime 权限申请？**
A：系统没有提供这种 runtime 权限，只能在设置里手动勾选。代码只能检测（`NotificationAccess.isGranted`）并引导跳转（`NotificationAccess.settingsIntent`），且只能在打开设置页前跳「通知使用权总列表」，无法定位到本应用条目，所以文案要提示“找到 Uconomy 并打开”。

**Q：为什么关掉自动记账开关后还在监听通知？**
A：监听服务的组件一直留在系统里，开关关闭时 `AutoRecordConfig.watches()` 返回 false，`onNotificationPosted` 直接跳过。这样重新打开开关不需要用户再去系统设置里授权一次。

**Q：分类图标只能用面板里那 30 个吗？**
A：不是。`分类管理 → 图标`（或新增分类）的弹窗顶部有输入框，系统键盘的 emoji 面板、从聊天记录里粘贴的 emoji 都能直接用，判定规则见 [7.2](#72-分类规则)；下面那 30 个只是常用捷径。

**Q：为什么有的 emoji 提示“必须是一个 emoji”？**
A：判定看的是系统的 Unicode 属性表（`android.icu`），而这张表随系统版本冻结——Android 8 只认到 Emoji 9 左右。命中 `U+1F000–U+1FAFF`（图形/旗帜区）的码点已做兜底，2020 年后新增的 emoji 基本都存得进；剩下极少数落在其它区块的新符号（如 `⚧` U+26A7）在旧系统上仍会被拒，升级系统即可。另外 `A`、`汉`、`★` 这类本来就不是 emoji，被拒是预期行为；输入了多个 emoji 时提示的是“只能填一个图标”。

**Q：AI 会不会把我的账单上传？**
A：只有在你打开 AI 开关、同意隐私说明并配置了自己的 API Key 之后，对话内容与「最近一段对话 + 账单摘要」才会发送给你选择的模型服务商；账目本身仍只存在本机的 `uconomy.db`。关闭 AI 后入口隐藏、后台不跑、零网络请求。设置 → AI 里可以随时关闭、清除 Key。

**Q：AI 记错了怎么办？**
A：AI 写入账目前必须生成卡片，点「编辑」可以改金额、分类、时间、备注（分类网格末位「＋自定义」可当场新建分类），再点确认才真正落库；不想要就点「忽略」。删除卡片还会额外要求二次确认。已确认的卡片不能再改，需要去账单页编辑那条账单。

**Q：为什么 AI 说「已经记好了」但首页没有？**
A：正常情况下不应该出现——写账工具只会生成卡片，不会直接落库。如果模型这样回答，说明它在编造；展开回答下方的「查看工具调用」可以确认它到底调了什么。卡片确认后首页由 Room 的 Flow 自动刷新。

---

## 12. 前端页面（Compose UI）

入口 `MainActivity` → `UconomyApp`（`ModalNavigationDrawer` + `NavHost`），抽屉含首页 / 账单 / 待归类 / **AI 对话（AI 开启时）** / 设置 / 应用介绍 / 使用说明QA；
API 配置页与 AI 记忆页从「设置 → AI」进入。
每页遵循 `Route（收集事件）→ ViewModel（StateFlow + 一次性 Effect）→ Screen（无状态 Composable）`。

| 页面         | 路由                            | 关键交互                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| ------------ | ------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 首页         | `home`                          | 顶栏右上角 ＋ 进入新增记账（无悬浮按钮）、今日/本月收、支、结余卡片（上半今日、下半本月）、本月分类饼图（标题行右侧显示本月结余）、近 7 天支出趋势、点击饼图/折线图放大（折线图可切收入/支出、每个点显示金额）、搜索入口（点击跳账单页并自动聚焦搜索框）、全部/收入/支出筛选、按时间/金额排序、本月最近 20 条账单；点击账单直接进入编辑页                                                                                                                                                                                         |
| 账单         | `bills?focusSearch=`            | 顶栏右上角 ＋ 进入新增记账；月份切换与月度汇总、搜索栏（金额/日期/备注/分类，右侧可选本周/本月/本年，默认本月）、列表/日历双视图、日历支出圆点、点选日期筛选、列表按天分组并显示当日收支小计；搜索时列表平铺、汇总改为结果合计并隐藏月份与日历；点击账单直接进入编辑页                                                                                                                                                                                                                                                            |
| 待归类       | `pending`                       | 列出 `pending` 账单（🕓「未归类」、备注/时间、金额、通知来源应用），点「去分类」进归类页；每行右侧「删除」（红色）二次确认后 `delete(id)`，用于丢弃误读取的条目，成功后弹「已删除」提示（3 秒自动消失）；归类成功后弹带「撤销」的 Snackbar（`revertToPending`）；右上角「无法识别」进事件页                                                                                                                                                                                                                                        |
| 归类         | `classify?billId=`              | 按方向给出候选分类（含「＋自定义」，跳分类管理页新建后返回），可改金额与备注（备注预填通知原文），确定后 `confirmBill(id, category, amount, note)`；取消返回，不改数据                                                                                                                                                                                                                                                                                                                                                            |
| 无法识别     | `unrecognized`                  | 列出 `needs_manual` 事件；「补录」带原文/时间跳新增记账页，保存后 `linkEventToBill`；「忽略」需二次确认（`ignoreEvent`）                                                                                                                                                                                                                                                                                                                                                                                                          |
| 新增记账     | `add_bill?note=&time=&eventId=` | 支出/收入切换、分类网格（含「＋自定义」）、自定义分类回填、金额输入过滤、系统日期+时间选择、备注单行 ≤200 字；可带参预填（补录流程用）                                                                                                                                                                                                                                                                                                                                                                                            |
| 编辑记账     | `edit_bill?billId=`             | 从账单页列表/日历或首页「最近账单」点击条目直接进入：支出/收入切换（切换清空分类）、分类网格（含「＋自定义」）、金额、时间、备注；左下角「删除」二次确认、右下角「确定」；保存/删除后返回，列表由 Flow 自动刷新                                                                                                                                                                                                                                                                                                                   |
| 分类管理     | `categories?isIncome=`          | 支出/收入页签、预设分类标「预设分类 · 可编辑」、自定义分类标「自定义分类」，两类都可改名/换图标/删除；改图标弹窗 = 自定义输入框（可输入/粘贴任意 emoji，实时红字提示 +「常用图标」快捷网格，非法时禁用保存）；删除提示「账单将变为未归类」                                                                                                                                                                                                                                                                                        |
| 设置         | `settings`                      | 一级页只放三个入口（标题 + 说明 + ›，无分组标题）：自动记账、AI、分类管理；分类管理直接进分类页                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| 自动记账设置 | `settings/auto_record`          | 二级页（顶栏「自动记账」+ 返回）：总开关、通知使用权状态与跳转、通知自检、记账通知（含「支付后收不到通知？」的系统设置指引）、每日提醒开关与时间、监听微信/支付宝                                                                                                                                                                                                                                                                                                                                                                 |
| AI 设置      | `settings/ai`                   | 二级页（顶栏「AI」+ 返回）：总开关、启动时打开、漏记提醒、发送截图后询问删除、API 配置、AI 记忆、累计用量、隐私同意                                                                                                                                                                                                                                                                                                                                                                                                               |
| AI 对话      | `chat?prompt=`                  | 多会话（右侧抽屉，可新建/重命名/删除）、流式回答、工具调用链（可展开看参数与结果）、待确认卡片（编辑 / 确认 / 忽略 / 删除二次确认；编辑表单末位「＋自定义」可当场新建分类）、顶栏压缩与新会话；输入栏「截图」从相册选支付截图交给识图模型（多笔各出一张卡片，截图不入库），发送后询问是否删除原图；问「某个设置在哪里」时按设置目录回答，并在气泡下方给出对应设置页的跳转按钮，也可以生成「设置变更」卡片代改开关；未配置 API Key 时显示本地「如何获取 API Key」教程（DeepSeek 示例）；点击漏记通知进来会带一句预填提问并自动发送 |
| API 配置     | `ai_config`                     | `baseUrl` / `model` / `visionModel`（识图模型，可留空）/ `apiKey`（掩码显示）+ 四个厂商预设 + 测试连接 + 清除 + 「如何获取 API Key」教程                                                                                                                                                                                                                                                                                                                                                                                          |
| AI 记忆      | `ai_memory`                     | 查看 / 编辑 markdown、字节计数、超 4KB 拒绝保存、清空（二次确认）、撤销上次保存                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| 应用介绍     | `about`                         | 抽屉入口；把随包发布的说明文本（三个章节：基础功能 / 拓展功能 / 特色）按标题·段落·列表排版成长文，离线可读，不联网、不读数据库                                                                                                                                                                                                                                                                                                                                                                                                    |
| 使用说明QA   | `faq`                           | 抽屉入口；用与应用介绍相同的长文排版渲染常见问题（自动记账 / AI Agent 两节、共 4 组问与答，问答各成一段），离线可读，不联网、不读数据库                                                                                                                                                                                                                                                                                                                                                                                           |

约定：

- UI 不直接访问 Room；图标全部来自 `Category.emoji`：分类为空（待归类）显示 🕓 与「未归类」，分类存在但找不到图标时显示 ❓；
- 图标输入：`分类管理 → 新增分类 / 图标` 弹窗顶部是自定义输入框（系统键盘 emoji 面板、粘贴都可用），下方 30 项「常用图标」只是快捷方式；输入非法时框下红字说明原因（多枚 / 不是 emoji）并禁用保存，判定与 Repository 共用 `EmojiIcon`，不会出现两套规则；AI 卡片编辑里的「＋自定义」用的是同一个对话框（`CategoryCreateDialog`）；
- 图标渲染：只做 `Text(emoji)`，不打包 emoji 字体。Compose 1.4+ 已内建 emoji2（GMS 设备会自动补新字形），无 GMS 的老系统缺字形时显示豆腐块——数据不受影响，换一个图标即可；
- 账单页搜索：关键字为空时保持按月浏览（搜索框只聚焦、不改变列表）；有关键字时列表平铺（不按天分组，副标题带日期）、汇总改为结果合计、隐藏月份切换与日历；点击空白或键盘「搜索」键收起键盘；从首页搜索入口进入时左上角换成「返回首页」，避免键盘弹出后系统返回键只收键盘、用户以为回不去；
- 首页的搜索入口只是跳板：点击直接进入账单页并聚焦搜索框，输入与范围选择都在账单页完成，首页自身的状态不受影响；
- 截图记账：输入栏左侧「截图」走系统照片选择器（`PickVisualMedia`，不申请存储/相机权限），选完在 IO 线程压成长边 ≤1280 的 JPEG 再发给模型；图片只存在于本次请求，对话记录里只留一句「［截图记账］…」，所以重进会话看不到缩略图，也不需要清理临时文件；
- 删除原图：发送截图后（开关默认开）弹「删除这张截图？」，点「删除」走 `MediaStore.createDeleteRequest`——系统会再确认一次，应用始终没有相册写权限；Android 10 及以下没有该 API，只提示到相册手动删除；Uri 换算失败、系统拒绝、厂商 ROM 拦截都降级成同一句「无法自动删除」，同一次发送不会二次询问；
- 首页左上角汇总卡片上半为「今日」、下半为「本月」（自然月 1 日至月末），两半各含支出 / 收入 / 结余三行，每行都是文字在上、数字在下；
- 首页饼图与折线图整卡可点：点击弹出居中窗口（宽度 90%），右上角悬浮关闭按钮，点外部 / 返回键也能关闭；饼图沿用前 5 分类 + 其他，折线图可在弹窗内切换支出/收入，并给每个非零点标注金额（首页窄图标签上下交错、重叠时省略）；
- 首页分类饼图取可用区域最短边作直径并居中绘制圆环，卡片宽高比变化时仍保持正圆；
- 首页账单列表不按天分组（只取本月最近 20 条），按天分组与日小计只出现在账单页；
- 账单页与首页的条目都可点击进入「编辑记账」；编辑保存走 `update`，只覆盖分类/金额/时间/方向/备注，通知来源的 `source`/`externalKey`/`appSource` 原样保留（丢了 `externalKey` 会因校验失败而无法保存）；
- 金额只做展示格式化（`ui/common/Format.kt`），统计口径仍由 Repository 统一；
- 一次性提示用 Snackbar（页面级）或对话框内联错误（分类表单），状态保留在 ViewModel；
- Snackbar 提示统一用 `ui/common/TransientMessage`，全部页面（首页 / 账单 / 待归类 / 分类管理 / 无法识别 / 新增记账 / 编辑记账 / 归类）都已迁移：消息带**产生时刻**，页面显示前先消费状态，再按系统时间算剩余时长，最多 3 秒后自动关闭（`showTransientMessage`）。这样"提示显示中切到别的页面再切回来"不会重播——若在 `showSnackbar` 之后才清状态，切走时协程被取消、清状态那步没执行，消息就一直留在 UiState 里。唯一例外是待归类页「已归类到 X」那条带「撤销」按钮的 Snackbar：它需要等用户点按钮，仍走 `SnackbarDuration.Long`；
- 「功能未开启」提示只在冷启动组合时判定一次（取当时的开关快照）：两个功能都没开、或只开了一个时，弹窗正文按「自动记账」「AI对话功能」的固定顺序列出缺失项；「关闭」只隐藏本次，「不再显示」写入 `feature_notice` 后永久生效（无恢复入口，清除应用数据才会再来），「去设置」复用抽屉「设置」的 `navigateToTopLevel(Routes.SETTINGS)`；运行中改开关不会重复弹、从通知深链进来也不弹，可见性用 `rememberSaveable`，旋转屏幕或进程恢复后不会复活；文案拼接是纯函数（`missingFeatures` / `featureNoticeText`），因此不需要 ViewModel；
- 首页图表不缓存 `summary`/`categoryAmount`/`trend` 的结果：它们挂在当期账单 `Flow` 的 `collect` 里重算，新增/编辑/删除/改名后自动刷新；
- 账单的编辑与删除统一在编辑页完成：账单页/首页点击条目直接进入编辑页，删除只在编辑页左下角发起并二次确认，避免误触；
- 例外是「待归类」条目：它还没进统计、也没有可编辑的内容，误读取时直接在待归类页删掉更省事，所以每行有红色「删除」+ 二次确认（`PendingEvent.DeleteRequested` → `delete(id)`），删除后弹一条「已删除」提示（3 秒自动消失）；对应的 `notification_events` 记录不清理，同一条通知再次推送仍按已处理去重，不会复活成新条目；
- 单 Activity + Compose，屏幕方向固定为竖屏；
- 输入类页面（新增记账 / 编辑记账 / 归类）的键盘避让统一由 `Scaffold(contentWindowInsets = WindowInsets.safeDrawing)` 处理：`safeDrawing` 已包含 IME，Scaffold 会把它算进内容区底部内边距，页面里**不要**再叠 `imePadding()`（会重复计算键盘高度）；`MainActivity` 在 Manifest 中声明 `windowSoftInputMode="adjustResize"`，防止系统退化成 `adjustPan` 把整页上推，导致备注输入时页面过度上滑、键盘上方留出大片空白。

---

## 13. 自动记账（通知录入 → 待归类 → 每日提醒）

> 这一章是改功能、修 bug 的入口。**按工作流顺序**列出每个函数做什么、处在哪一步；先定位症状落在哪一段，再去改对应的文件。

### 13.1 功能范围

| 做                                                                             | 不做                                         |
| ------------------------------------------------------------------------------ | -------------------------------------------- |
| 监听微信/支付宝的支付类通知                                                    | 读取聊天内容、自动截屏、代替用户点击         |
| 解析出金额与收支方向，生成 `pending` 账单                                      | 解析不出时猜一个金额                         |
| 解析失败的通知进「无法识别」，可补录或忽略                                     | 自动给账单选分类（分类必须由用户选）         |
| 生成一笔待归类账单后发一条「已生成一笔自动记账」通知；到点提醒还有多少笔待归类 | 为「待归类」逐条推送提醒（一天只发一条汇总） |

> 这里的「不自动截屏」只约束**通知链路**：它只读系统通知的文本，不抓屏、不读聊天记录、不打开相册。
> 截图记账是完全独立的一条路，由用户主动在对话页从相册选一张图（见 [14.10](#1410-截图记账多模态)）；
> 应用不会自己扫描相册，也不会后台截屏或录屏。

通知链路的覆盖范围（实测）：

| 场景                          | 结果                                               |
| ----------------------------- | -------------------------------------------------- |
| 微信/支付宝在后台时支付、收款 | ✅ 有通知，正常记账                                 |
| 应用在前台支付                | ✅ 实测会弹通知（横幅、手表同步都能看到），正常记账 |
| 聊天消息、朋友圈、非支付页面  | ❌ 判定无关，不落库                                 |

涉及模块与职责：

| 层       | 文件                                                                                                                  | 职责                                                                                                            |
| -------- | --------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------- |
| 系统接口 | `notification/UconomyNotificationListenerService.kt`                                                                  | 接收系统通知回调，压平成 `IncomingNotification`，交给数据层；`Parsed` 后调度 1 秒延迟通知，被系统解绑时请求重绑 |
| 自检     | `notification/NotificationScanLog.kt`                                                                                 | 记录最近 30 条通知与判定结果（「设置 → 自动记账 → 通知自检」）                                                  |
| 解析     | `data/repository/NotificationParser.kt`                                                                               | 纯函数：文本 → `Parsed` / `NeedsManual` / `Ignored` / `NotRelevant`                                             |
| 入库     | `data/repository/LedgerRepository.kt`（`ingestNotification` 起）                                                      | 时间窗过滤、去重、事务内写事件 + 账单                                                                           |
| 设置     | `data/settings/AutoRecordSettings.kt`                                                                                 | 总开关、记账通知、提醒时间、监听对象、上次提醒日期                                                              |
| 提醒     | `notification/Reminder*.kt`、`DailyReminder*.kt`、`BootReceiver.kt`                                                   | 算时间、排闹钟、发通知、开机重排                                                                                |
| 记账通知 | `notification/AutoRecordNotifier.kt`、`notification/AutoRecordNotice.kt`、`notification/AutoRecordNotifyScheduler.kt` | 生成 `pending` 账单后延迟 1 秒逐笔发通知（高优先级渠道，标题含方向/金额/来源，正文为通知原文）                  |
| 界面     | `ui/pending`、`ui/classify`、`ui/unrecognized`、`ui/addbill`、`ui/settings`                                           | 归类、补录、开关                                                                                                |
| 依赖装配 | `di/AppContainer.kt`                                                                                                  | 上面这些类的唯一实例                                                                                            |

### 13.2 工作流 A：通知 → 待归类账单

```
[微信/支付宝发出支付通知]
        │  系统回调
        ▼
UconomyNotificationListenerService.onNotificationPosted(sbn)
        │  ① toIncoming()：包名白名单 → 压平 title/text/postedTime，非目标应用直接 return
        │  ② autoRecordSettings.current.watches(pkg) == false → return（总开关/监听对象）
        ▼  IO 协程
LedgerRepository.ingestNotification(incoming)
        │  ③ NotificationParser.parse(...) → 四选一
        │  ④ 10 分钟窗口：now - postedTime > 10min → Stale
        │  ⑤ 去重键（notificationKey|postTime）已存在且已有 billId → Duplicate（只刷新事件文本）
        ▼  withTransaction
        │  ⑥ upsertEvent(...) 写 notification_events
        │  ⑦ 仅 Parsed：add(Bill(status=pending, category="", externalKey=去重键))
        │  ⑧ purgeResolvedEvents(now)：清理 30 天前已处理事件
        ▼  事务提交，返回 IngestResult
        │  ⑨ 仅 Parsed：AutoRecordNotifyScheduler.schedule（1 秒后由闹钟发通知，发送前再判 notifyEnabled）
        ▼
bills(pending) → 待归类页 / 抽屉角标 / 每日提醒计数
```

各步骤对应的函数：

| 步骤 | 函数                                                                                                         | 说明 / 改这里会怎样                                                                                                                                                                                                                                             |
| ---- | ------------------------------------------------------------------------------------------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| ①    | `StatusBarNotification.toIncoming()`                                                                         | 私有扩展函数。`appSourceOf` 返回 null 的通知直接丢弃；正文从 `EXTRA_TEXT` / `EXTRA_BIG_TEXT` / `EXTRA_TEXT_LINES` 去重拼接（`buildText`）                                                                                                                       |
| ②    | `AutoRecordConfig.watches(packageName)`                                                                      | 总开关 + 单个应用开关的唯一判定点。**不要**在别处再判断一次                                                                                                                                                                                                     |
| ③    | `NotificationParser.parse(packageName, title, text)`                                                         | 先判相关性 → 再判忽略 → 再找金额 → 再判方向。任一环节失败都不会抛异常，只是换分支                                                                                                                                                                               |
| ③a   | `NotificationParser.extractAmount(text)`                                                                     | 按出现位置遍历候选金额，跳过前缀含「余额/额度/尾号」的；不做“取最后一个”的猜测                                                                                                                                                                                  |
| ③b   | `NotificationParser.detectDirection(text)`                                                                   | 调用前已把「微信支付」「支付宝」替换成空格，避免应用名里的“支付”被当成支出                                                                                                                                                                                      |
| ③c   | `NotificationParser.buildNote(text, title)`                                                                  | 正文优先、退化为标题，压缩空白并截断到 200 字                                                                                                                                                                                                                   |
| ④    | `LedgerRepository.STALE_NOTIFICATION_WINDOW_MILLIS`                                                          | 10 分钟。首次授权后系统会回放通知栏旧通知，靠这个常量挡住                                                                                                                                                                                                       |
| ⑤    | `IngestResult.Duplicate(billId)`                                                                             | 去重键 = `notificationKey\|postTime`：同一条通知原地更新（postTime 不变）仍是重复；微信复用同一通知 id 推送的**新交易**（postTime 变化）会正常记账                                                                                                              |
| ⑥    | `LedgerRepository.upsertEvent(...)`                                                                          | 按 `notificationKey` 插入或更新事件行，返回事件 id                                                                                                                                                                                                              |
| ⑦    | `LedgerRepository.add(bill)`                                                                                 | 复用普通账单写入：校验 + `externalKey` 唯一约束兜底去重                                                                                                                                                                                                         |
| ⑧    | `purgeResolvedEvents(now)`（私有）/ `LedgerRepository.purgeResolvedEventsBefore(cutoff)`                     | 只删 `parsed`/`ignored`，`needs_manual` 永久保留直到用户处理；保留窗口 30 天                                                                                                                                                                                    |
| ⑨    | `AutoRecordNotifyScheduler.schedule(billId)` → `AutoRecordNotifyReceiver` → `AutoRecordNotifier.notify(...)` | 账单提交后**延迟 1 秒**再由闹钟触发发送：避开微信/支付宝自身的支付通知，同时借闹钟唤醒提高后台投递成功率。只对 `Parsed` 调度；发送时重新读账单并检查 `notifyEnabled`（1 秒内被删/被关就不发）。标题由方向/金额/来源拼成，正文用 `bill.note`（清洗后的通知原文） |

返回值 `IngestResult` 由监听服务交给 `NotificationScanLog`（「设置 → 自动记账 → 通知自检」展示），仅在可调试包额外写 Logcat；它也是判断“到底发生了哪一步”的最快入口，排查时可以先在这里打日志。

### 13.3 工作流 B：待归类 → 归类

```
待归类页 pendingBills() ──点「去分类」──▶ classify?billId=N
        │                                   │
        │                     ClassifyViewModel.loadBill() → bill + 候选分类（备注预填 bill.note）
        │                                   │ 用户选分类 / 改金额与备注
        │                                   ▼
        │                    repository.confirmBill(id, category, amount, note)
        ▼                                   │
    回到待归类页 ◀── ClassifyEffect.Classified ──┘
        │  写入 nav 结果 → Snackbar「已归类到 X」+ 撤销
        ▼
repository.revertToPending(id)   ← 点撤销

待归类页 ──点「删除」（红色）──▶ AlertDialog「删除这条待归类记录？」
        │                                   │ 取消 → 什么都不做
        ▼                                   ▼ 确认
   PendingEvent.DeleteRequested(id) ──▶ repository.delete(id) ──▶ Snackbar「已删除」
```

| 函数                                                                   | 位置 / 作用                                                                                                                                                                                 |
| ---------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `LedgerRepository.pendingBills()`                                      | 列表数据源，只返回 `status = pending`，`time` 倒序                                                                                                                                          |
| `ClassifyViewModel.loadBill()`                                         | 读 `billById` + 按 `isIncome` 拉候选分类，备注用 `bill.note`（通知原文）预填；账单不存在或已不是 `pending` 时置 `missing = true`（页面提示已被处理），分类改名/删除时会自动清掉失效的选中项 |
| `ClassifyViewModel.confirm()`                                          | 校验金额文本 → 调 `confirmBill`（备注原样提交，用户没改就是通知原文）；失败写入 `errorMessage`（页面 Snackbar 提示），成功发 `Classified`                                                   |
| `LedgerRepository.confirmBill(id, category, amount, note)`             | `amount` / `note` 为 null 时沿用原值；备注超过 200 字抛 `InvalidArgument`；金额、备注与分类在同一事务内写入；只对 `pending` 生效（幂等）                                                    |
| `PendingEvent.Classified`                                              | 接收导航结果，弹带「撤销」的 Snackbar；`PendingEvent.UndoRequested` 转调 `revertToPending`                                                                                                  |
| `LedgerRepository.revertToPending(id)`                                 | 撤销：清空分类、状态退回 `pending`                                                                                                                                                          |
| `PendingEvent.DeleteRequested`                                         | 丢弃误读取的待归类条目：页面先弹二次确认（复用编辑页的删除确认样式），确认后转调 `delete`，成功写 `infoMessage = "已删除"`                                                                  |
| `LedgerRepository.delete(id)`                                          | 删除账单本身；`notification_events` 不动，同一通知再次推送仍走 `Duplicate`，不会重新生成条目                                                                                                |
| `UconomyApp` 中的 `CLASSIFIED_BILL_ID_KEY` / `CLASSIFIED_CATEGORY_KEY` | 分类页 → 待归类页的返回结果 key                                                                                                                                                             |

### 13.4 工作流 C：无法识别 → 补录 / 忽略

```
pendingEvents()  ──▶ UnrecognizedScreen
                        │ 「补录」→ add_bill?note=&time=&eventId=
                        │              AddBillViewModel(initialNote, initialTime, linkedEventId)
                        │              save() → add(bill) → linkEventIfNeeded(billId)
                        │                    └─ repository.linkEventToBill(eventId, billId)
                        │ 「忽略」→ 二次确认 → repository.ignoreEvent(eventId)
                        ▼
                事件从列表消失（outcome = ignored 或 parsed）
```

| 函数                                                        | 作用                                                                |
| ----------------------------------------------------------- | ------------------------------------------------------------------- |
| `LedgerRepository.pendingEvents()`                          | 只返回 `outcome = needs_manual`，`postedTime` 倒序                  |
| `UnrecognizedViewModel` 的 `IgnoreRequested`                | 转调 `ignoreEvent`；已关联账单的事件会被拒绝（`InvalidArgument`）   |
| `LedgerRepository.ignoreEvent(id)`                          | `needs_manual` → `ignored`，不生成账单                              |
| `AddBillViewModel(initialNote, initialTime, linkedEventId)` | 补录时预填通知原文与通知时间；`linkedEventId > 0` 才走关联          |
| `AddBillViewModel.linkEventIfNeeded(billId)`                | 账单保存成功后回填 `billId` 与 `outcome = parsed`，重复调用无副作用 |
| `LedgerRepository.linkEventToBill(eventId, billId)`         | 同上，数据层实现；事件不存在抛 `NotFound`                           |

> 补录走的是**普通新增记账**流程，所以校验、分类、统计口径全都复用，不存在第二套规则。

### 13.5 工作流 D：每日提醒

```
应用启动 / 开机 / 改时间 / 改时区 / 用户改设置
        │
        ▼
ReminderScheduler.reschedule()
        │  待归类提醒与 AI 漏记提醒都不需要 → cancel() 并 return
        │  ReminderPlan.nextTriggerAt(now, hour, minute) → 触发时刻
        ▼  setExactAndAllowWhileIdle（拿不到精确闹钟时降级 setAndAllowWhileIdle）
AlarmManager ──到点──▶ DailyReminderReceiver.onReceive
        │  goAsync() + 协程
        ▼
DailyReminderRunner.run(now)
        │  ① scheduler.reschedule(now)     ← 先排下一天，异常时链条不断
        │  ② 排 AI 漏记 Worker（runCatching，放在所有 return 之前，见 14.7）
        │  ③ 开关关闭 → return
        │  ④ pendingBills().first().size == 0 → notifier.cancel()，return
        │  ⑤ shouldNotifyToday(lastRemindDate, today) == false → return
        │  ⑥ notifier.notifyPendingCount(n) == true → settings.lastRemindDate = today
        ▼
通知「有 N 笔账单待归类」──点击──▶ MainActivity(EXTRA_START_ROUTE = pending)
                                      └─ UconomyApp 导航到待归类页
```

> 「记账通知」是另一条独立的通知：它在工作流 A 里逐笔发送（见 13.2 第 ⑨ 步），
> 与这里的每日汇总互不覆盖——渠道、id、开关都分开。设置页「自动记账 → 记账通知」控制前者，
> 「每日提醒」控制后者。

| 函数                                                        | 作用 / 在工作流中的位置                                                                                                                                                              |
| ----------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `ReminderScheduler.reschedule(now)`                         | 排下一次；待归类提醒（`enabled && remindEnabled`）与 AI 漏记提醒（构造时传入的 `extraReminderNeeded`）**都不需要**时才 `cancel()`——只开 AI 漏记也要保留闹钟                          |
| `ReminderScheduler.cancel()`                                | 取消同一个 `REQUEST_CODE` 的闹钟（固定 3001，重复排只会覆盖）                                                                                                                        |
| `ReminderPlan.nextTriggerAt(now, hour, minute, zone)`       | 纯函数，返回**严格大于** now 的下一个本地 hh:mm；今天已过点则排到明天                                                                                                                |
| `ReminderPlan.shouldNotifyToday(lastRemindDate, todayDate)` | 当天是否还需要提醒（防一天多次）                                                                                                                                                     |
| `ReminderPlan.localDateKey(millis, zone)`                   | 生成 `yyyy-MM-dd` 键，与 `shouldNotifyToday` 配套                                                                                                                                    |
| `DailyReminderReceiver.onReceive`                           | 广播落点，`goAsync()` + `finally { finish() }`；**不要**在这里加耗时逻辑                                                                                                             |
| `DailyReminderRunner.run(now)`                              | 唯一的编排点：重排 → 数账单 → 去重 → 发通知 → 记日期                                                                                                                                 |
| `ReminderNotifier.ensureChannel()`                          | 建渠道（`daily_reminder`），重复调用无副作用                                                                                                                                         |
| `ReminderNotifier.canPostNotifications()`                   | 13+ 用户关了通知时提前返回，避免“以为发了其实被系统丢了”                                                                                                                             |
| `ReminderNotifier.notifyPendingCount(count)`                | 发汇总通知，返回是否成功；失败时**不要**记 `lastRemindDate`                                                                                                                          |
| `AutoRecordNotifier.notify(billId, notice)`                 | 逐笔记账通知，渠道 `auto_record_v2`（`IMPORTANCE_HIGH`，后台也更可能立即投递），`notificationId = 10000 + billId % 100000`，不与每日提醒的 1001/1002 冲突；点击跳待归类              |
| `AutoRecordNotifyScheduler.schedule(billId)`                | 用 `AlarmManager` 在 1 秒后触发 `AutoRecordNotifyReceiver`：通知与微信支付通知错开，且闹钟会短暂唤醒应用，降低 ROM 暂缓后台通知的概率；拿不到精确闹钟时降级为 `setAndAllowWhileIdle` |
| `AutoRecordNotifyReceiver.onReceive`                        | 只带 `billId`，重新查库后再发；1 秒内账单被删或开关被关就不发，`goAsync()` + `finally { finish() }`                                                                                  |
| `AutoRecordNotifier.cancelAll()`                            | 从通知进入应用（`onCreate` / `onNewIntent`）时清掉本应用通知：`autoCancel` 在部分 ROM 上不可靠，且延迟通知可能在点击之后才发出                                                       |
| `UconomyNotificationListenerService.onListenerDisconnected` | 系统解绑监听后立刻 `requestRebind`：否则要等用户下次打开应用才恢复，表现为「支付后很久才记账」                                                                                       |
| `ReminderNotifier.cancel()`                                 | 待归类清零时撤掉通知栏里的旧提醒                                                                                                                                                     |
| `BootReceiver.onReceive`                                    | `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` / `TIME_SET` / `TIMEZONE_CHANGED` → `reschedule()`                                                                                          |
| `UconomyApplication.onCreate`                               | 冷启动补一次重排（部分 ROM 会拦截开机广播）                                                                                                                                          |
| `SettingsViewModel.onEvent`                                 | 自动记账总开关 / 每日提醒开关 / 提醒时间、AI 总开关 / 漏记提醒 / 隐私同意写完后立刻 `reschedule()`；监听对象与记账通知开关**不**重排                                                 |

### 13.6 状态与不变量（改动时必须保持）

| 不变量                                       | 位置                                     | 破坏后果                                                              |
| -------------------------------------------- | ---------------------------------------- | --------------------------------------------------------------------- |
| `status = pending` ⇒ `category = ""`         | `BillValidator`                          | 待归类页展示错乱、`confirmBill` 幂等失效                              |
| `source = notification` ⇒ `externalKey` 非空 | `BillValidator`                          | 同一条通知会重复建账单                                                |
| `externalKey` 全局唯一                       | `UNIQUE(externalKey)` 索引               | 并发重复推送产生两条账单                                              |
| 去重键（`notificationKey\|postTime`）唯一    | `UNIQUE(notificationKey)` 索引           | 同一条通知被重复插入；只用 key 会把微信复用通知 id 的新交易误判为重复 |
| 事件的 `billId` 非空 ⇒ `outcome = parsed`    | `linkEventToBill` / `ingestNotification` | 补录后事件仍留在「无法识别」                                          |
| 只有 `Parsed` 才写 `bills`                   | `ingestNotification`                     | 无金额账单进入统计                                                    |
| 记账通知只在 `Parsed` 且事务提交后调度       | `UconomyNotificationListenerService`     | 通知异常回滚账单；`Duplicate`/`needs_manual` 重复打扰                 |
| 全局只有一个提醒闹钟                         | `ReminderScheduler.REQUEST_CODE`         | 多个闹钟 → 一天多条提醒                                               |
| 统计只读 `confirmed`                         | `BillDao` 的查询                         | 未归类账单提前计入收支                                                |

### 13.7 排查手册（按症状定位）

| 症状                                 | 先看                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| ------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| 完全不记账                           | 通知使用权是否授予（设置页显示的「通知使用权」状态）→ `watches()` 的两个开关 → 监听服务日志 tag `UconomyNotification`                                                                                                                                                                                                                                                                                                                                                                                                                |
| 前台支付没记上                       | 看「设置 → 自动记账 → 通知自检」：①没有这条通知 → 通知没到达（检查通知使用权、应用是否被系统限制）；②`判定无关` → 文本没命中交易关键词；③`无法识别` → 文案解析失败，按自检里的原文补规则；④`已存在` → 去重命中，确认是否同一条通知被重复推送                                                                                                                                                                                                                                                                                         |
| 某些交易没记上                       | `NotificationParserTest` 里加这条真实文案跑一遍；多半是 `TRANSACTION_KEYWORDS` 没覆盖，或金额写法不匹配 `AMOUNT_WITH_SYMBOL`                                                                                                                                                                                                                                                                                                                                                                                                         |
| 金额记错                             | `extractAmount` 的 `AMOUNT_CONTEXT_EXCLUSIONS`（把“余额”之类当成了交易金额）                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| 收支方向反了                         | `detectDirection`：先看文案是否同时含收/支关键词，再看 `STRONG_INCOME_KEYWORDS`                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| 一笔交易出现两条账单                 | `externalKey` 是否为空（解析来源必须是 `notification`）、事件表 `notificationKey` 是否被系统换过                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| 「无法识别」里堆了很多               | 看事件 `title`/`text`，确认是解析能力不足（改正则）还是本来就该忽略（加 `IGNORED_KEYWORDS`）                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| 补录后仍显示在「无法识别」           | `AddBillViewModel.linkEventIfNeeded` 是否拿到 `linkedEventId`（路由参数 `eventId` 是否为 0）                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| 提醒不来                             | ①开关；②`canScheduleExactAlarms`（14+ 默认关闭会降级）；③通知权限 13+；④厂商后台限制；`adb shell dumpsys alarm` 搜 `com.uconomy`                                                                                                                                                                                                                                                                                                                                                                                                     |
| 一天收到多条提醒                     | `lastRemindDate` 是否写入成功、`shouldNotifyToday` 是否被绕过、是否有第二个闹钟                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| 记账了但没收到「已生成一笔自动记账」 | 通知固定延迟 1 秒，属预期；①设置 → 自动记账 → 记账通知 是否打开；②13+ 通知权限；③系统里「自动记账」渠道是否被关；④看「通知自检」这一步是否为 `已记账 bill#N`（`已存在`/`无法识别` 本来就不发）；⑤华为/荣耀、小米等 ROM 会延迟后台通知：账单时间仍是支付时间、通知却要打开应用才出现时，把应用设为允许自启动/后台运行、关闭电池优化（设置页「支付后收不到通知？」可直达应用详情页），应用本身已使用 `IMPORTANCE_HIGH` 渠道与闹钟唤醒提高后台投递概率；⑥从最近任务划掉应用或强停会暂停监听并清除闹钟，该笔通知可能丢失（账单不受影响） |
| 提醒点进去落到首页                   | `MainActivity.EXTRA_START_ROUTE` 是否传到 `UconomyApp.startRoute`；进程已存在时走的是 `onNewIntent`                                                                                                                                                                                                                                                                                                                                                                                                                                  |

### 13.8 手动验证

```powershell
# 授予通知使用权（免去手点系统设置）
adb shell cmd notification allow_listener com.uconomy/com.uconomy.notification.UconomyNotificationListenerService

# 通知链路的调试日志（只在可调试包输出）
adb logcat -s UconomyNotification:D

# 查看提醒闹钟是否排上（搜 com.uconomy）
adb shell dumpsys alarm | Select-String -Pattern "uconomy" -Context 2,2

# 查看逐笔记账通知是否发出（渠道 id = auto_record_v2）
adb shell dumpsys notification --noredact | Select-String -Pattern "auto_record_v2" -Context 0,2

# 查看 1 秒延迟通知的闹钟是否排上
adb shell dumpsys alarm | Select-String -Pattern "AutoRecordNotifyReceiver" -Context 1,1

# 进 doze 验证 setAndAllowWhileIdle 的降级行为
adb shell dumpsys deviceidle force-idle
adb shell dumpsys deviceidle unforce
```

开机广播受系统保护，无法用 `adb shell am broadcast` 伪造，需重启设备验证；应用更新（覆盖安装）等价于 `MY_PACKAGE_REPLACED`。

### 13.9 曾经漏记的原因（已修复并实测通过）

这一节记录一次真实排查的结论，避免后人重走。

**现象**：微信支付后没有生成账单；「设置 → 自动记账 → 通知自检」显示 `已支￥0.01 -> 已存在`。

**修复后实测**：同一条通知变为 `已支￥0.01 -> 已记账 bill#N`，账单出现在「待归类」。

**原因一：微信复用同一条通知，被误判为重复推送。**

微信的「微信支付」通知不是每笔新建一条，而是**更新同一条通知**：连续两笔支付的
`StatusBarNotification.key` 完全相同，只有正文和发布时间变化。
原先去重键只用 `key`，于是第二笔起全部返回 `IngestResult.Duplicate`，一笔都不记账。

修复：去重键改为 `notificationKey|postTime`。

```kotlin
val dedupeKey = "${incoming.notificationKey}|$postedTime"
```

同一通知原地更新时 `postTime` 不变 → 仍是重复；新交易 `postTime` 变化 → 正常记账。
事件表的 `notificationKey` 列存的就是这个去重键（列名不变，唯一索引继续生效）。

**原因二：真实文案是「已支￥0.01」，"已支"不含"支付/付款"。**

当时方向判定只认 `付款|支付|消费|扣款|支出|转出|已付`，这条会被判成「无法识别」。
修复：`EXPENSE_KEYWORDS` 增加 `已支`。

**曾经误判的说法**：早期认为「应用在前台时微信不发系统通知」。
实测推翻了它——前台支付确实会产生系统通知（通知栏横幅、手表同步都能看到）。
问题不在"有没有通知"，而在去重键与文案解析。

**当前仍存在的限制**：

- 通知必须真的产生（关闭通知权限会读不到；应用被系统停用也会）；
- 文案随微信版本变化，新写法需要往 `NotificationParser` 的词表/正则里补（自检能看到原文）；
- 超过 10 分钟才送达的通知会被 `STALE_NOTIFICATION_WINDOW_MILLIS` 丢弃。

**自查步骤**：支付后回「设置 → 自动记账 → 通知自检」看——

| 自检结果        | 含义                                               |
| --------------- | -------------------------------------------------- |
| `已记账 bill#N` | 正常，去「待归类」处理                             |
| `已存在`        | 去重命中：确认是不是同一笔被重复推送               |
| `无法识别`      | 文案解析不出来，去「无法识别」页补录，并把原文反馈 |
| `判定无关`      | 文本没有命中交易关键词                             |
| 没有这条通知    | 通知没到达（检查通知使用权、应用是否被系统限制）   |

---

## 14. AI 对话（Agent）

> 代码集中在 `data/ai/` 与 `ui/chat/`。AI 层**不碰 DAO**：读账走 `LedgerRepository` 的查询，
> 写账一律先出「待确认卡片」，用户点确认后才由 `AiRepository` 调 Repository 落库。

### 14.1 边界与开关

| 约束                                 | 落点                                                                                                      |
| ------------------------------------ | --------------------------------------------------------------------------------------------------------- |
| AI 只调 Repository / SettingsGateway | 读账写账经 `LedgerRepository`，设置读写经 `SettingsGateway`；两者都不碰 DAO                               |
| 写操作必须用户确认                   | `propose_*` 工具只产出 `PendingAction`（账单或设置），生效在 `AiRepository.confirmAction`                 |
| 关闭 AI = 零网络                     | 抽屉不显示「AI 对话」、`AiRepository.send` / `sendImage` 直接返回、后台不排 Worker                        |
| Key 不出设备                         | Android Keystore AES-256-GCM 加密后存 prefs；备份规则排除 `ai_settings.xml`                               |
| 模型协议单一                         | 只实现 OpenAI Chat Completions 兼容（SSE + `tools`），一套代码覆盖 DeepSeek / 通义 / 华为云 MaaS / Ollama |
| 截图只在本轮上传                     | 图片挂在最后一轮 user 消息的 `ChatMessage.imageDataUrl` 上，历史与 `ai_messages` 表都不保存图片           |
| 删除原图必须过系统确认               | `ScreenshotDeleter` 只发起 `MediaStore.createDeleteRequest`，删除动作由系统执行；应用不申请相册写权限     |

### 14.2 数据模型（数据库 v4）

**`ai_sessions`**：`id`、`title`、`summary`、`summaryUpToMessageId`、`createdAt`、`lastMessageAt`，索引 `(lastMessageAt)`。

**`ai_messages`**：`id`、`sessionId`、`role`（user / assistant / tool / system）、`content`、
`toolCallsJson`、`toolCallId`、`actionsJson`、`archived`、`createdAt`，索引 `(sessionId, createdAt)`。

- 工具调用与卡片都以 JSON 文本落库：它们跟着模型协议变化，数据层只负责原样存取；
- 所有消息查询**必须带 `sessionId`**，不提供「跨会话取最近 N 条」，避免多会话上下文串味；
- `MIGRATION_3_4` 只建两张新表，不改动既有三张表；`4.json` 已随版本提交。

### 14.3 一次对话的完整链路

```
ChatScreen ──send(text)──▶ ChatViewModel ──▶ AiRepository.send(sessionId, text)
  1. 校验：AI 开关 / API Key / 非空输入
  2. 取历史（插入前，避免同一条消息既进 history 又当 userInput）
  3. 插入 user 消息；会话首条消息时用其内容改标题
  4. 组装 WalletSnapshot（本月收支、本周支出、近 7 天 Top5、待归类数）与分类清单
  5. ChatEngine.run：最多 5 轮「请求 → 工具 → 再请求」
       ChatClient.stream（OkHttp + SSE，按 index 合并 tool_calls 增量）
       ToolExecutor.execute（读工具查库；写工具只产出卡片）
  6. 把 assistant / tool 消息与卡片一次性落库，累加 token 用量
  7. 发 ChatEvent.Done，UI 由 Room 的 Flow 自动刷新
```

`ContextBuilder` 负责拼请求：system（人格 + 当前时间 + 钱包快照 + 分类 + 设置目录 + 记忆 + 摘要 + 规则）、
最近 10 条历史、本轮输入。两个必须处理的边界：

1. 裁剪窗口不能把 assistant 的 `tool_calls` 与对应 `tool` 结果切开（否则服务端 400）；
2. 进程被杀留下的「只有 tool_calls 没有结果」半截记录，整段丢弃。

设置问答与代改也走同一条链路：system prompt 额外带 `SettingsGuide.SETTINGS_KB`；模型先调 `get_settings`，再用 `propose_setting` 产出 `type=setting` 卡片；用户确认后由 `AiRepository` 调 `SettingsGateway.apply`，不经过 DAO（见 [14.11](#1411-设置问答设置代改与按项跳转)）。

截图记账走的是同一条链路：`ChatScreen`（相册）→ `ScreenshotEncoder` → `AiRepository.sendImage` → 上面的第 2–7 步，
只是本轮模型换成 `effectiveVisionModel`，user 消息多带一个图片；细节见 [14.10](#1410-截图记账多模态)。

### 14.4 工具清单（13 个）

| 工具                  | 类型 | 说明                                                                  |
| --------------------- | ---- | --------------------------------------------------------------------- |
| `list_bills`          | 读   | 按日期区间查明细，最多 50 条，超出提示缩小范围                        |
| `summarize`           | 读   | 区间收入 / 支出 / 结余                                                |
| `category_breakdown`  | 读   | 分类金额降序 + 占比                                                   |
| `trend`               | 读   | 按日 / 周 / 月分桶的收支趋势                                          |
| `search_bills`        | 读   | 关键字搜备注 / 分类 / 金额 / 日期                                     |
| `list_categories`     | 读   | 现有分类与图标（防止模型自造分类）                                    |
| `spending_habits`     | 读   | 系统算出的消费习惯（≥7 天数据、≥70% 天数、日均≥1 条）                 |
| `get_settings`        | 读   | 当前设置值（含 Key 是否已配置、模型名）与可修改项清单                 |
| `propose_setting`     | 写   | 生成设置变更卡片；值先规范化校验，用户确认后才落盘                    |
| `propose_add_bill`    | 写   | 生成新增卡片；校验金额、分类、备注，日期默认今天 / 历史日期 12:00     |
| `propose_update_bill` | 写   | 生成修改卡片；只能改金额 / 分类 / 时间 / 备注，不能改收支方向         |
| `propose_delete_bill` | 写   | 生成删除卡片，必须二次确认                                            |
| `write_memory`        | 记忆 | 直接写 `ai_memory/profile.md`（4KB 上限），并注入下一轮 system prompt |

涉及账目与设置的写工具全部以 `propose_` 开头（`propose_add_bill` / `propose_update_bill` / `propose_delete_bill` / `propose_setting`）——它提醒模型「这不是立即生效，只是准备了一张卡片」；`write_memory` 是唯一例外，它只写记忆、不碰账目与设置，因此可以直接生效。账单写工具的前缀由测试检查。

### 14.5 待确认卡片

状态机：`pending → confirmed / dismissed`，随 assistant 消息一起持久化，杀掉进程再回来仍可确认。

- 四种卡片：新增 / 修改（`secondaryContainer`）、删除（`errorContainer`，必须二次确认）、设置变更（`tertiaryContainer`，只改一个开关 / 选项 / 时间，没有编辑）；
- 点「编辑」打开 BottomSheet，可一次改完金额、分类、时间、备注；原分类已被删时会提示重选而不是静默保留（仅新增 / 修改卡片提供编辑）；
- 设置卡片只有「忽略 / 确认修改」，确认后显示「已应用」；同一条回答同时给出设置跳转按钮和设置卡片时，两者之间显示「或」；
- 分类网格列出**全部**预设与自定义分类（`AiRepository.categories` 直接复用记账域口径）；末位「＋自定义」可在表单内新建分类——名称 1–10 字 + emoji 面板/自定义输入，与分类管理页共用 `CategoryCreateDialog` 与 `EmojiIcon` 校验，创建成功后自动选中、网格滚动到新项、BottomSheet 不关闭，已填的金额/时间/备注不丢；
- 新建分类走 `ChatViewModel.createCategory → AiRepository.addCategory → LedgerRepository.addCategory`，方向固定为卡片自身的收支方向；重名/超长/图标非法等可预期错误以 `Result.failure` 原样显示在对话框内，不会落半条数据；
- 编辑器只改「值」，不改「语义」：收支方向、卡片类型、目标账单 id 都固定，避免把支出改成收入；
- 确认失败（分类被删、账单不存在）时保持 `pending` 并提示原因，用户可改后重试；
- 已确认的账单卡片显示「已记账」、设置卡片显示「已应用」，均不可再点；重复确认不会重复写账或重复改设置。

### 14.6 工具调用链展示

每条带 `tool_calls` 的 assistant 消息下方有「查看工具调用（N）」，展开能看到工具名、原始参数与
返回结果；出错的工具用错误色标出。这既是调试入口，也是参赛演示时证明「数字来自本地账本」的证据。

### 14.7 记忆与压缩

**记忆**（`ai_memory/profile.md`）：

- 只存代码算不出来的信息（预算、房租、偏好）；消费习惯由 `spending_habits` 实时算，不写进记忆；
- 设置 → AI → AI 记忆可直接编辑，4KB 上限，超限拒绝保存而不是静默截断；
- AI 通过 `write_memory` 覆盖写入，每次覆盖前留备份，页面提供「撤销上次保存」；
- 每轮对话把记忆全文注入 system prompt，所以它必须短而准。

**手动压缩**（对话页顶栏刷新图标）：

- 保留最近 10 条原文，更早的消息交给模型总结成摘要；
- 摘要显示在消息列表顶部，默认三行、可展开；
- 压缩边界不会落在工具往返中间——`assistant(tool_calls)` 与其 `tool` 结果永远同进同出；
- 压缩会调用一次模型，因此先弹确认并提示费用。

**漏记提醒**（`notification/AiMissedRecordWorker`）：

- 与待归类提醒共用同一触发时刻（默认 20:00）：`DailyReminderRunner` 重排完下一天后**立刻** enqueue 一次性 Worker（用 `runCatching` 包住，且放在所有 `return` 之前，所以关掉待归类提醒、今天没有待归类账单都不会漏掉 AI 这一路），之后才统计待归类并决定是否发确定性通知；
- Worker 内再查一次「AI 开关 / 漏记开关 / 隐私同意 / 已配 Key / 今日是否已提醒」，任一不满足直接退出；
- 本地 `HabitAnalyzer` + `MissedRecordPlanner` 判定「该不该提醒、提醒哪个分类」，命中才调模型写一句措辞；
- 模型超时（20 秒）或报错时用本地模板「今天好像还没记「餐饮」，是漏记了吗？」，不会因网络问题漏提醒；
- 通知点击进入 AI 会话并预填提问，用户点一下就能核对。

### 14.8 设置项

| 设置项                   | 行为                                                                                                                                                                           |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| AI 功能                  | 关闭后隐藏抽屉入口、停止一切网络；Key / 会话 / 记忆保留                                                                                                                        |
| 启动时打开               | 首页 / AI 对话；关闭 AI 时自动回退首页                                                                                                                                         |
| 漏记提醒                 | 开关 +「每天最多 1 次调用」说明；与待归类提醒共用触发时刻（默认 20:00）                                                                                                        |
| 发送截图后询问删除       | 默认开；发送后立刻问「要不要删除原图」，删除仍要过系统确认（Android 11+）                                                                                                      |
| API 配置                 | `baseUrl` / `model` / `visionModel` / `apiKey` + 四个厂商预设 + 测试连接 + 清除                                                                                                |
| 识图模型（API 配置页内） | 只用于截图识别（如 `qwen-vl-plus`、`gpt-4o`）；留空复用对话模型                                                                                                                |
| AI 记忆                  | 查看 / 编辑 / 清空 / 撤销 `ai_memory/profile.md`                                                                                                                               |
| 累计用量                 | 只读展示输入/输出 token（仅本机统计）                                                                                                                                          |
| 隐私同意                 | 首次开启时弹一次；未同意不联网                                                                                                                                                 |
| AI 代改设置              | AI 可对 10 个开关 / 选项 / 时间生成「设置变更」卡片，确认后立即生效；API Key、通知使用权、隐私同意、分类管理只能引导，不能代改（见 [14.11](#1411-设置问答设置代改与按项跳转)） |

### 14.9 已知边界

- 卡片编辑器不提供收支方向切换与删除目标变更：方向错了请忽略卡片重新描述；
- 设置卡片不支持编辑：只改一个键，确认后立即生效；改错了重新描述，或到设置页手动修改；
- AI 只能代改 `SettingsGuide.settings` 列出的 10 项；API Key、通知使用权、隐私同意与分类管理必须由用户自己操作；
- 不做离线演示兜底，现场演示完全依赖模型服务；
- 漏记提醒的「今天是否漏记」由本地规则判定，模型只负责措辞；若模型不可用会用模板文案，不会因为网络问题漏提醒；
- 截图记账依赖模型支持视觉：用 `deepseek-chat` 这类纯文本模型时不会自动降级成本地 OCR，请求会失败并提示去配置页填写识图模型（见 [14.10](#1410-截图记账多模态)）。

### 14.10 截图记账（多模态）

输入栏左侧「截图」→ 系统照片选择器（`PickVisualMedia`，不需要存储 / 相机权限）→ 压缩 → 交回同一条对话链路。

```
ChatScreen（相册）──▶ ScreenshotEncoder（长边≤1280 / JPEG 75 / base64）
        │
        ▼
AiRepository.sendImage ──▶ runTurn（与文字消息完全同一条路）
  1. 校验 AI 开关 / API Key
  2. 落库的 user 消息只有一句「［截图记账］识别截图里的交易」
  3. ContextRequest.imageDataUrl 把图片挂在本轮最后一条 user 消息上
  4. 本轮模型换成 effectiveVisionModel（留空回退对话模型）
  5. 模型逐笔调用 propose_add_bill → 卡片照旧落到 assistant 消息上，确认后才写账
```

四个必须保持的边界：

1. **图片只活在本轮**：只有本轮 user 消息带 `imageDataUrl`，历史消息永远是文字。否则每轮都会把几百 KB 的 base64 重发一遍（又贵又慢），压缩逻辑在 `ScreenshotEncoder`；
2. **协议形状不变**：`ChatMessage` 用自定义序列化，没图时仍是 `"content": "文本"`，`tool_calls` / `tool_call_id` 一个字段都不多不少——形状一变服务端直接 400；
3. **多笔 = 多卡**：一轮可以产出多张卡片（聚合逻辑本来就支持），识别到几笔就出几张，用户逐张确认；
4. **不新增工具**：「写账先出卡片」的边界原样保留，识别结果只是 `propose_add_bill` 的另一个输入来源。

**删除原图（可选）**

发送截图的同时弹 `AlertDialog`「删除这张截图？」，点「删除」后：

1. `ScreenshotDeleter.pickerMediaId` 从 Photo Picker 的 `content://media/picker/...` 里取出媒体 id；
2. 换回真正的 `content://media/external/images/media/{id}`，交给 `MediaStore.createDeleteRequest`；
3. 系统弹出自己的确认框，用户同意才删除；回调里提示「已删除 / 已保留」。

三个必须接受的限制：

- 应用**不能**静默删除相册里的图片，删除动作永远由系统执行，应用不申请相册写权限；
- 只有 Android 11+ 有这条 API，26–29 只提示「到相册手动删除」；
- 换算失败 / `SecurityException` / 厂商 ROM 拦截一律降级成「无法自动删除」，不重试、同一次发送也不会二次询问。

开关在「设置 → AI → 发送截图后询问删除」，默认开；关掉后 `pendingDeleteUri` 根本不会被设置，模型识别照常进行。

失败处理：请求含图片且模型返回 400/422 时，`OpenAiChatClient` 会明确提示「当前模型可能不支持图片输入，请填写识图模型」，避免用户误以为是网络问题。

### 14.11 设置问答、设置代改与按项跳转

**知识库（单一来源）**：`data/ai/SettingsGuide.kt` 的 `SETTINGS_KB` 写清四个入口——自动记账、AI、分类管理、应用介绍 / 使用说明QA——的路径、作用与系统权限边界，`ContextBuilder` 每轮把它拼进 system prompt；`API_KEY_GUIDE` 是没有 Key 时的本地教程（以 DeepSeek 为例：官网注册与实名、创建 Key、粘贴并测试连接）。

**代改边界**：

- 可改 10 项：`ai_enabled`、`ai_start_page`、`ai_missed_reminder`、`ai_ask_delete_screenshot`、`auto_record_enabled`、`auto_record_notify`、`auto_record_remind`、`auto_record_remind_time`、`watch_wechat`、`watch_alipay`；
- 只能引导：API Key、通知使用权、隐私同意、分类的新增 / 改名 / 图标；
- 流程与写账一致：`get_settings` 查当前值 → `propose_setting` 出一张 `type = setting` 的卡片 → 用户点「确认修改」→ `AiRepository.applyAction` 调 `SettingsGateway.apply`；影响提醒的键（AI 总开关、漏记提醒、自动记账总开关、每日提醒、提醒时间）写完立刻 `reminderScheduler.reschedule()`，与设置页行为一致；
- 值先规范化：布尔接受 `true/false`、`开启/关闭`、`on/off`、`1/0` 等写法，时间统一成 `HH:mm`，非法值直接作为工具错误回给模型；目标值与当前值相同则不出卡片；
- 设置卡片没有「编辑」：改错了直接忽略再描述一次，避免把账单编辑器套到开关上。

**按项跳转**：模型回答设置问题时，在正文末尾单独一行输出 `[[设置页:ai_config]]`；`SettingsGuide.parseJumps` 负责去掉标记并提取合法目标，`ChatScreen` 渲染成「去…页手动修改 / 填写 / 查看」按钮，`UconomyApp` 映射到现有路由（设置 / 自动记账 / AI / API 配置 / AI 记忆 / 分类管理 / 应用介绍 / FAQ）。同一条消息同时有跳转按钮和设置卡片时，两者之间显示「或」；标记写错不会漏到界面上。

**没有 Key 时**：`ChatScreen` 的 `SetupHint` 在 `hasApiKey = false` 时提供「如何获取 API Key」展开区，`AiConfigScreen` 也有同一个入口；教程随包发布，不依赖网络和模型。

---

## 附：设计书契约对照

| 设计书条目                                                     | 实现位置                                                                |
| -------------------------------------------------------------- | ----------------------------------------------------------------------- |
| 3.1.1 Bill                                                     | `data/model/Bill.kt`                                                    |
| 3.1.2 Category                                                 | `data/model/Category.kt`                                                |
| 3.1.3 Summary / Point / Range                                  | `data/model/{Summary,Point,Range}.kt`                                   |
| 3.2 weekOf / monthOf / yearOf / pastDays                       | `data/model/TimeRanges.kt`                                              |
| 3.3 add / update / delete                                      | `LedgerRepository`                                                      |
| 3.4 billsBetween / billsOfDay / pendingBills / billById        | `LedgerRepository` + `BillDao`                                          |
| 3.5 confirmBill                                                | `LedgerRepository`                                                      |
| 3.6 categories / addCategory / renameCategory / deleteCategory | `LedgerRepository` + `CategoryDao`                                      |
| 3.7 summary / categoryAmount / trend / Granularity             | `LedgerRepository` + `StatisticsCalculator`                             |
| 3.8 职责边界                                                   | 后端不格式化、不弹窗、不保存展示状态                                    |
| 通知自动记账（非设计书条目）                                   | `notification/` + `LedgerRepository.ingestNotification` + 第 13 章      |
| 关键字搜索（非设计书条目）                                     | `LedgerRepository.searchBills` + `BillSearch`（见 5.3 / 10.10 / 12 章） |


