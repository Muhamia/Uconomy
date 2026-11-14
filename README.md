# Uconomy · 记账 App（Compose 前端 + Room 后端）

> 本仓库是一个**纯本地**记账 App：`data/` 是数据层（Room + Repository + Flow），`ui/` 是 Compose 前端。
> 严格遵循 Android 官方 [应用架构指南](https://developer.android.google.cn/topic/architecture?hl=zh-cn)：
> UI 只调用 Repository 的公开函数，不直接碰数据库。
>
> 当前阶段为《5. 项目执行安排》的**第一阶段（传统记账功能）**：6 个 MVP 页面已实现，统计页为占位页面；
> AI 模块（第四章）接口未定义，因此未实现。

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

---

## 1. 这个项目是什么

一个**纯本地**的记账 App，没有 HTTP 服务、没有服务器、不上传任何数据：

| 能力             | 说明                                                     |
| ---------------- | -------------------------------------------------------- |
| 账单增删改查     | 金额、分类、时间、收支方向、备注、来源、状态             |
| 通知自动录入去重 | `externalKey` 全局唯一，重复推送只保留一条               |
| 待归类流程       | 通知录入 → `pending` → 用户归类 → `confirmed` → 参与统计 |
| 分类管理         | 预设分类只读；自定义分类可增删改，改名/删除自动同步账单  |
| 区间查询         | 周 / 月 / 年 / 任意区间 / 某一天，全部 `Flow` 自动刷新   |
| 统计             | 收支合计与结余、饼图分类占比、折线图趋势（自动补齐空桶） |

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

### 3.2 为什么没有 HTTP / 后端服务

Architecture 文档要求数据层作为「唯一可信数据源（SSOT）」暴露给 UI。记账数据只属于本机用户，没有多端同步需求（设计书未要求联网），因此：

- **没有** REST API、没有服务器、没有鉴权——数据不出设备，天然满足隐私要求；
- Repository 的公开函数就是"接口契约"，签名与设计书第 3 章一致；唯一的扩展是按设计书 §2.9 增加了分类 `emoji`（`Category.emoji`、`addCategory` / `updateCategoryEmoji`），其余签名未变；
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
    │   ├── Bill.kt                  # 账单 + source/status 常量
    │   ├── Category.kt              # 分类 + 名称长度/保留名常量
    │   ├── Summary.kt               # 收入、支出、结余
    │   ├── Point.kt                 # 折线图时间桶
    │   ├── Range.kt                 # 左闭右开区间
    │   ├── Granularity.kt           # DAY / WEEK / MONTH
    │   ├── TimeRanges.kt            # weekOf / monthOf / yearOf / pastDays
    │   ├── Money.kt                 # 金额四舍五入（HALF_UP 到分）
    │   └── UconomyException.kt      # InvalidArgument / NotFound / PresetLocked
    ├── local/                       # Room 层
    │   ├── entity/BillEntity.kt
    │   ├── entity/CategoryEntity.kt
    │   ├── entity/Projections.kt    # 统计查询的行投影
    │   ├── dao/BillDao.kt
    │   ├── dao/CategoryDao.kt
    │   ├── Mappers.kt               # Entity ↔ 领域模型
    │   ├── PresetCategories.kt      # 预设分类清单
    │   └── UconomyDatabase.kt       # @Database + 首次建库播种
    └── repository/
        ├── LedgerRepository.kt      # ★ 对外唯一入口
        ├── BillValidator.kt         # 账单校验（纯函数）
        └── StatisticsCalculator.kt  # 趋势分桶（纯函数）
└── ui/                              # Compose 前端（每页 = Screen + ViewModel + Route）
    ├── theme/                       # Material 3 配色与主题
    ├── common/                      # 格式化、MoneyInput、BillRow、DaySectionHeader、分类选择器、饼图/折线图
    ├── navigation/UconomyApp.kt     # 抽屉 + NavHost，集中管理全部路由
    ├── home/                        # 首页：今日/本月汇总、本月分类饼图、7 日趋势、最近账单（筛选/排序）
    ├── bills/                       # 账单：按月切换，列表 / 日历双视图
    ├── pending/                     # 待归类：选择分类后 confirmBill
    ├── addbill/                     # 新增记账：收支切换、分类、金额、时间、备注
    ├── categories/                  # 分类管理：预设只读，自定义可改名/换图标/删除
    ├── stats/                       # 统计页占位
    └── settings/                    # 设置入口

app/src/test/java/com/uconomy/
├── data/model/TimeRangesTest.kt
├── data/repository/
│   ├── RepositoryTestBase.kt            # Robolectric + 内存 Room
│   ├── BillValidatorTest.kt
│   ├── StatisticsCalculatorTest.kt
│   ├── LedgerRepositoryBillTest.kt
│   └── LedgerRepositoryCategoryTest.kt
└── ui/common/
    ├── MoneyInputTest.kt                # 金额输入过滤
    └── FormatTest.kt                    # 金额格式化

app/src/main/AndroidManifest.xml      # 注册 Application 与 MainActivity（竖屏）
app/schemas/                          # Room 导出的 schema 契约快照，随版本一起提交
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
suspend fun confirmBill(id: Long, category: String)
```

- 只对 `pending` 生效；对已确认条目调用**不做修改**（幂等）；
- `category` 必须存在，且方向与该条目的 `isIncome` 一致。

### 5.5 分类管理

```kotlin
fun categories(isIncome: Boolean): Flow<List<Category>>  // sortOrder 升序
suspend fun addCategory(name: String, isIncome: Boolean, emoji: String): Long
suspend fun renameCategory(id: Long, newName: String)
suspend fun updateCategoryEmoji(id: Long, emoji: String)
suspend fun deleteCategory(id: Long): Int                // 返回变为未归类的账单数
```

- 预设分类（`isPreset = true`）改名/删除/换图标抛 `PresetLocked`；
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

---

## 6. 数据模型与数据库设计

### 6.1 领域模型（`data/model`）

| 模型       | 字段                                                                      | 说明                                                         |
| ---------- | ------------------------------------------------------------------------- | ------------------------------------------------------------ |
| `Bill`     | `id, amount, category, time, isIncome, note, source, status, externalKey` | 与设计书 3.1.1 完全一致                                      |
| `Category` | `id, name, isIncome, isPreset, sortOrder, emoji`                          | 在 3.1.2 基础上增加 `emoji`（列表/选择器图标），其余字段不变 |
| `Summary`  | `income, expense` + 计算属性 `balance`                                    | 结余只由此提供                                               |
| `Point`    | `periodStart, income, expense`                                            | 折线图时间桶                                                 |
| `Range`    | `start, end`                                                              | 左闭右开，构造时校验 `start < end`                           |

常量集中在 `Bill` / `Category` 的 `companion object` 里（`STATUS_CONFIRMED`、`SOURCE_NOTIFICATION`、`RESERVED_NAME`…），避免魔法字符串散落。

### 6.2 表结构（Room 导出，`app/schemas/…/2.json` 为当前契约快照）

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
| `emoji`     | TEXT    | NOT NULL | 分类图标，1–2 个 Unicode 码点 |

索引：`UNIQUE(name, isIncome)`（同方向内唯一，跨方向允许同名）、`(isIncome, sortOrder)`（列表查询顺序）。

### 6.3 预设分类播种

`UconomyDatabase` 挂了一个 `RoomDatabase.Callback.onCreate`，在**建表事务内**用 `execSQL` 写入：

- 支出：餐饮、日用、交通、购物、居住、娱乐、医疗、教育、人情、快递（`sortOrder` 0–9）
- 收入：工资、奖金、红包、分红、股票、兼职（`sortOrder` 0–5）

每个预设分类都自带一个 emoji 图标（如餐饮 🍜、交通 🚌、工资 💼），与建表同一事务写入。

不通过 DAO 是因为 `onCreate` 阶段 DAO 尚未就绪；同一事务保证「有表必有分类」，不会出现空分类的中间态。

> 版本 2 起，预设末位分类由「其他」调整为「快递」（支出）/「兼职」（收入）。
> 已有 v1 数据库会通过 `MIGRATION_1_2` 同步改名，并一并更新引用该分类的账单，无需清空数据。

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
| `externalKey` 非空时全局唯一（重复则返回已有 id） | 冲突时 `InvalidArgument`（`update`） |

### 7.2 分类规则

| 规则                                 | 违反时抛出        |
| ------------------------------------ | ----------------- |
| 名称去空格后 1–10 字                 | `InvalidArgument` |
| 同方向内不重名                       | `InvalidArgument` |
| 不能叫「未归类」                     | `InvalidArgument` |
| 预设分类不可改名/删除                | `PresetLocked`    |
| 预设分类不可换图标                   | `PresetLocked`    |
| `emoji` 去空格后 1–2 个 Unicode 码点 | `InvalidArgument` |
| 分类 id 不存在                       | `NotFound`        |
| 账单分类不存在或方向不匹配           | `InvalidArgument` |

### 7.3 异常体系

```kotlin
sealed class UconomyException(message: String) : Exception(message) {
    class InvalidArgument(message: String) : UconomyException(message)  // 入参不合法
    class NotFound(message: String) : UconomyException(message)         // id 不存在
    class PresetLocked(message: String) : UconomyException(message)     // 动预设分类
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

---

## 9. 测试

当前 **89 个用例全部通过**（`TimeRangesTest` 15 / `BillValidatorTest` 15 / `StatisticsCalculatorTest` 6 /
`LedgerRepositoryBillTest` 25 / `LedgerRepositoryCategoryTest` 19 / `MoneyInputTest` 5 / `FormatTest` 4），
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
| `LedgerRepositoryCategoryTest` | 预设分类播种、名称校验、重名与保留名、定向隔离、改名同步账单、删除退回待归类、Flow 自动推送                       |
| `MoneyInputTest`               | 金额输入过滤：只留数字与首个小数点、小数最多两位、整数最多九位、允许 `.` 开头/结尾、纯符号归一化为空串            |
| `FormatTest`                   | 金额千分位与两位小数、负数符号位置、收支正负号、图表金额「万」缩写                                                |

测试策略：

- **纯逻辑**（`BillValidator`、`StatisticsCalculator`、`TimeRanges`）用普通 JUnit，不需要 Android 环境，毫秒级完成；
- **Room 相关**用 **Robolectric + 内存数据库**（`UconomyDatabase.buildInMemory`），在 JVM 上真跑 SQLite，不需要模拟器，也不需要 `connectedAndroidTest`；
- 每个用例独立建库、用完即关，互不污染；
- 时区固定为 `Asia/Shanghai`，避免"换台机器就挂"。

---

## 10. 扩展指南

### 10.1 新增账单字段（例如"账户"）

1. `BillEntity` 加列 → `Bill` 加字段（带默认值以保持向后兼容）；
2. `Mappers.kt` 补字段映射；
3. `UconomyDatabase` 版本号 +1，写 `Migration`：

```kotlin
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN account TEXT NOT NULL DEFAULT ''")
    }
}
```

4. 在 `build()` 里 `.addMigrations(MIGRATION_2_3)`，并把新的 schema JSON 提交。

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

---

## 12. 前端页面（Compose UI）

入口 `MainActivity` → `UconomyApp`（`ModalNavigationDrawer` + `NavHost`），抽屉含首页 / 账单 / 待归类 / 设置；
统计页不在抽屉中，从「设置 → 统计」进入。
每页遵循 `Route（收集事件）→ ViewModel（StateFlow + 一次性 Effect）→ Screen（无状态 Composable）`。

| 页面     | 路由                   | 关键交互                                                                                                                         |
| -------- | ---------------------- | -------------------------------------------------------------------------------------------------------------------------------- |
| 首页     | `home`                 | 今日/本月收、支、结余卡片（上半今日、下半本月）、本月分类饼图（标题行右侧显示本月结余）、近 7 天支出趋势、全部/收入/支出筛选、按时间/金额排序、最近 20 条账单 |
| 账单     | `bills`                | 月份切换与月度汇总、列表/日历双视图、日历支出圆点、点选日期筛选、列表按天分组并显示当日收支小计                                  |
| 待归类   | `pending`              | 按账单的收支方向给出候选分类，选择后调用 `confirmBill`；失败时保留对话框并 Snackbar 提示                                         |
| 新增记账 | `add_bill`             | 支出/收入切换、分类网格（含「新增分类」）、自定义分类回填、金额输入过滤、系统日期+时间选择、备注单行 ≤200 字                     |
| 分类管理 | `categories?isIncome=` | 支出/收入页签、预设分类标「预设分类」且只读、自定义分类标「自定义分类」可改名/换图标/删除；删除提示「账单将变为未归类」          |
| 设置     | `settings`             | 分类管理、统计页入口                                                                                                             |
| 统计     | `stats`                | 占位页面（下一阶段接入 `categoryAmount` / `trend`）                                                                              |

约定：

- UI 不直接访问 Room；图标全部来自 `Category.emoji`，找不到分类时显示「未归类 + ❓」；
- 首页左上角汇总卡片上半为「今日」、下半为「本月」（自然月 1 日至月末），两半各含支出 / 收入 / 结余三行，每行都是文字在上、数字在下；
- 首页分类饼图取可用区域最短边作直径并居中绘制圆环，卡片宽高比变化时仍保持正圆；
- 首页账单列表不按天分组（只取最近 20 条），按天分组与日小计只出现在账单页；
- 金额只做展示格式化（`ui/common/Format.kt`），统计口径仍由 Repository 统一；
- 一次性提示用 Snackbar（页面级）或对话框内联错误（分类表单），状态保留在 ViewModel；
- 单 Activity + Compose，屏幕方向固定为竖屏。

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


