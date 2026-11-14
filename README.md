# Uconomy · 记账 App（Compose 前端 + Room 后端）

> 本仓库是一个**纯本地**记账 App：`data/` 是数据层（Room + Repository + Flow），`ui/` 是 Compose 前端。
> 严格遵循 Android 官方 [应用架构指南](https://developer.android.google.cn/topic/architecture?hl=zh-cn)：
> UI 只调用 Repository 的公开函数，不直接碰数据库。
>
> 当前进度：《5. 项目执行安排》第一至四阶段已完成——传统记账 6 个 MVP 页面、通知自动记账（包括“无法识别”和“待归类”两条流程）、每日归类提醒。
> 统计页仍是占位页面；AI 模块（第四章）接口未定义，因此未实现。
>
> **要改自动记账 / 提醒相关代码，直接看 [第 13 章](#13-自动记账通知录入--待归类--每日提醒)**: 那里按调用顺序列了每个函数的作用与它在工作流中的位置。
> **前台支付漏记已修复**（微信复用通知 id + 「已支」简写两个原因），修复过程与定位方法见 [13.10](#1310-曾经漏记的原因已修复并实测通过)。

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

---

## 1. 这个项目是什么

一个**纯本地**的记账 App，没有 HTTP 服务、没有服务器、不上传任何数据：

| 能力             | 说明                                                     |
| ---------------- | -------------------------------------------------------- |
| 账单增删改查     | 金额、分类、时间、收支方向、备注、来源、状态             |
| 通知自动录入去重 | `externalKey` 全局唯一，重复推送只保留一条               |
| 待归类流程       | 通知录入 → `pending` → 用户归类 → `confirmed` → 参与统计 |
| 分类管理         | 预设与自定义分类一视同仁，均可改名/换图标/删除，变更自动同步账单 |
| 区间查询         | 周 / 月 / 年 / 任意区间 / 某一天，全部 `Flow` 自动刷新   |
| 统计             | 收支合计与结余、饼图分类占比、折线图趋势（自动补齐空桶） |
| 通知自动记账     | 读取微信/支付宝支付通知 → 生成「待归类」账单（含前台支付）；解析不出金额的落「无法识别」 |
| 前台支付识别     | （实验）用无障碍服务读取支付结果页；实测微信不暴露页面文本，多数场景读不到，见 13.10 |
| 每日归类提醒     | 到点若有待归类账单则发一条汇总通知，点击直达待归类页     |

**设计原则**：同一份数据 + 同一组参数 = 确定的结果；后端不格式化金额、不弹提示、不保存展示状态（排序偏好、图表类型都由 UI 决定）。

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

自动记账在两处接入，方向仍然向下：

```
系统通知 ──▶ notification/UconomyNotificationListenerService ──▶ LedgerRepository.ingestNotification ──▶ DAO
无障碍事件 ──▶ accessibility/PayPageAccessibilityService ──▶ PayPageParser ──▶ LedgerRepository.add
AlarmManager ──▶ notification/DailyReminderReceiver ──▶ DailyReminderRunner ──▶ LedgerRepository.pendingBills()
```

即：Android 组件层（`notification/`、`accessibility/`）只负责“拿事件、派发、排闹钟”，业务判断全部落在 Repository 与纯函数（`NotificationParser`、`PayPageParser`、`ReminderPlan`）。详见[第 13 章](#13-自动记账通知录入--待归类--每日提醒)。

### 3.2 为什么没有 HTTP / 后端服务

Architecture 文档要求数据层作为「唯一可信数据源（SSOT）」暴露给 UI。记账数据只属于本机用户，没有多端同步需求（设计书未要求联网），因此：

- **没有** REST API、没有服务器、没有鉴权——数据不出设备，天然满足隐私要求；
- Repository 的公开函数就是"接口契约"，签名与设计书第 3 章一致。**唯一的结构性扩展**是分类图标 `emoji`（`Category.emoji`、`addCategory` / `updateCategoryEmoji`）：设计书 3.1.2 的分类模型没有图标字段，这是为列表与分类选择器显示而加的，随数据库 v3 引入，其余签名未变；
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
├── MainActivity.kt                  # 唯一 Activity：只负责建立 Compose 内容树
├── di/
│   └── AppContainer.kt              # 手工 DI：Database → Repository 单例（懒加载）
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
    │   └── UconomyException.kt      # InvalidArgument / NotFound / PresetLocked
    ├── local/                       # Room 层
    │   ├── entity/BillEntity.kt
    │   ├── entity/CategoryEntity.kt
    │   ├── entity/NotificationEventEntity.kt
    │   ├── entity/Projections.kt    # 统计查询的行投影
    │   ├── dao/BillDao.kt
    │   ├── dao/CategoryDao.kt
    │   ├── dao/NotificationEventDao.kt
    │   ├── Mappers.kt               # Entity ↔ 领域模型
    │   ├── PresetCategories.kt      # 预设分类清单
    │   └── UconomyDatabase.kt       # @Database(version = 3) + 迁移 + 首次建库播种
    ├── settings/
    │   └── AutoRecordSettings.kt    # 自动记账设置（SharedPreferences + StateFlow）
    └── repository/
        ├── LedgerRepository.kt      # ★ 对外唯一入口（含 ingestNotification）
        ├── NotificationParser.kt    # 通知文本 → 金额/方向（纯函数）
        ├── BillValidator.kt         # 账单校验（纯函数）
        └── StatisticsCalculator.kt  # 趋势分桶（纯函数）
├── notification/                    # 通知监听与每日提醒（Android 组件层）
│   ├── UconomyNotificationListenerService.kt  # 监听服务 + NotificationAccess 权限检测
│   ├── ReminderPlan.kt             # 下次触发时刻/当日去重（纯函数）
│   ├── ReminderScheduler.kt        # AlarmManager 排闹钟
│   ├── ReminderNotifier.kt         # 通知渠道与汇总通知
│   ├── DailyReminderRunner.kt      # 到点编排：重排 → 数账单 → 发通知
│   ├── DailyReminderReceiver.kt    # 闹钟广播落点
│   └── BootReceiver.kt             # 开机/更新/改时间/改时区后重排
├── accessibility/                   # 读屏链路（前台支付）
│   ├── PayPageAccessibilityService.kt  # 无障碍服务 + AccessibilityAccess 权限检测
│   ├── PayPageParser.kt            # 窗口文本 → 支付结果（纯函数）
│   └── PayScanLog.kt               # 自检记录（设置页「读屏自检」的数据源）
└── ui/                              # Compose 前端（每页 = Screen + ViewModel + Route）
    ├── theme/                       # Material 3 配色与主题
    ├── common/                      # 格式化、MoneyInput、BillRow、DaySectionHeader、分类选择器、饼图/折线图
    ├── navigation/UconomyApp.kt     # 抽屉 + NavHost，集中管理全部路由
    ├── home/                        # 首页：今日/本月汇总、本月分类饼图、7 日趋势、最近账单（筛选/排序）
    ├── bills/                       # 账单：按月切换，列表 / 日历双视图
    ├── pending/                     # 待归类：列出待归类账单，跳「去分类」，支持撤销
    ├── classify/                    # 归类页：选分类 + 可改金额 → confirmBill
    ├── unrecognized/                # 无法识别：补录 / 忽略（无金额的通知事件）
    ├── addbill/                     # 新增记账：收支切换、分类、金额、时间、备注（支持带参预填）
    ├── editbill/                    # 编辑记账：改分类/金额/时间/备注，可直接删除（账单页、首页条目进入）
    ├── categories/                  # 分类管理：预设只读，自定义可改名/换图标/删除
    ├── stats/                       # 统计页占位
    └── settings/                    # 设置：自动记账分组、每日提醒、分类管理、统计入口

app/src/test/java/com/uconomy/
├── data/model/TimeRangesTest.kt
├── data/repository/
│   ├── RepositoryTestBase.kt            # Robolectric + 内存 Room
│   ├── BillValidatorTest.kt
│   ├── StatisticsCalculatorTest.kt
│   ├── LedgerRepositoryBillTest.kt
│   ├── LedgerRepositoryCategoryTest.kt
│   ├── LedgerRepositoryIngestTest.kt    # ingestNotification 全分支
│   └── NotificationParserTest.kt        # 解析规则
├── data/settings/AutoRecordSettingsTest.kt
├── notification/ReminderPlanTest.kt
├── accessibility/PayPageParserTest.kt
├── accessibility/PayScanLogTest.kt
└── ui/common/
    ├── MoneyInputTest.kt                # 金额输入过滤
    └── FormatTest.kt                    # 金额格式化

app/src/main/AndroidManifest.xml      # Application、MainActivity（竖屏）、监听服务、两个 receiver
app/schemas/                          # Room 导出的 schema 契约快照（当前 3.json），随版本一起提交
```

---

## 5. API 契约总览

所有函数都在 `com.uconomy.data.repository.LedgerRepository` 中，签名与设计书第 3 章完全一致。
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
```

排序约定：`time` 倒序，时间相同时按 `id` 倒序（结果稳定）。按金额排序、筛选收支属于 UI 展示逻辑，后端不提供。

### 5.4 归类

```kotlin
suspend fun confirmBill(id: Long, category: String, amount: Double? = null)
suspend fun revertToPending(id: Long)                    // 撤销归类
```

- 只对 `pending` 生效；对已确认条目调用**不做修改**（幂等）；
- `category` 必须存在，且方向与该条目的 `isIncome` 一致；
- `amount` 传 `null` 表示沿用原金额，传入时按账单规则重新四舍五入到分并校验 `> 0`（归类页允许改金额）；
- `revertToPending` 把账单退回 `category = ""`、`status = "pending"`，供待归类页的「撤销」使用；分类不存在时抛 `NotFound`。

### 5.5 分类管理

```kotlin
fun categories(isIncome: Boolean): Flow<List<Category>>  // sortOrder 升序
suspend fun addCategory(name: String, isIncome: Boolean, emoji: String): Long
suspend fun renameCategory(id: Long, newName: String)
suspend fun updateCategoryEmoji(id: Long, emoji: String)
suspend fun deleteCategory(id: Long): Int                // 返回变为未归类的账单数
```

- `isPreset` 只表示「首次建库时播种」，不代表只读：预设分类同样可以改名、换图标、删除；
- 名称去首尾空格后 1–10 字，同方向内唯一，「未归类」为保留名；
- `emoji` 去首尾空格后按 Unicode 码点计 1–2 个字符（兼容 `☕`、`🏠`、`✈️`），否则抛 `InvalidArgument`；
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

| 结果 | 含义 | 是否写库 |
| --- | --- | --- |
| `NotRelevant` | 不是微信/支付宝，或文本不含交易关键字 | 否 |
| `Stale` | `postedTime` 早于 10 分钟窗口 | 否 |
| `Duplicate(billId)` | 该去重键（`notificationKey\|postTime`）已生成过账单 | 只刷新事件文本 |
| `Parsed(eventId, billId)` | 解析出金额与方向，已建 `pending` 账单 | 是 |
| `NeedsManual(eventId)` | 有交易特征但解析不出金额/方向 | 事件表 `needs_manual` |
| `Ignored(eventId)` | 命中退款/收益等已知可忽略关键字 | 事件表 `ignored` |

---

## 6. 数据模型与数据库设计

### 6.1 领域模型（`data/model`）

| 模型       | 字段                                                                      | 说明                                                         |
| ---------- | ------------------------------------------------------------------------- | ------------------------------------------------------------ |
| `Bill`     | `id, amount, category, time, isIncome, note, source, status, externalKey, appSource` | 在 3.1.1 基础上增加 `appSource`（wechat / alipay，手动账单为 null）；`source` 增加 `accessibility`（读屏录入） |
| `Category` | `id, name, isIncome, isPreset, sortOrder, emoji`                          | 在 3.1.2 基础上增加 `emoji`（列表/选择器图标），其余字段不变 |
| `Summary`  | `income, expense` + 计算属性 `balance`                                    | 结余只由此提供                                               |
| `Point`    | `periodStart, income, expense`                                            | 折线图时间桶                                                 |
| `Range`    | `start, end`                                                              | 左闭右开，构造时校验 `start < end`                           |
| `IncomingNotification` | `notificationKey, packageName, title, text, postedTime`        | 监听层压平后的通知入参（`IngestResult` 也定义在此文件）      |
| `NotificationEvent`    | `id, notificationKey, appSource, packageName, title, text, postedTime, outcome, billId, createdAt` | 一条“来自微信/支付宝且命中交易关键字”的通知 |

常量集中在 `Bill` / `Category` / `NotificationEvent` 的 `companion object` 里（`STATUS_CONFIRMED`、`SOURCE_NOTIFICATION`、`APP_SOURCE_WECHAT`、`OUTCOME_NEEDS_MANUAL`、`RESERVED_NAME`…），避免魔法字符串散落。

### 6.2 表结构（Room 导出，`app/schemas/…/3.json` 为当前契约快照；`1.json` / `2.json` 是升级起点的历史快照，`version` 分别为 1 和 2）

**bills**

| 列            | 类型    | 约束     | 说明                           |
| ------------- | ------- | -------- | ------------------------------ |
| `id`          | INTEGER | PK 自增  | 新增传 0                       |
| `amount`      | REAL    | NOT NULL | 元，恒为正                     |
| `category`    | TEXT    | NOT NULL | 分类**名称**；pending 时为空串 |
| `time`        | INTEGER | NOT NULL | 交易发生时间（毫秒）           |
| `isIncome`    | INTEGER | NOT NULL | 0 支出 / 1 收入                |
| `note`        | TEXT    | NOT NULL | ≤ 200 字                       |
| `source`      | TEXT    | NOT NULL | manual / notification / ai     |
| `status`      | TEXT    | NOT NULL | confirmed / pending            |
| `externalKey` | TEXT    | NULL     | 通知去重键                     |
| `appSource`   | TEXT    | NULL     | wechat / alipay；手动录入为 NULL |

索引：

| 索引                   | 服务场景                                                    |
| ---------------------- | ----------------------------------------------------------- |
| `UNIQUE(externalKey)`  | 通知去重；SQLite 允许多个 `NULL`，正好满足「可空且唯一」    |
| `(status, time)`       | 区间列表、日历、待归类页：过滤 + 排序一次走完，无临时表排序 |
| `(category, isIncome)` | 分类改名/删除时批量更新账单                                 |

**categories**

| 列          | 类型    | 约束     | 说明                          |
| ----------- | ------- | -------- | ----------------------------- |
| `id`        | INTEGER | PK 自增  |                               |
| `name`      | TEXT    | NOT NULL | 去首尾空格后 1–10 字          |
| `isIncome`  | INTEGER | NOT NULL | 0 支出 / 1 收入               |
| `isPreset`  | INTEGER | NOT NULL | 1 表示预设，只读              |
| `sortOrder` | INTEGER | NOT NULL | 小的在前                      |
| `emoji`     | TEXT    | NOT NULL | 分类图标，1–2 个 Unicode 码点（v3 新增；迁移后先为 `''`，再回填预设图标） |

索引：`UNIQUE(name, isIncome)`（同方向内唯一，跨方向允许同名）、`(isIncome, sortOrder)`（列表查询顺序）。

**notification_events**（v3 新增，通知自动记账的审计日志）

| 列                | 类型    | 约束     | 说明                                       |
| ----------------- | ------- | -------- | ------------------------------------------ |
| `id`              | INTEGER | PK 自增  |                                            |
| `notificationKey` | TEXT    | NOT NULL | `StatusBarNotification.key`，通知更新时不变 |
| `appSource`       | TEXT    | NOT NULL | wechat / alipay                            |
| `packageName`     | TEXT    | NOT NULL | 原始包名                                   |
| `title`           | TEXT    | NOT NULL | 通知标题                                   |
| `text`            | TEXT    | NOT NULL | 正文（`EXTRA_TEXT` / `BIG_TEXT` / 多行去重拼接） |
| `postedTime`      | INTEGER | NOT NULL | 通知时间，同时作为账单交易时间              |
| `outcome`         | TEXT    | NOT NULL | parsed / needs_manual / ignored             |
| `billId`          | INTEGER | NULL     | 解析成功时关联的账单 id                     |
| `createdAt`       | INTEGER | NOT NULL | 入库时间，用于清理策略                      |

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

历史快照 `1.json` / `2.json` **不可再改**——它们代表已发布到用户设备上的真实结构，改了迁移测试就失去基准。`MIGRATION_2_3` 补列走 `ensureColumn`（先查 `PRAGMA table_info` 再决定是否 `ALTER TABLE`），对「已经带 `emoji` 的中间状态」同样安全，重复执行不报错。

### 6.4 迁移（当前 `version = 3`）

| 迁移 | 内容 |
| --- | --- |
| `MIGRATION_1_2` | 预设末位分类「其他」→「快递」/「兼职」，并同步账单里的 `category` |
| `MIGRATION_2_3` | `bills` 增加 `appSource` 列；新建 `notification_events` 表及其两个索引 |

改表结构时的固定步骤：Entity → Mappers → 领域模型 → `version + 1` + 新 `Migration` → `.addMigrations(...)` → 提交新 schema JSON。

---

## 7. 校验规则与异常

### 7.1 账单规则（`add` / `update` 共用）

| 规则                                              | 违反时抛出                           |
| ------------------------------------------------- | ------------------------------------ |
| `add` 时 `id == 0`                                | `InvalidArgument`                    |
| `update` 时 `id > 0` 且记录存在                   | `InvalidArgument` / `NotFound`       |
| `amount` 四舍五入到分后 > 0                       | `InvalidArgument`                    |
| `time > 0`                                        | `InvalidArgument`                    |
| `note.length <= 200`                              | `InvalidArgument`                    |
| `source ∈ {manual, notification, ai}`             | `InvalidArgument`                    |
| `status ∈ {confirmed, pending}`                   | `InvalidArgument`                    |
| `confirmed` 必须有分类，且分类存在、方向匹配      | `InvalidArgument`                    |
| `pending` 必须为空分类                            | `InvalidArgument`                    |
| `notification` 必须带 `externalKey`               | `InvalidArgument`                    |
| `appSource` 为 null 或 ∈ {wechat, alipay}         | `InvalidArgument`                    |
| `externalKey` 非空时全局唯一（重复则返回已有 id） | 冲突时 `InvalidArgument`（`update`） |

### 7.2 分类规则

| 规则                                 | 违反时抛出        |
| ------------------------------------ | ----------------- |
| 名称去空格后 1–10 字                 | `InvalidArgument` |
| 同方向内不重名                       | `InvalidArgument` |
| 不能叫「未归类」                     | `InvalidArgument` |
| `emoji` 去空格后 1–2 个 Unicode 码点 | `InvalidArgument` |
| 分类 id 不存在                       | `NotFound`        |
| 账单分类不存在或方向不匹配           | `InvalidArgument` |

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

| 决策                                                 | 原因                                                                                                  |
| ---------------------------------------------------- | ----------------------------------------------------------------------------------------------------- |
| 读用 `Flow`，写用 `suspend`                          | Room 自动追踪表变化，UI 不需要手动刷新，也不会漏刷新                                                  |
| 分类改名/删除用 `withTransaction`                    | 两张表必须同时成功，避免账单指向不存在的分类                                                          |
| `externalKey` 去重先查、插入时再兜底捕获唯一约束异常 | 通知可能并发重复推送；「查 + 插」之间有竞态，唯一索引才是最终防线                                     |
| 所有区间左闭右开                                     | 相邻区间拼接不重不漏，`pastDays` 长度可精确验算                                                       |
| 用 `atStartOfDay(zone)` 而不是 `+ 24h`               | 夏令时当天只有 23/25 小时，加固定毫秒会让桶起点漂移                                                   |
| 金额用 `BigDecimal.valueOf` + `HALF_UP`              | `BigDecimal(double)` 会把二进制误差放大（`2.675 → 2.67`），`valueOf` 按十进制字面量构造，结果符合直觉 |
| 趋势分桶在 Kotlin 侧做                               | SQLite 日期函数无法表达「周一为一周起点」与夏令时；纯函数还可单测                                     |
| SQL 里不写死状态字面量                               | 状态作为参数传入，避免 SQL 与 `Bill` 常量不同步                                                       |
| `categoryAmount` 返回 `LinkedHashMap`                | `Map` 本身不保证顺序，用有序实现满足「金额降序 + 名称升序」的契约                                     |
| 预设分类在 `onCreate` 事务内播种                     | 与建表同成同败，不会出现「有表无分类」                                                                |
| 通知事件独立成 `notification_events` 表              | 事件没有金额和方向，放进 `bills` 要绕过一串校验，还会污染统计口径                                     |
| 解析不出金额/方向时不猜，落 `needs_manual`           | 记错金额比漏记更难发现；漏记至少能在「无法识别」页补救                                                |
| `postedTime` 早于 10 分钟直接丢弃                    | 首次授权后系统会回放通知栏里的旧通知，不设窗口会把历史交易拉进来                                      |
| 同一去重键（`notificationKey\|postTime`）只建一次账单 | 通知被原地更新（postTime 不变）时只刷新事件文本；微信复用同一通知 id 推送的新交易会正常记账 |
| 闹钟只排「下一次」，触发后再算下一次                 | 固定 24h 间隔在夏令时/换时区后会漂到 19:00 或 21:00                                                   |
| 下一次触发用严格大于（`>`）判断                      | 触发瞬间会立刻重排；用 `>=` 会把同一时刻判成“今天未到点”，一天连发两次                                 |
| `DailyReminderRunner` 先排下一天再查库发通知         | 查询或发通知抛异常时提醒链不会断，最坏只少一次提醒                                                    |
| 只有通知真的发出去才记录 `lastRemindDate`            | 否则用户晚于提醒时间才授权通知权限，会因失败记录错过当天提醒                                          |
| `lastRemindDate` 不放进 `AutoRecordConfig`           | 它是运行状态而不是用户配置，放进去每次提醒都会触发一次无意义的界面刷新                                |

---

## 9. 测试

当前 **197 个用例全部通过**（`LedgerRepositoryBillTest` 25 / `LedgerRepositoryCategoryTest` 20 / `NotificationParserTest` 18 /
`LedgerRepositoryIngestTest` 17 / `TimeRangesTest` 15 / `BillValidatorTest` 15 / `PayPageParserTest` 14 / `ReminderPlanTest` 14 /
`AutoRecordSettingsTest` 9 / `PayScanLogTest` 8 / `EditBillViewModelTest` 7 / `MigrationTest` 6 / `StatisticsCalculatorTest` 6 /
`NotificationScanLogTest` 6 / `MoneyInputTest` 5 / `TextInputTest` 5 / `FormatTest` 4 / `HomeViewModelTest` 3），
全部在 JVM 上运行，无需模拟器。

```bash
.\gradlew.bat :app:testDebugUnitTest          # 跑全部
.\gradlew.bat :app:testDebugUnitTest --tests "com.uconomy.data.repository.*"
```

| 测试文件                       | 覆盖内容                                                                                                          |
| ------------------------------ | ----------------------------------------------------------------------------------------------------------------- |
| `TimeRangesTest`               | 周一为周首、跨月/闰年、`pastDays` 长度与参数校验、`Range` 左闭右开、夏令时时区                                    |
| `BillValidatorTest`            | 金额四舍五入与合法性、时间、备注长度、source/status 取值、分类与状态一致性、通知必须带 key、add/update 的 id 规则 |
| `StatisticsCalculatorTest`     | 按日/周/月分桶、空桶补 0、桶起点早于 `range.start`、跨年、四舍五入、区间外数据忽略                                |
| `LedgerRepositoryBillTest`     | 增删改查、`externalKey` 去重、方向匹配、排序与左闭右开、归类幂等、`summary`/`categoryAmount`/`trend`              |
| `LedgerRepositoryCategoryTest` | 预设分类播种、名称校验（含 emoji 按码点计长）、重名与保留名、定向隔离、预设分类改名/换图标/删除、改名同步账单、删除退回待归类、Flow 自动推送 |
| `LedgerRepositoryIngestTest`   | 解析成功建 `pending` 账单、重复通知只建一次、10 分钟窗口、`needs_manual`/`ignored` 分支、补录关联、事件清理、`notification_events` 与账单同事务 |
| `NotificationParserTest`       | 聊天消息不相关、微信/支付宝文案、标题里的金额、余额/额度干扰项、方向判定、退款类忽略、多币种与千分位 |
| `PayPageParserTest`            | 支付成功页/收款页识别、只有「完成」按钮也能识别、余额不作金额、聊天整句与缺特征不识别、页面指纹稳定 |
| `AutoRecordSettingsTest`       | 默认值、写入后立即可读、跨实例持久化、时间越界拒绝、监听对象开关、`lastRemindDate` 不污染配置 |
| `ReminderPlanTest`             | 今天已过点则排到明天、严格大于当前毫秒、跨天/跨月、夏令时跳变、当日去重键、本地日期格式 |
| `MigrationTest`                | 用真实 v1 结构建库后交给 Room 打开：v1→v3 与 v2→v3 的结构校验、预设改名同步账单、预设图标回填、历史 schema 快照未被改写 |
| `EditBillViewModelTest`        | 编辑页预填、保存保留 `source`/`externalKey`/`appSource`、切换方向清空并换分类、二次确认后才删除、账单不存在或待归类时不可编辑 |
| `MoneyInputTest`               | 金额输入过滤：只留数字与首个小数点、小数最多两位、整数最多九位、允许 `.` 开头/结尾、纯符号归一化为空串 |
| `TextInputTest`                | 按 Unicode 码点截断/计长：emoji 与变体选择符只占 1 个字，中文与英文混排不越界 |
| `FormatTest`                   | 金额千分位与两位小数、负数符号位置、收支正负号、图表金额「万」缩写 |
| `HomeViewModelTest`            | 删除账单后列表与今日/本月统计同步刷新、取消删除不误删、点击条目弹出「编辑 / 删除」菜单并回传账单 id |

测试策略：

- **纯逻辑**（`BillValidator`、`StatisticsCalculator`、`TimeRanges`）用普通 JUnit，不需要 Android 环境，毫秒级完成；
- **Room 相关**用 **Robolectric + 内存数据库**（`UconomyDatabase.buildInMemory`），在 JVM 上真跑 SQLite，不需要模拟器，也不需要 `connectedAndroidTest`；
- 每个用例独立建库、用完即关，互不污染；
- **迁移测试**走另一条路：先用真实 v1 建表语句建一个文件库（`user_version = 1`），再让 Room 用正式配置打开。Room 在执行完 `Migration` 后会调用 `onValidateSchema`，结构对不上就抛 `Migration didn't properly handle`——所以它验证的就是「真机升级会不会崩」，而不是照着改过的 JSON 判卷；
- 时区固定为 `Asia/Shanghai`，避免"换台机器就挂"。

---

## 10. 扩展指南

### 10.1 新增账单字段（例如"账户"）

1. `BillEntity` 加列 → `Bill` 加字段（带默认值以保持向后兼容）；
2. `Mappers.kt` 补字段映射；
3. `UconomyDatabase` 版本号 +1，写 `Migration`：

```kotlin
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        ensureColumn(db, "bills", "account", "`account` TEXT NOT NULL DEFAULT ''")
    }
}
```

4. 在 `build()` 里 `.addMigrations(MIGRATION_3_4)`，并把新导出的 schema JSON（如 `4.json`）提交——**不要动旧版本的 JSON**；
5. 在 `MigrationTest` 里加一条「从旧版本建库 → Room 打开」的用例，确认升级不崩。

### 10.2 新增统计函数

1. 在 `BillDao` 加聚合查询（只返回 `status = confirmed` 的数据，状态用参数传）；
2. 需要分桶/复杂计算就加一个纯函数到 `StatisticsCalculator`（便于单测）；
3. `LedgerRepository` 加一个 `suspend` 函数，金额用 `Money.roundToCents` 兜底。

### 10.3 接入 AI 模块（设计书第四章）

AI 只需要**读**数据，因此直接复用现有查询函数即可：

```kotlin
val week = repo.billsBetween(weekOf(System.currentTimeMillis())).first()
val summary = repo.summary(weekOf(System.currentTimeMillis()))
```

若 AI 需要写回（如自然语言录入），调用 `repo.add(bill.copy(source = Bill.SOURCE_AI))`，校验、去重、统计会自动生效。**不要**让 AI 直接访问 Room。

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

| 想改的东西 | 改哪里 |
| --- | --- |
| 默认提醒时间、默认开关 | `AutoRecordConfig` 的默认值 + `readFromPrefs()` |
| 触发时刻的计算（跨天/夏令时） | `ReminderPlan.nextTriggerAt` |
| 同一天是否重复提醒 | `ReminderPlan.shouldNotifyToday` |
| 闹钟类型、精确闹钟降级 | `ReminderScheduler.reschedule` |
| 通知文案、图标、点击跳转目标 | `ReminderNotifier.notifyPendingCount` |
| 什么条件下发通知（计数/去重顺序） | `DailyReminderRunner.run` |
| 设置项改动后是否立刻重排 | `SettingsViewModel.onEvent` |

新增系统事件（如日期变更）要同时改三处：`AndroidManifest.xml` 的 `BootReceiver` intent-filter、`BootReceiver.onReceive` 的 `when`、以及说明文档。

### 10.8 调整读屏规则（前台支付）

只改 `accessibility/PayPageParser.kt`，不要动服务：

1. 成功标题必须是**独立节点**，加到 `SUCCESS_TITLES` / `INCOME_TITLES`（不要改成“包含即命中”，否则聊天内容会被误判）；
2. 页面特征文案加到 `PAY_CONTEXT`、`RESULT_BUTTONS`、`ORDER_MARKERS` 三者之一；
3. 金额写法优先改 `NotificationParser` 的金额正则（两条链路共用）；只有“无符号裸数字”才看 `PLAIN_AMOUNT`；
4. 每次改完在 `PayPageParserTest` 里补一条**真实页面文本**用例，跑 `:app:testDebugUnitTest --tests "*PayPageParserTest"`。

服务侧只有三个可调参数：`MAX_NODES`（遍历上限）、`MIN_SCAN_INTERVAL_MILLIS`（扫描节流）、
`DEDUPE_WINDOW_MILLIS`（同页面去重窗口）。它们都只影响性能与重复，不影响判定结果。

### 10.9 支持更多通知来源应用

1. `NotificationParser` 加 `PACKAGE_XXX` 常量、`appSourceOf` 分支、`Bill.APP_SOURCE_XXX` 与 `Bill.APP_SOURCES`；
2. `AutoRecordConfig` 加 `watchXxx` 字段 + `watches()` 分支 + `AutoRecordSettings` 的 getter/setter；
3. `NotificationEventEntity` 的 `appSource` 注释与 `Mappers` 无需改动（按字符串透传）；
4. 设置页加一个开关项即可，其余流程（去重、待归类、提醒）自动复用。

---

## 11. 常见问题

**Q：为什么不开 HTTP 接口 / 不做 Spring Boot？**
A：这是纯本地记账应用，数据只在本机。官方架构指南要求数据层直接向 UI 提供数据，多一层 HTTP 只会带来端口、序列化、并发和隐私成本。

**Q：`categoryAmount` 返回 `Map`，怎么保证顺序？**
A：方法签名按设计书是 `Map<String, Double>`，内部用 `LinkedHashMap` 构造（先按金额降序、同金额按分类名升序排序再放入），迭代顺序即契约顺序。

**Q：`billsBetween` 为什么不支持按金额排序？**
A：排序偏好属于 UI 展示逻辑（设计书 3.8）。后端只保证 `time` 倒序 + `id` 倒序这一稳定基准，UI 拿到列表后自行 `sortedBy`。

**Q：为什么金额用 `Double` 而不是 `BigDecimal`？**
A：设计书指定 `Double`（REAL 列）。所有写入口都会四舍五入到分，所有聚合结果也会再四舍五入一次，把浮点误差限制在分以下，不会影响展示与统计一致性。

**Q：数据库升级会不会丢数据？**
A：不会——没有使用 `fallbackToDestructiveMigration()`。升级必须写 `Migration`，schema JSON 已纳入版本控制便于对比。

**Q：这个仓库有 UI 吗？**
A：有。`MainActivity` 只负责建立 Compose 内容树，页面全部在 `ui/` 下，通过 `container.ledgerRepository`
取数据层；数据层本身仍然可以在无 UI 的情况下单独测试。

**Q：测试为什么不用模拟器？**
A：Robolectric 在 JVM 上模拟 Android 运行时，Room 用的是真实 SQLite 实现，既快又能覆盖真实 SQL（包括唯一索引、事务、`GROUP BY`）。

**Q：为什么我付款后没有自动记账？**
A：先看设置页「通知自检」有没有这条通知。如果有、且显示 `已存在`，是去重键命中（微信复用同一条通知，已修复）；显示 `无法识别` 则是通知文案没被解析，去「无法识别」页补录并把原文反馈。只有完全没有这条通知，才说明通知没到达。完整排查见 13.10。

**Q：为什么要无障碍权限？会不会看到我所有内容？**
A：原本是为了在前台支付时读取「支付成功」页（那条路通知监听拿不到）。范围被 `res/xml/accessibility_service_config.xml` 的 `packageNames` 限定为微信和支付宝两个包名，服务只读文本节点，不点击、不注入事件，也不上传数据。但实测微信不向无障碍暴露页面内容，所以这项功能已标为实验，不建议为此开启权限——详见 13.10。

**Q：为什么“待归类”和“无法识别”是两个页面？**
A：`待归类` 里是**已经确定的账单**（有金额、有方向，只差分类）；`无法识别` 里是**通知事件**（有交易特征但金额/方向不成立）。后者不能进 `bills`——账单要求 `amount > 0` 且方向必填，硬塞进去只能靠猜，会污染统计。两者数据源分别是 `pendingBills()` 和 `pendingEvents()`。

**Q：自动记账为什么需要“通知使用权”，能不能用 runtime 权限申请？**
A：系统没有提供这种 runtime 权限，只能在设置里手动勾选。代码只能检测（`NotificationAccess.isGranted`）并引导跳转（`NotificationAccess.settingsIntent`），且只能在打开设置页前跳「通知使用权总列表」，无法定位到本应用条目，所以文案要提示“找到 Uconomy 并打开”。

**Q：为什么关掉自动记账开关后还在监听通知？**
A：监听服务的组件一直留在系统里，开关关闭时 `AutoRecordConfig.watches()` 返回 false，`onNotificationPosted` 直接跳过。这样重新打开开关不需要用户再去系统设置里授权一次。

---

## 12. 前端页面（Compose UI）

入口 `MainActivity` → `UconomyApp`（`ModalNavigationDrawer` + `NavHost`），抽屉含首页 / 账单 / 待归类 / 设置；
统计页不在抽屉中，从「设置 → 统计」进入。
每页遵循 `Route（收集事件）→ ViewModel（StateFlow + 一次性 Effect）→ Screen（无状态 Composable）`。

| 页面     | 路由                   | 关键交互                                                                                                                         |
| -------- | ---------------------- | -------------------------------------------------------------------------------------------------------------------------------- |
| 首页     | `home`                 | 顶栏右上角 ＋ 进入新增记账（无悬浮按钮）、今日/本月收、支、结余卡片（上半今日、下半本月）、本月分类饼图（标题行右侧显示本月结余）、近 7 天支出趋势、全部/收入/支出筛选、按时间/金额排序、最近 20 条账单；点击账单弹出「编辑 / 删除」菜单 |
| 账单     | `bills`                | 顶栏右上角 ＋ 进入新增记账；月份切换与月度汇总、列表/日历双视图、日历支出圆点、点选日期筛选、列表按天分组并显示当日收支小计；点击账单弹出「编辑 / 删除」菜单 |
| 待归类   | `pending`              | 列出 `pending` 账单（时间/金额/来源应用），点「去分类」进归类页；归类成功后可撤销（`revertToPending`）；右上角「无法识别」进事件页 |
| 归类     | `classify?billId=`     | 按方向给出候选分类、可改金额，确定后 `confirmBill(id, category, amount)`；取消返回，不改数据 |
| 无法识别 | `unrecognized`         | 列出 `needs_manual` 事件；「补录」带原文/时间跳新增记账页，保存后 `linkEventToBill`；「忽略」需二次确认（`ignoreEvent`） |
| 新增记账 | `add_bill?note=&time=&eventId=` | 支出/收入切换、分类网格（含「新增分类」）、自定义分类回填、金额输入过滤、系统日期+时间选择、备注单行 ≤200 字；可带参预填（补录流程用） |
| 编辑记账 | `edit_bill?billId=`     | 从账单页列表/日历或首页「最近账单」点击条目进入（先弹「编辑 / 删除」菜单）：支出/收入切换（切换清空分类）、分类网格、金额、时间、备注；左下角「删除」二次确认、右下角「确定」；保存/删除后返回，列表由 Flow 自动刷新 |
| 分类管理 | `categories?isIncome=` | 支出/收入页签、预设分类标「预设分类 · 可编辑」、自定义分类标「自定义分类」，两类都可改名/换图标/删除；删除提示「账单将变为未归类」 |
| 设置     | `settings`             | 自动记账分组（总开关、通知使用权状态与跳转、前台支付识别（读屏）状态与跳转、每日提醒开关与时间、监听微信/支付宝）、分类管理、统计页入口 |
| 统计     | `stats`                | 占位页面（下一阶段接入 `categoryAmount` / `trend`）                                                                              |

约定：

- UI 不直接访问 Room；图标全部来自 `Category.emoji`，找不到分类时显示「未归类 + ❓」；
- 首页左上角汇总卡片上半为「今日」、下半为「本月」（自然月 1 日至月末），两半各含支出 / 收入 / 结余三行，每行都是文字在上、数字在下；
- 首页分类饼图取可用区域最短边作直径并居中绘制圆环，卡片宽高比变化时仍保持正圆；
- 首页账单列表不按天分组（只取最近 20 条），按天分组与日小计只出现在账单页；
- 账单页与首页的条目都可点击进入「编辑记账」；编辑保存走 `update`，只覆盖分类/金额/时间/方向/备注，通知来源的 `source`/`externalKey`/`appSource` 原样保留（丢了 `externalKey` 会因校验失败而无法保存）；
- 金额只做展示格式化（`ui/common/Format.kt`），统计口径仍由 Repository 统一；
- 一次性提示用 Snackbar（页面级）或对话框内联错误（分类表单），状态保留在 ViewModel；
- 统计卡片不缓存 `summary`/`categoryAmount`/`trend` 的结果：它们挂在当期账单 `Flow` 的 `collect` 里重算，新增/编辑/删除/改名后自动刷新；
- 账单的编辑与删除统一从列表点击触发：先弹出「编辑 / 删除」菜单，删除再走一次确认框，避免误触；
- 单 Activity + Compose，屏幕方向固定为竖屏。

---

## 13. 自动记账（通知录入 → 待归类 → 每日提醒）

> 这一章是改功能、修 bug 的入口。**按工作流顺序**列出每个函数做什么、处在哪一步；先定位症状落在哪一段，再去改对应的文件。

### 13.1 功能范围

| 做 | 不做 |
| --- | --- |
| 监听微信/支付宝的支付类通知 | 读取聊天内容、截屏、无障碍点击 |
| 解析出金额与收支方向，生成 `pending` 账单 | 解析不出时猜一个金额 |
| 解析失败的通知进「无法识别」，可补录或忽略 | 自动给账单选分类（分类必须由用户选） |
| 前台支付时读取「支付成功」页（**实验**：当前微信版本不暴露页面文本，见 13.6 实测结论） | 代替用户点击、跳转或修改对方页面 |
| 到点提醒还有多少笔待归类 | 逐条推送通知（一天只发一条汇总） |

两条抓取链路的覆盖范围（互补，不是二选一）：

| 场景 | 通知链路（实测可用） | 读屏链路（实测不可用） |
| --- | --- | --- |
| 微信/支付宝在后台时支付、收款 | ✅ 有通知 | ❌ 微信不暴露页面文本 |
| 应用在前台支付 | ✅ 实测会弹通知（横幅、手表同步都能看到） | ❌ `roots=3, children=0`，读不到 |
| 聊天消息、朋友圈、非支付页面 | ❌ 判定无关 | ❌ 判定为 NotPayPage |

涉及模块与职责：

| 层 | 文件 | 职责 |
| --- | --- | --- |
| 系统接口（通知） | `notification/UconomyNotificationListenerService.kt` | 接收系统通知回调，压平成 `IncomingNotification`，交给数据层 |
| 系统接口（读屏） | `accessibility/PayPageAccessibilityService.kt` | 读取支付结果页的文本节点，交给 `PayPageParser` |
| 解析（通知） | `data/repository/NotificationParser.kt` | 纯函数：文本 → `Parsed` / `NeedsManual` / `Ignored` / `NotRelevant` |
| 解析（读屏） | `accessibility/PayPageParser.kt` | 纯函数：窗口文本列表 → `Payment` / `NotPayPage` |
| 入库 | `data/repository/LedgerRepository.kt`（`ingestNotification` 起） | 时间窗过滤、去重、事务内写事件 + 账单 |
| 设置 | `data/settings/AutoRecordSettings.kt` | 开关、提醒时间、监听对象、上次提醒日期 |
| 提醒 | `notification/Reminder*.kt`、`DailyReminder*.kt`、`BootReceiver.kt` | 算时间、排闹钟、发通知、开机重排 |
| 界面 | `ui/pending`、`ui/classify`、`ui/unrecognized`、`ui/addbill`、`ui/settings` | 归类、补录、开关 |
| 依赖装配 | `di/AppContainer.kt` | 上面这些类的唯一实例 |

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
        │  ⑤ notificationKey 已有 billId → Duplicate（只刷新事件文本）
        ▼  withTransaction
        │  ⑥ upsertEvent(...) 写 notification_events
        │  ⑦ 仅 Parsed：add(Bill(status=pending, category="", externalKey=key))
        │  ⑧ purgeResolvedEvents(now)：清理 30 天前已处理事件
        ▼
bills(pending) → 待归类页 / 抽屉角标 / 每日提醒计数
```

各步骤对应的函数：

| 步骤 | 函数 | 说明 / 改这里会怎样 |
| --- | --- | --- |
| ① | `StatusBarNotification.toIncoming()` | 私有扩展函数。`appSourceOf` 返回 null 的通知直接丢弃；正文从 `EXTRA_TEXT` / `EXTRA_BIG_TEXT` / `EXTRA_TEXT_LINES` 去重拼接（`buildText`） |
| ② | `AutoRecordConfig.watches(packageName)` | 总开关 + 单个应用开关的唯一判定点。**不要**在别处再判断一次 |
| ③ | `NotificationParser.parse(packageName, title, text)` | 先判相关性 → 再判忽略 → 再找金额 → 再判方向。任一环节失败都不会抛异常，只是换分支 |
| ③a | `NotificationParser.extractAmount(text)` | 按出现位置遍历候选金额，跳过前缀含「余额/额度/尾号」的；不做“取最后一个”的猜测 |
| ③b | `NotificationParser.detectDirection(text)` | 调用前已把「微信支付」「支付宝」替换成空格，避免应用名里的“支付”被当成支出 |
| ③c | `NotificationParser.buildNote(text, title)` | 正文优先、退化为标题，压缩空白并截断到 200 字 |
| ④ | `LedgerRepository.STALE_NOTIFICATION_WINDOW_MILLIS` | 10 分钟。首次授权后系统会回放通知栏旧通知，靠这个常量挡住 |
| ⑤ | `IngestResult.Duplicate(billId)` | 去重键 = `notificationKey\|postTime`：同一条通知原地更新（postTime 不变）仍是重复；微信复用同一通知 id 推送的**新交易**（postTime 变化）会正常记账 |
| ⑥ | `LedgerRepository.upsertEvent(...)` | 按 `notificationKey` 插入或更新事件行，返回事件 id |
| ⑦ | `LedgerRepository.add(bill)` | 复用普通账单写入：校验 + `externalKey` 唯一约束兜底去重 |
| ⑧ | `LedgerRepository.purgeResolvedEvents(now)` / `purgeResolvedEventsBefore(cutoff)` | 只删 `parsed`/`ignored`，`needs_manual` 永久保留直到用户处理 |

返回值 `IngestResult` 目前监听服务不消费（只记日志），但它是判断“到底发生了哪一步”的最快入口，排查时可以先在这里打日志。

### 13.3 工作流 B：待归类 → 归类

```
待归类页 pendingBills() ──点「去分类」──▶ classify?billId=N
        │                                   │
        │                     ClassifyViewModel.loadBill() → bill + 候选分类
        │                                   │ 用户选分类 / 改金额
        │                                   ▼
        │                    repository.confirmBill(id, category, amount)
        ▼                                   │
    回到待归类页 ◀── ClassifyEffect.Classified ──┘
        │  写入 nav 结果 → Snackbar「已归入 X」+ 撤销
        ▼
repository.revertToPending(id)   ← 点撤销
```

| 函数 | 位置 / 作用 |
| --- | --- |
| `LedgerRepository.pendingBills()` | 列表数据源，只返回 `status = pending`，`time` 倒序 |
| `ClassifyViewModel.loadBill()` | 读 `billById` + 按 `isIncome` 拉候选分类；账单不存在或已不是 `pending` 时置 `missing = true`（页面提示已被处理），分类改名/删除时会自动清掉失效的选中项 |
| `ClassifyViewModel.confirm()` | 校验金额文本 → 调 `confirmBill`；失败发 `ClassifyEffect` 错误，成功发 `Classified` |
| `LedgerRepository.confirmBill(id, category, amount)` | `amount` 为 null 沿用原值；只对 `pending` 生效（幂等） |
| `PendingEvent.Classified` | 接收导航结果，弹带「撤销」的 Snackbar；`PendingEvent.UndoRequested` 转调 `revertToPending` |
| `LedgerRepository.revertToPending(id)` | 撤销：清空分类、状态退回 `pending` |
| `UconomyApp` 中的 `CLASSIFIED_BILL_ID_KEY` / `CLASSIFIED_CATEGORY_KEY` | 分类页 → 待归类页的返回结果 key |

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

| 函数 | 作用 |
| --- | --- |
| `LedgerRepository.pendingEvents()` | 只返回 `outcome = needs_manual`，`postedTime` 倒序 |
| `UnrecognizedViewModel` 的 `IgnoreRequested` | 转调 `ignoreEvent`；已关联账单的事件会被拒绝（`InvalidArgument`） |
| `LedgerRepository.ignoreEvent(id)` | `needs_manual` → `ignored`，不生成账单 |
| `AddBillViewModel(initialNote, initialTime, linkedEventId)` | 补录时预填通知原文与通知时间；`linkedEventId > 0` 才走关联 |
| `AddBillViewModel.linkEventIfNeeded(billId)` | 账单保存成功后回填 `billId` 与 `outcome = parsed`，重复调用无副作用 |
| `LedgerRepository.linkEventToBill(eventId, billId)` | 同上，数据层实现；事件不存在抛 `NotFound` |

> 补录走的是**普通新增记账**流程，所以校验、分类、统计口径全都复用，不存在第二套规则。

### 13.5 工作流 D：每日提醒

```
应用启动 / 开机 / 改时间 / 改时区 / 用户改设置
        │
        ▼
ReminderScheduler.reschedule()
        │  关闭状态 → cancel() 并 return
        │  ReminderPlan.nextTriggerAt(now, hour, minute) → 触发时刻
        ▼  setExactAndAllowWhileIdle（拿不到精确闹钟时降级 setAndAllowWhileIdle）
AlarmManager ──到点──▶ DailyReminderReceiver.onReceive
        │  goAsync() + 协程
        ▼
DailyReminderRunner.run(now)
        │  ① scheduler.reschedule(now)     ← 先排下一天，异常时链条不断
        │  ② 开关关闭 → return
        │  ③ pendingBills().first().size == 0 → notifier.cancel()，return
        │  ④ shouldNotifyToday(lastRemindDate, today) == false → return
        │  ⑤ notifier.notifyPendingCount(n) == true → settings.lastRemindDate = today
        ▼
通知「有 N 笔账单待归类」──点击──▶ MainActivity(EXTRA_START_ROUTE = pending)
                                      └─ UconomyApp 导航到待归类页
```

| 函数 | 作用 / 在工作流中的位置 |
| --- | --- |
| `ReminderScheduler.reschedule(now)` | 排下一次；`!enabled || !remindEnabled` 时改为 `cancel()` |
| `ReminderScheduler.cancel()` | 取消同一个 `REQUEST_CODE` 的闹钟（固定 3001，重复排只会覆盖） |
| `ReminderPlan.nextTriggerAt(now, hour, minute, zone)` | 纯函数，返回**严格大于** now 的下一个本地 hh:mm；今天已过点则排到明天 |
| `ReminderPlan.shouldNotifyToday(lastRemindDate, todayDate)` | 当天是否还需要提醒（防一天多次） |
| `ReminderPlan.localDateKey(millis, zone)` | 生成 `yyyy-MM-dd` 键，与 `shouldNotifyToday` 配套 |
| `DailyReminderReceiver.onReceive` | 广播落点，`goAsync()` + `finally { finish() }`；**不要**在这里加耗时逻辑 |
| `DailyReminderRunner.run(now)` | 唯一的编排点：重排 → 数账单 → 去重 → 发通知 → 记日期 |
| `ReminderNotifier.ensureChannel()` | 建渠道（`daily_reminder`），重复调用无副作用 |
| `ReminderNotifier.canPostNotifications()` | 13+ 用户关了通知时提前返回，避免“以为发了其实被系统丢了” |
| `ReminderNotifier.notifyPendingCount(count)` | 发汇总通知，返回是否成功；失败时**不要**记 `lastRemindDate` |
| `ReminderNotifier.cancel()` | 待归类清零时撤掉通知栏里的旧提醒 |
| `BootReceiver.onReceive` | `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` / `TIME_SET` / `TIMEZONE_CHANGED` → `reschedule()` |
| `UconomyApplication.onCreate` | 冷启动补一次重排（部分 ROM 会拦截开机广播） |
| `SettingsViewModel.onEvent` | 三个与提醒相关的设置项写完后立刻 `reschedule()`；监听对象开关**不**重排 |

### 13.6 工作流 E：前台支付（读屏，实验功能）

```
用户在前台完成支付，微信/支付宝展示「支付成功」页
        │  系统回调（只对 com.tencent.mm / com.eg.android.AlipayGphone）
        ▼
PayPageAccessibilityService.onAccessibilityEvent(event)
        │  ① 总开关 + watches(pkg) 判定（与通知链路同一个开关）
        │  ② 只处理 WINDOW_STATE_CHANGED / WINDOW_CONTENT_CHANGED；内容变化 500ms 内只扫一次
        │  ②' 页面切换（STATE_CHANGED）后 400ms 再补扫一次：树渲染完成才有完整文本
        ▼
readWindowTexts(pkg)         rootInActiveWindow + 所有 windows，**按包名过滤**，广度优先，最多 200 个节点
        ▼
PayPageParser.parse(appSource, texts)
        │  ③ 必须存在**独立节点**的成功标题（"支付成功"/"付款成功"/"收款到账"…）
        │  ④ 必须有结果页特征之一：支付方式/商户等上下文、完成/返回按钮、订单号
        │  ⑤ 金额：先按通知链路规则找 ¥/元 写法，再退回「整节点裸数字」（≤6 位整数）
        ▼  Payment(amount, isIncome, note, signature)
        │  ⑥ 同一 signature 3 分钟内只处理一次
        ▼  IO 协程
LedgerRepository.add(Bill(source = accessibility, status = pending, externalKey = "a11y:…"))
        ▼
待归类页（与通知链路产生的账单完全同构）
```

| 函数 / 常量 | 作用 / 在工作流中的位置 |
| --- | --- |
| `PayPageAccessibilityService.onAccessibilityEvent` | 入口。包名 → `appSource`，再复用 `watches()` 判定，判定通过才读窗口 |
| `PayPageAccessibilityService.readWindowTexts()` | 广度优先收集 `text` 与 `contentDescription`，`MAX_NODES = 200` 防止长列表卡主线程 |
| `PayPageParser.parse(appSource, texts)` | 唯一的判定逻辑；返回 `NotPayPage` 时什么也不写 |
| `PayPageParser.merchantOf(texts)` | 取备注（商户名/昵称）；猜错只影响备注，不影响金额 |
| `PayPageParser.amountOf(texts, joined)` | 先 `NotificationParser.extractAmount`，再退回裸数字节点 |
| `DEDUPE_WINDOW_MILLIS`（3 分钟） | 同一页面会被反复回调，靠 `signature = 来源|金额|商户` 挡住重复 |
| `MIN_SCAN_INTERVAL_MILLIS`（500ms） | 内容变化的最小扫描间隔，避免聊天打字时反复遍历无障碍树 |
| `AccessibilityAccess.isGranted(context)` | 设置页显示「已开启/去开启」，在 `ON_RESUME` 重查 |
| `AccessibilityAccess.settingsIntent()` | 跳系统无障碍列表（无法定位到本应用条目） |
| `PayScanLog` | 三类自检记录：服务连接（`recordLifecycle`）、收到的事件（`recordEvent`，含 `texts=` 数量）、识别到的支付页（`record`）；设置页「读屏自检」直接展示 |
| `PayPageAccessibilityService.readWindowTexts(pkg)` | 遍历 `rootInActiveWindow` 与 `windows`，**只保留包名等于目标应用的窗口**：不过滤会读到系统状态栏/最近任务/本应用设置页，既误判又违反"只读微信/支付宝"的边界；节点数上限 200 |
| `FOLLOW_UP_SCAN_DELAY_MILLIS`（400ms） | 页面切换瞬间树还没渲染完（实测只有 3 个节点），延迟补扫一次；与正常回调共用 `scanWindow`，去重规则一致 |

> 为什么生成 `pending` 而不是 `confirmed`：读屏是启发式判定，让它走人工归类等于每位用户确认一次；
> 判定偏宽也不会污染统计（`pending` 不计入任何报表）。

> 为什么要开 `flagIncludeNotImportantViews` 与 `flagRetrieveInteractiveWindows`（见 `res/xml/accessibility_service_config.xml`）：
> 微信的不少文本节点默认标记为「对无障碍不重要」，不开第一个会读到空窗口；支付结果页常以对话框/新窗口出现，
> 不开第二个时 `rootInActiveWindow` 可能只指向底下的聊天页。这两个 flag 只影响「能读到什么」，不影响权限范围（范围由 `packageNames` 限定）。

#### 实测结论：这条链路在微信上不成立（当前版本）

在一台荣耀设备 + 当前微信版本上的实测数据：

| 观测 | 值 |
| --- | --- |
| 系统实际生效的 flags | `67` = `RETRIEVE_INTERACTIVE_WINDOWS`(64) + `INCLUDE_NOT_IMPORTANT_VIEWS`(2) + `DEFAULT`(1) |
| `canRetrieveWindowContent` | `true` |
| 微信窗口读取结果 | `roots=3, children=0`，`texts=0` |
| 事件时机 | 多数事件到达时前台已不是微信（`windows=...launcher`） |

即：**微信的窗口能拿到，但整棵树没有任何子节点，也没有文本**。这不是本项目的配置或解析问题
（flags 已生效、权限已授予、事件也确实到达），而是微信不向无障碍服务暴露页面内容。

因此「前台支付识别」被标为**实验功能**：

- 设置页会如实显示「本机从未读到过页面文字」，并建议改用后台通知 + 首页「+」手动补记；
- 代码保留：换机型 / 换微信版本 / 换支付宝时可能可用，判定逻辑与诊断能力不受影响；
- 判断是否可用的唯一依据是 `PayScanLog.hasReadableText`（自检里是否出现过 `texts>0`）。

> 若将来要重做这条路，先确认「微信聊天列表页能否读到 `texts>0`」。读不到就不必再调判定规则。

### 13.7 状态与不变量（改动时必须保持）

| 不变量 | 位置 | 破坏后果 |
| --- | --- | --- |
| `status = pending` ⇒ `category = ""` | `BillValidator` | 待归类页展示错乱、`confirmBill` 幂等失效 |
| `source = notification` ⇒ `externalKey` 非空 | `BillValidator` | 同一条通知会重复建账单 |
| `externalKey` 全局唯一 | `UNIQUE(externalKey)` 索引 | 并发重复推送产生两条账单 |
| 去重键（`notificationKey\|postTime`）唯一 | `UNIQUE(notificationKey)` 索引 | 同一条通知被重复插入；只用 key 会把微信复用通知 id 的新交易误判为重复 |
| 事件的 `billId` 非空 ⇒ `outcome = parsed` | `linkEventToBill` / `ingestNotification` | 补录后事件仍留在「无法识别」 |
| 只有 `Parsed` 才写 `bills` | `ingestNotification` | 无金额账单进入统计 |
| `source = accessibility` 也必须带 `externalKey` | `PayPageAccessibilityService` | 重复扫描同一页面会产生两条账单 |
| 全局只有一个提醒闹钟 | `ReminderScheduler.REQUEST_CODE` | 多个闹钟 → 一天多条提醒 |
| 统计只读 `confirmed` | `BillDao` 的查询 | 未归类账单提前计入收支 |

### 13.8 排查手册（按症状定位）

| 症状 | 先看 |
| --- | --- |
| 完全不记账 | 通知使用权是否授予（设置页显示的「通知使用权」状态）→ `watches()` 的两个开关 → 监听服务日志 tag `UconomyNotification` |
| 前台支付没记上 | 看设置页「读屏自检」：①`服务：` **从未连接** → 系统没绑定服务（覆盖安装/强停后常见，需重新开启）；②有「服务已连接」但 `最近事件` 为空 → 事件没进来（检查 `packageNames` 与系统电池限制）；③事件行里 `texts=-1` → 目标应用的窗口一个都没拿到（此时样本为空是正常的）；`texts=0` → 窗口在但无障碍树没有文字；`texts` 很小（如 3）→ 页面还没渲染完，看 400ms 后的补扫行（`type=-1`）；④`pay=false` 且样本是聊天内容 → 事件来自聊天页，支付页没触发；⑤`最近支付页` 显示「未识别」→ 判定规则不匹配，按样本改 `PayPageParser` |
| 自检样本里出现「设置」「最近运行的应用」等非微信文字 | 老版本没有按包名过滤窗口；确认 `readWindowTexts(pkg)` 的 `takeIf` 过滤仍在 |
| 读屏记错金额 | `PayPageParser.amountOf` 的裸数字回退规则；页面若有多个裸数字（数量、时间），优先改文案定位而不是放宽位数 |
| 某些交易没记上 | `NotificationParserTest` 里加这条真实文案跑一遍；多半是 `TRANSACTION_KEYWORDS` 没覆盖，或金额写法不匹配 `AMOUNT_WITH_SYMBOL` |
| 金额记错 | `extractAmount` 的 `AMOUNT_CONTEXT_EXCLUSIONS`（把“余额”之类当成了交易金额） |
| 收支方向反了 | `detectDirection`：先看文案是否同时含收/支关键词，再看 `STRONG_INCOME_KEYWORDS` |
| 一笔交易出现两条账单 | `externalKey` 是否为空（解析来源必须是 `notification`）、事件表 `notificationKey` 是否被系统换过 |
| 「无法识别」里堆了很多 | 看事件 `title`/`text`，确认是解析能力不足（改正则）还是本来就该忽略（加 `IGNORED_KEYWORDS`） |
| 补录后仍显示在「无法识别」 | `AddBillViewModel.linkEventIfNeeded` 是否拿到 `linkedEventId`（路由参数 `eventId` 是否为 0） |
| 提醒不来 | ①开关；②`canScheduleExactAlarms`（14+ 默认关闭会降级）；③通知权限 13+；④厂商后台限制；`adb shell dumpsys alarm` 搜 `com.uconomy` |
| 一天收到多条提醒 | `lastRemindDate` 是否写入成功、`shouldNotifyToday` 是否被绕过、是否有第二个闹钟 |
| 提醒点进去落到首页 | `MainActivity.EXTRA_START_ROUTE` 是否传到 `UconomyApp.startRoute`；进程已存在时走的是 `onNewIntent` |

### 13.9 手动验证

```powershell
# 授予通知使用权（免去手点系统设置）
adb shell cmd notification allow_listener com.uconomy/com.uconomy.notification.UconomyNotificationListenerService

# 授予无障碍权限（读屏）；服务名必须与 Manifest 一致
adb shell settings put secure enabled_accessibility_services com.uconomy/com.uconomy.accessibility.PayPageAccessibilityService
adb shell settings put secure accessibility_enabled 1

# 读屏链路的调试日志（只在可调试包输出）
adb logcat -s UconomyAccessibility:D

# 查看提醒闹钟是否排上（搜 com.uconomy）
adb shell dumpsys alarm | Select-String -Pattern "uconomy" -Context 2,2

# 进 doze 验证 setAndAllowWhileIdle 的降级行为
adb shell dumpsys deviceidle force-idle
adb shell dumpsys deviceidle unforce
```

用命令开启无障碍后，系统设置里可能显示为已开启但服务未绑定，重启应用（或重进设置页）触发一次绑定即可。开机广播受系统保护，无法用 `adb shell am broadcast` 伪造，需重启设备验证；应用更新（覆盖安装）等价于 `MY_PACKAGE_REPLACED`。

### 13.10 曾经漏记的原因（已修复并实测通过）

这一节记录一次真实排查的结论，避免后人重走。

**现象**：微信支付后没有生成账单；设置页「通知自检」显示 `已支￥0.01 -> 已存在`。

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

方向判定只认 `付款|支付|消费|扣款|支出|转出|已付`，这条会被判成「无法识别」。
修复：`EXPENSE_KEYWORDS` 增加 `已支`。

**曾经误判的说法**：早期认为「应用在前台时微信不发系统通知」。
实测推翻了它——前台支付确实会产生系统通知（通知栏横幅、手表同步都能看到）。
问题不在"有没有通知"，而在去重键与文案解析。

**读屏链路仍然不可用**（与本问题无关）：微信窗口能拿到，但 `roots=3, children=0`、`texts=0`，
页面内容不进入无障碍树。该项已标为实验，不影响通知链路。

**当前仍存在的限制**：

- 通知必须真的产生（关闭通知权限会读不到；应用被系统停用也会）；
- 文案随微信版本变化，新写法需要往 `NotificationParser` 的词表/正则里补（自检能看到原文）；
- 超过 10 分钟才送达的通知会被 `STALE_NOTIFICATION_WINDOW_MILLIS` 丢弃。

**自查步骤**：支付后回设置页看「通知自检」——

| 自检结果 | 含义 |
| --- | --- |
| `已记账 bill#N` | 正常，去「待归类」处理 |
| `已存在` | 去重命中：确认是不是同一笔被重复推送 |
| `无法识别` | 文案解析不出来，去「无法识别」页补录，并把原文反馈 |
| `判定无关` | 文本没有命中交易关键词 |
| 没有这条通知 | 通知没到达（检查通知使用权、应用是否被系统限制） |

---

## 附：设计书契约对照

| 设计书条目                                                     | 实现位置                                    |
| -------------------------------------------------------------- | ------------------------------------------- |
| 3.1.1 Bill                                                     | `data/model/Bill.kt`                        |
| 3.1.2 Category                                                 | `data/model/Category.kt`                    |
| 3.1.3 Summary / Point / Range                                  | `data/model/{Summary,Point,Range}.kt`       |
| 3.2 weekOf / monthOf / yearOf / pastDays                       | `data/model/TimeRanges.kt`                  |
| 3.3 add / update / delete                                      | `LedgerRepository`                          |
| 3.4 billsBetween / billsOfDay / pendingBills / billById        | `LedgerRepository` + `BillDao`              |
| 3.5 confirmBill                                                | `LedgerRepository`                          |
| 3.6 categories / addCategory / renameCategory / deleteCategory | `LedgerRepository` + `CategoryDao`          |
| 3.7 summary / categoryAmount / trend / Granularity             | `LedgerRepository` + `StatisticsCalculator` |
| 3.8 职责边界                                                   | 后端不格式化、不弹窗、不保存展示状态        |
| 通知自动记账（非设计书条目）                                   | `notification/` + `LedgerRepository.ingestNotification` + 第 13 章 |


