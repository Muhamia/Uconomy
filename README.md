# Uconomy 记账 App 后端服务

面向 Android 记账 App 的后端服务：**自然语言记账 + 通知自动录入 + AI 消费分析 + 主动提醒**。

技术栈：**Python 3.12+ / FastAPI / SQLAlchemy 2.0 / Pydantic v2 / APScheduler / PyJWT**，
默认 SQLite 开箱即用，改一行配置即可切 PostgreSQL。

- 服务端口：**8000**（`HOST=0.0.0.0`，可通过环境变量改）
- 接口前缀：**`/api/v1`**
- 在线文档：`http://127.0.0.1:8000/docs`（Swagger UI）、`/redoc`
- 自动化测试：**56 个用例全部通过**（`pytest`）

---

## 1. 产品能力与后端实现的对应关系

| 产品能力 | 用户看到的样子 | 后端实现 | 主要接口 |
|---|---|---|---|
| 手动自然语言记账 | 输入「昨天跟老王吃饭268,AA」→ 弹出「餐饮 ¥134」→ 确认入库 | AI 引擎解析（大模型 + 中文规则双引擎）→ **预览表**暂存 → 用户确认后落账单 | `POST /previews/parse`、`POST /previews/{id}/confirm` |
| 自动录入 | 读取微信/支付宝支付通知 → 晚上一键归类 | 客户端脱敏上报通知文本 → 服务端抽金额/商户/时间并猜分类 → 待归类表 → 批量归类 | `POST /notifications/ingest`、`GET /notifications/pending`、`POST /notifications/bulk` |
| 周/月/年 AI 总结 | 「本周比上周多花了 320 元，餐饮占 46%」 | 聚合统计 + 环比 + 预算状态 + 文案生成 | `GET /analysis/summary` |
| 超支归因 | 「为什么这个月超支？」→「房租涨了、外卖多点了 12 次」 | 分类增量对比 + 大额/高频异常检测 + 归因文案 | `GET /analysis/attribution` |
| 后悔度调查 | 一周后问「这笔 899 的耳机后悔吗？」 | 定时任务扫描满 N 天的大额消费生成问卷；填写后沉淀为购买提示样本 | `GET/POST /proactive/regret-surveys*`、`GET /proactive/purchase-hint` |
| 漏记提醒 | 每晚 21:00「今天还没记账，餐饮平时每天 1.2 笔」 | 按用户 28 天习惯计算期望笔数，今日为 0 则命中提醒 | `GET /proactive/daily-check` |
| 省钱建议 | 「本月奶茶 14 次共 210 元，建议设月预算 150」 | 大额消费 + 高频小额 + 订阅类 + 预算超额规则 | `GET /proactive/saving-tips` |
| 预算管理 | 分类月度预算 + 使用率进度条 | 预算 upsert + 实时已用金额核算 | `GET/PUT/DELETE /budgets` |

---

## 2. 快速开始

```powershell
# 1. 创建虚拟环境（可选）
python -m venv .venv; .\.venv\Scripts\Activate.ps1

# 2. 安装依赖
pip install -r requirements.txt

# 3. 配置环境变量（不配置也能跑，走默认值 + 规则引擎）
Copy-Item .env.example .env

# 4. 启动服务
python main.py
# 或：uvicorn main:app --host 0.0.0.0 --port 8000 --reload
```

启动后：

```powershell
# 健康检查
Invoke-RestMethod http://127.0.0.1:8000/api/v1/health

# AI 引擎状态（有 key 走大模型，否则规则引擎）
Invoke-RestMethod http://127.0.0.1:8000/api/v1/meta/ai

# 跑测试
python -m pytest
```

> **无需任何 API Key 也能完整演示所有功能**：未配置 `AI_API_KEY` 时自动降级为内置中文规则引擎（`engine="rule"`）。

---

## 3. 目录结构

```
uconomy/
├── main.py                     # 应用入口：FastAPI 实例、CORS、异常处理、日志中间件、lifespan
├── requirements.txt
├── pytest.ini
├── .env.example                # 全部可配项及说明
├── app/
│   ├── core/                   # 基础设施（与业务无关）
│   │   ├── config.py           # pydantic-settings 配置单例，字段名即环境变量名
│   │   ├── database.py         # Engine/SessionLocal/get_db/init_db（SQLite 自动开 WAL）
│   │   ├── security.py         # scrypt 密码哈希 + JWT 签发/解析
│   │   ├── exceptions.py       # ErrorDef / ErrorCode 错误码表 / AppException
│   │   ├── response.py         # ok()/paginated()/fail() 统一响应封装
│   │   ├── timeutil.py         # UTC 存储约定、时区换算、day/week/month/year 周期计算
│   │   └── scheduler.py        # APScheduler 两个每日任务（后悔度调查、漏记检查）
│   ├── models/                 # SQLAlchemy 2.0 ORM（Mapped/mapped_column）
│   ├── schemas/                # Pydantic v2 请求/响应契约
│   ├── ai/                     # AI 能力层（可替换）
│   │   ├── base.py             # 抽象基类 + 数据结构（CategoryOption/ParseOutcome）
│   │   ├── rules.py            # 中文规则引擎（离线可用，兜底 & 成本控制）
│   │   ├── llm.py              # OpenAI 兼容大模型客户端（httpx，含重试/超时）
│   │   ├── prompts.py          # 结构化 Prompt 模板
│   │   └── engine.py           # 编排：LLM 优先 → 规则兜底 → 结果校验
│   ├── services/               # 业务逻辑层（事务边界在这里）
│   └── api/
│       ├── deps.py             # 依赖注入：当前用户、分页、周期参数
│       ├── errors.py           # 全局异常处理器 + 请求日志中间件
│       └── v1/                 # 路由层（只做参数校验 + 调用 service + 组装响应）
└── tests/                      # pytest（56 个用例）
    ├── conftest.py             # 独立测试库 + 用户夹具（导入前注入环境变量）
    ├── test_ai_rules.py        # 规则引擎单测（不依赖 DB）
    ├── test_auth.py            # 注册/登录/刷新/改密/鉴权
    ├── test_previews.py        # 自然语言解析 → 预览 → 确认
    ├── test_transactions.py    # 账单 CRUD/过滤/分页/越权
    ├── test_notifications.py   # 通知录入/去重/归类/忽略
    ├── test_analysis.py        # 汇总/环比/归因/趋势/分类占比
    ├── test_proactive.py       # 后悔度调查/购买提示/漏记提醒/省钱建议
    └── test_budget.py          # 分类管理 + 预算 upsert
```

---

## 4. 架构设计

### 4.1 分层与依赖方向

```
Controller (app/api/v1)      参数校验、鉴权、组装统一响应        ─┐
        ↓                                                      │
Service (app/services)       业务规则、事务边界、跨表编排         │ 依赖单向向下
        ↓                                                      │
AI 能力 (app/ai)             解析/文案生成，可替换实现            │
        ↓                                                      │
Repository (SQLAlchemy)      查询封装（models + select 语句）    ─┘
        ↓
Infrastructure（SQLite/PG、调度器、大模型 HTTP）
```

- **Controller 不含业务逻辑**：只做 Pydantic 校验 → 调 service → `ok(...)`。
- **事务边界在 service**：批量操作使用 `commit=False` 组合，最后统一提交，避免半成功。
- **AI 层可替换**：`app/ai/base.py` 定义协议，`engine.py` 负责编排；换模型/换供应商只改 `llm.py`。

### 4.2 关键设计决策

| 决策 | 原因 |
|---|---|
| **两阶段记账**（解析 → 预览 → 确认） | AI 结果有不确定性，必须让用户可改；预览落库带 TTL（默认 30 分钟）与状态机 `pending/confirmed/cancelled/expired`，支撑"退出 App 再回来"与幂等确认 |
| **双引擎 AI**（大模型 + 规则） | 有 key 用大模型（理解力强），无 key/超时/额度耗尽自动降级规则引擎，离线可演示、单次成本可控、可用性不受第三方波动影响 |
| **数据库统一存 UTC（naive）** | 跨时区正确性；用户时区只用于"今天/本周"的边界计算，换算集中在 `timeutil` |
| **统一响应信封** | Android 端只写一处解析逻辑：`{code, message, data, timestamp}`，分页统一 `{items,total,page,size,totalPages}` |
| **错误码 = HTTP 状态码 + 业务码** | HTTP 语义给网关/监控，业务码 `40001/40904` 给客户端做精确文案与分支 |
| **越权防护在 service 层** | 所有查询强制带 `user_id` 条件，删改前校验归属，返回 404/403 而非静默成功 |
| **通知上报幂等** | 客户端可能重复上报（网络重试），用 `(user_id, 指纹)` 去重，重复上报计入 `duplicated` |

### 4.3 数据流：一句话记账

```
客户端文本 ──▶ POST /previews/parse
                 ├─ 取用户分类作为候选（含关键词）
                 ├─ AIEngine.parse_expense_text
                 │     ├─ LLM（JSON 结构化输出，schema 校验失败即弃用）
                 │     └─ rules.parse_text（分句、金额、AA 分摊、日期、商户、分类关键词）
                 ├─ 生成 ParsePreview（items / warnings / expires_at）
                 └─ 返回 previewId + 解析结果（engine 标记来源）
       ──▶ 用户改金额/分类（可选）
       ──▶ POST /previews/{id}/confirm  → 事务批量写 Transaction → 状态 confirmed
```

---

## 5. 数据模型

| 表 | 说明 | 关键字段 |
|---|---|---|
| `users` | 用户 | `email`(唯一)、`password_hash`、`timezone`、`reminder_hour`、`currency`、`device_token`、软删除 `deleted_at` |
| `categories` | 分类（注册时自动播种默认分类） | `name`、`kind`(expense/income)、`icon`、`color`、`keywords`(JSON)、`sort_order`、`is_system` |
| `transactions` | 账单 | `type`、`amount`、`original_amount`(AA 前金额)、`category_id`、`occurred_at`、`merchant`、`note`、`source`(manual/ai/auto)、`raw_text`、`meta`(JSON)、`is_deleted` |
| `pending_notifications` | 待归类通知（自动录入） | `package_name`、`app_label`、`content`、`amount`、`merchant`、`occurred_at`、`status`(pending/categorized/ignored)、`fingerprint`(去重)、`suggested_category_id`、`confidence` |
| `parse_previews` | AI 解析预览 | `id`(UUID 字符串)、`raw_text`、`engine`、`items`(JSON)、`warnings`、`status`、`expires_at`、`transaction_ids`(JSON) |
| `budgets` | 分类/总预算 | `period`(YYYY-MM)、`category_id`(NULL=总预算)、`amount`，唯一键 `(user, period, category)` |
| `regret_surveys` | 后悔度调查 | `transaction_id`、`due_at`、`asked_at`、`answered_at`、`level`(1-5)、`note`、`source` |
| `device_tokens` | 推送 Token 预留 | `token`、`platform`、`is_active` |

约定：所有表含 `created_at` / `updated_at` 审计字段；金额统一 `Numeric(12, 2)`，出参转 float 保留两位。

**切换 PostgreSQL**：

```env
DATABASE_URL=postgresql+psycopg://uconomy:password@127.0.0.1:5432/uconomy
```

（安装 `psycopg[binary]` 即可，代码零改动。）

---

## 6. 接口总览

统一前缀 `/api/v1`。除 `/auth/*`、`/health`、`/meta/ai` 外均需请求头 `Authorization: Bearer <accessToken>`。

### 6.1 认证 `/auth`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/auth/register` | 注册，返回用户 + 双 Token，并自动创建默认分类 |
| POST | `/auth/login` | 登录 |
| POST | `/auth/refresh` | 用 refreshToken 换新双 Token |
| POST | `/auth/logout` | 登出（无状态 JWT：客户端丢弃本地 Token，接口用于埋点/以后加黑名单） |

```http
POST /api/v1/auth/register
{ "email": "a@b.com", "username": "小明", "password": "pass1234", "nickname": "小明", "timezone": "Asia/Shanghai" }
```

```json
// 201
{ "code": 201, "message": "注册成功",
  "data": { "user": { "id": 1, "email": "a@b.com", "username": "小明", "nickname": "小明",
                     "timezone": "Asia/Shanghai", "reminderHour": 21, "currency": "CNY" },
            "tokens": { "tokenType": "Bearer", "accessToken": "eyJ...", "refreshToken": "eyJ...", "expiresIn": 86400 } },
  "timestamp": "2026-11-11T12:00:00Z" }
```

Token 策略：access 默认 1440 分钟、refresh 30 天；access 过期返回 **401 / 40102**，客户端应静默调 `/auth/refresh` 重试一次。

### 6.2 用户 `/users`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/users/me` | 当前用户资料 |
| PATCH | `/users/me` | 改昵称 / 时区 / 提醒小时 / 币种 |
| POST | `/users/me/password` | 改密码（校验原密码） |
| POST | `/users/me/device-token` | 登记推送 Token（**推送通道预留**） |
| DELETE | `/users/me` | 注销（软删除） |

### 6.3 分类 `/categories`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/categories?kind=expense` | 分类列表（可过滤支出/收入） |
| POST | `/categories` | 新建分类（`name`、`kind`、`icon`、`color`、`keywords`、`sort_order`） |
| PATCH | `/categories/{id}` | 修改分类 |
| DELETE | `/categories/{id}` | 删除（系统分类 40903；有账单 40902） |

`keywords` 会被规则引擎用于关键词匹配与"通知自动分类"。

### 6.4 自然语言记账 `/previews`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/previews/parse` | 解析一句话 → 预览（**不写账单**） |
| GET | `/previews/{id}` | 查看预览（过期自动置 `expired`） |
| POST | `/previews/{id}/confirm` | 确认入库（可带用户修改后的 items） |
| POST | `/previews/{id}/cancel` | 取消预览 |

```http
POST /api/v1/previews/parse
{ "text": "昨天跟老王吃饭268,AA", "default_type": "expense", "timezone": "Asia/Shanghai" }
```

```json
// 201
{ "code": 201, "message": "解析成功",
  "data": {
    "previewId": "1491326d-10ee-4d99-a4ce-952fb11b3809",
    "engine": "rule",
    "rawText": "昨天跟老王吃饭268,AA",
    "status": "pending",
    "items": [{
      "type": "expense", "amount": 134.0, "originalAmount": 268.0, "currency": "CNY",
      "categoryId": 1, "categoryName": "餐饮",
      "occurredAt": "2026-11-10T04:00:00Z",
      "merchant": "老王", "note": "昨天跟老王吃饭268",
      "confidence": 0.78,
      "meta": { "split": "AA/对半分摊", "heads": 2 }
    }],
    "warnings": [],
    "expiresAt": "2026-11-11T12:30:00Z"
  } }
```

确认（可只改部分字段，未传的沿用解析结果）：

```http
POST /api/v1/previews/{previewId}/confirm
{ "items": [ { "amount": 134, "categoryId": 1, "merchant": "老王" } ] }
```

返回 201 + `TransactionOut[]`。**支持部分字段覆盖**：只传 `amount` 时，分类/时间/商户/AA 原金额自动沿用解析结果（按数组下标与解析条目合并），未传或传 `null` 的字段不会被清空。重复确认返回 **409 / 40904**；预览过期返回 **404 / 40403**。

### 6.5 通知自动录入 `/notifications`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/notifications/ingest` | 客户端上报通知文本（**脱敏**：只传 app 包名 + 文案） |
| GET | `/notifications/pending?status=pending&date=&limit=` | 待归类列表（含建议分类与置信度） |
| POST | `/notifications/{id}/categorize` | 归类 → 生成账单（`source="auto"`） |
| POST | `/notifications/{id}/ignore` | 忽略（如转账、退款、营销短信） |
| POST | `/notifications/bulk` | 批量归类 / 批量忽略 |

```http
POST /api/v1/notifications/ingest
{ "items": [ { "package_name": "com.tencent.mm", "app_label": "微信", "title": "微信支付",
               "content": "微信支付凭证：您向星巴克咖啡支付￥32.00，余额￥120.00",
               "posted_at": "2026-11-11T09:30:00Z" } ] }
```

```json
// 201
{ "code": 201, "message": "已接收 1 条通知",
  "data": { "accepted": 1, "duplicated": 0, "skipped": 0,
            "items": [ { "id": 1, "amount": 32.0, "merchant": "星巴克咖啡",
                         "suggestedCategoryId": 1, "confidence": 0.95 } ] } }
```

解析规则要点：
- **排除余额/额度**：「支付 32 元，余额 120 元」取 **32**（`_RE_BALANCE_CTX`）；
- **支付动词优先**：紧跟"支付/付款/消费/扣款"的金额优先成为主金额；
- **收支判定**：含 支付/付款/消费/扣款/已付 且不含 退款/退回 → 一律 `expense`（避免把"收款方"误判为收入）；
- **幂等去重**：同一 `(用户, 包名, 文案, 时间)` 指纹只入库一次，重复上报进 `duplicated`。

### 6.6 账单 `/transactions`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/transactions` | 列表，支持 `period/date/start/end/type/categoryId/keyword/source/minAmount/maxAmount/sort/page/size` |
| POST | `/transactions` | 手动新增（`source="manual"`） |
| GET | `/transactions/{id}` | 详情 |
| PATCH | `/transactions/{id}` | 修改（金额/分类/时间/商户/备注/类型） |
| DELETE | `/transactions/{id}` | 软删除 |

```json
// 分页返回
{ "code": 200, "message": "查询成功",
  "data": { "items": [ { "id": 12, "type": "expense", "amount": 25.0, "originalAmount": null,
                         "currency": "CNY", "categoryId": 3, "categoryName": "交通",
                         "merchant": "滴滴", "note": null,
                         "occurredAt": "2026-11-11T02:00:00Z", "source": "manual",
                         "createdAt": "2026-11-11T02:00:03Z" } ],
            "total": 1, "page": 1, "size": 20, "totalPages": 1 } }
```

### 6.7 分析 `/analysis`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/analysis/summary?period=month&date=2026-11` | AI 总结（总额/笔数/日均/分类占比/环比/预算状态/文案） |
| GET | `/analysis/attribution?period=month&date=2026-11` | 超支归因（驱动因素 + 文案） |
| GET | `/analysis/trends?period=month&limit=6` | 近 N 期趋势点 |
| GET | `/analysis/categories?period=month&type=expense` | 分类占比统计 |

`period` ∈ `day | week | month | year`；`date` 传对应形态（`2026-11-11` / `2026-11` / `2026`），不传则取当前周期。

`summary` 返回字段：

| 字段 | 说明 |
|---|---|
| `period` / `label` / `start` / `end` | 周期与起止（UTC ISO8601） |
| `totalExpense` / `totalIncome` / `net` | 支出 / 收入 / 结余 |
| `transactionCount` / `avgDailyExpense` / `maxExpense` | 笔数 / 日均支出 / 最大单笔 |
| `byCategory[]` | `categoryId / categoryName / amount / count / ratio / avgAmount` |
| `comparison` | `prevExpense / expenseChange / expenseChangeRatio`（同长度上一周期对比） |
| `budget` | `totalBudget / used / usageRatio / exceeded / remaining` |
| `narrative` / `engine` | 总结文案与来源引擎 |

```json
// GET /analysis/attribution?period=month&date=2026-11
{ "code": 200, "message": "查询成功",
  "data": { "period": "month", "label": "2026-11",
            "totalExpense": 1600.0, "prevExpense": 100.0,
            "changeAmount": 1500.0, "changeRatio": 15.0,
            "drivers": [
              { "type": "category", "title": "餐饮", "detail": "较上期增加 ¥1500.00（1500%）", "impactAmount": 1500.0 },
              { "type": "large", "title": "餐饮", "detail": "2026-11-10 在「老王」单笔 ¥900.00", "impactAmount": 900.0 }
            ],
            "narrative": "2026-11支出 ¥1600.00，比上期增加 ¥1500.00。主要变化：餐饮（…）",
            "engine": "rule" } }
```

`engine` 为 `llm` 表示文案/解析来自大模型，`rule` 表示内置规则引擎。

### 6.8 主动提醒 `/proactive`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/proactive/regret-surveys?status=pending` | 待填写/全部调查 |
| POST | `/proactive/regret-surveys/refresh` | 立即补生成（定时任务每天也会跑） |
| POST | `/proactive/regret-surveys/{id}/answer` | 填写（`level` 1-5，`note` 可选） |
| GET | `/proactive/purchase-hint?categoryId=&merchant=&amount=&windowDays=` | 下次买同类前的提示（基于历史后悔样本） |
| GET | `/proactive/daily-check?date=` | 漏记检查（定时任务每晚 21:00 也跑） |
| GET | `/proactive/saving-tips?period=month` | 省钱建议 |

```json
// GET /proactive/purchase-hint?categoryId=3
{ "code": 200, "message": "查询成功",
  "data": { "warn": true, "level": "high",
            "message": "你在「购物」买过 2 笔，其中 2 笔表示后悔，平均后悔度 3.0/5，建议再等 24 小时。",
            "samples": 2, "avgRegret": 3.0, "regretRate": 1.0, "categoryId": 3, "merchant": null } }
```

```json
// GET /proactive/daily-check?date=2026-11-11
{ "code": 200, "message": "查询成功",
  "data": { "date": "2026-11-11", "checkedAt": "2026-11-11T14:28:44Z",
            "reminders": [
              { "categoryId": 16, "categoryName": "餐饮",
                "message": "今天还没有「餐饮」的记录，按你的习惯一般会有 1.2 笔，是不是漏记了？",
                "expectedCount": 1.2, "actualCount": 0 }
            ],
            "summary": "今天有 1 个分类的记录明显少于你的习惯，可能漏记了。" } }
```

无提醒时 `reminders: []`，`summary: "今天的记账比较完整，或者本来就没有这类支出。"`（客户端据此决定是否弹窗，避免打扰）。

```json
// GET /proactive/saving-tips?period=month
{ "code": 200, "message": "查询成功",
  "data": { "period": "month", "label": "2026-11", "totalExpense": 1634.0,
            "tips": [ { "type": "large_amount", "title": "大额消费提醒：¥1,500.00",
                        "detail": "2026-11在「其他」有一笔 ¥1,500.00（老王）。如果这笔不是刚需，下次可以先放购物车冷静 24 小时。",
                        "severity": "warning", "savingEstimate": 750.0, "categoryId": 25 } ],
            "engine": "rule" } }
```

`saving-tips` 的 `type` 取值：`large_amount`（大额单笔）、`high_frequency`（高频小额，如奶茶 14 次）、`subscription`（订阅/自动续费）、`regret`（该分类历史后悔度高）、`budget`（预算将超或已超，也用作"没发现问题"的收尾提示）；`severity` ∈ `info/warning/critical`。

### 6.9 预算 `/budgets`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/budgets?period=2026-11` | 预算列表（含 `used` / `usageRatio` / `exceeded`） |
| PUT | `/budgets` | 新建或更新（`period` + `categoryId`(NULL=总预算) + `amount`），**幂等 upsert** |
| DELETE | `/budgets/{id}` | 删除 |

### 6.10 健康与元信息

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 存活探针（K8s/Nginx 用） |
| GET | `/meta/ai` | 当前 AI 引擎状态（是否配置大模型、模型名、降级状态） |

---

## 7. 统一响应与错误码

### 7.1 响应信封

```json
{ "code": 200, "message": "操作成功", "data": {}, "timestamp": "2026-11-11T12:00:00Z" }
```

参数校验失败时带字段级明细：

```json
{ "code": 40000, "message": "请求参数不合法",
  "errors": [ { "field": "amount", "message": "金额必须大于 0" } ],
  "timestamp": "2026-11-11T12:00:00Z" }
```

### 7.2 错误码表

| HTTP | code | 含义 |
|---|---|---|
| 400 | 40000 | 请求参数不合法 |
| 400 | 40001 | 原密码不正确 |
| 400 | 40002 | 时间范围参数不合法（period/date） |
| 400 | 40003 | 金额必须大于 0 |
| 400 | 40004 | 分类不存在或不属于当前用户 |
| 401 | 40100 | 未认证（缺少/畸形 Token） |
| 401 | 40101 | 邮箱或密码错误 |
| 401 | 40102 | Token 已过期（客户端应刷新） |
| 401 | 40103 | Token 无效 |
| 403 | 40300 | 无权访问该资源 |
| 404 | 40400 | 资源不存在 |
| 404 | 40402 | 账单不存在 |
| 404 | 40403 | 预览不存在或已过期 |
| 404 | 40404 | 待归类通知不存在 |
| 404 | 40405 | 调查不存在 |
| 404 | 40406 | 预算不存在 |
| 409 | 40900 | 邮箱已被注册 |
| 409 | 40901 | 同名分类已存在 |
| 409 | 40902 | 分类下仍有账单，无法删除 |
| 409 | 40903 | 系统内置分类不可修改/删除 |
| 409 | 40904 | 预览已确认或已取消 |
| 409 | 40905 | 该调查已填写 |
| 422 | 42200 | AI 无法从文本中识别出金额 |
| 422 | 42201 | AI 返回结果不可解析（已降级） |
| 429 | 42900 | 请求过于频繁 |
| 501 | 50100 | 功能预留，尚未开放 |
| 500 | 50000 | 服务端内部错误 |
| 502 | 50200 | 上游依赖（大模型）错误 |

---

## 8. AI 引擎

### 8.1 双引擎编排（`app/ai/engine.py`）

```
parse_expense_text(text)
  ├─ settings.ai_ready? ──否──▶ rules.parse_text()            → engine="rule"
  └─ 是 ──▶ llm.chat_json(prompt) → 校验 schema/金额/分类 ──失败──▶ rules.parse_text()（记 warning）
                                    └─成功──▶ engine="llm"
```

- **大模型侧**：`AI_BASE_URL` 兼容 OpenAI 协议，可直接指向 DeepSeek / 通义千问 / vLLM / Ollama；强制 JSON 输出并做严格校验，任何异常都不阻断主流程。
- **规则侧**（`rules.py`）覆盖：金额（阿拉伯/中文/带单位/带符号）、AA 与人数分摊、相对日期（昨天/上周三/上个月5号）、商户、收支类型、关键词分类、余额干扰排除。
- **可观测**：响应体 `engine` 字段 + `GET /meta/ai` + 日志，便于线上判断降级比例。

### 8.2 接入真实大模型

```env
AI_ENABLED=true
AI_BASE_URL=https://api.deepseek.com/v1
AI_API_KEY=sk-xxxx
AI_MODEL=deepseek-chat
```

### 8.3 扩展点

| 想做的事 | 改哪里 |
|---|---|
| 换模型/加供应商专属参数 | `app/ai/llm.py`（`chat_json`） |
| 加解析能力（刷卡账单截图 OCR 结果、语音转写文本） | 新增 `app/ai/xxx.py`，在 `engine.py` 编排 |
| 调整 Prompt / 输出字段 | `app/ai/prompts.py` + `app/schemas/ai.py` |
| 纯离线部署 | `AI_ENABLED=false`，只用规则引擎 |

## 9. 定时任务

由 APScheduler 在进程内运行（`ENABLE_SCHEDULER=true` 时随应用启动），时区取 `SCHEDULER_TIMEZONE`：

| 任务 | 触发 | 行为 |
|---|---|---|
| `regret_survey_job` | 每天 **10:00** | 扫描所有活跃用户，为"满 `REGRET_SURVEY_DELAY_DAYS`(7) 天、金额 ≥ `REGRET_SURVEY_MIN_AMOUNT`(100)、尚未调查"的支出生成问卷（幂等） |
| `daily_check_job` | 每天 **`DAILY_CHECK_HOUR`(21):00** | 按用户 28 天消费习惯计算期望笔数，今日为 0 且历史日均 ≥ `MISSED_RECORD_MIN_AVG_COUNT`(0.5) 则命中提醒并写入日志/推送占位 |

两个任务都是**逐用户独立事务**：单个用户异常只 `rollback` 该用户，不影响整体。

> 多副本部署时请关闭进程内调度（`ENABLE_SCHEDULER=false`）并改用外部调度（K8s CronJob 调 `POST /proactive/regret-surveys/refresh` 等接口），避免重复执行。

---

## 10. 配置项（环境变量）

| 变量 | 默认值 | 说明 |
|---|---|---|
| `ENV` / `DEBUG` | `dev` / `true` | 环境标识、调试开关 |
| `HOST` / `PORT` | `0.0.0.0` / `8000` | **服务监听地址与端口（预留，可自由改）** |
| `API_V1_PREFIX` | `/api/v1` | 接口前缀 |
| `DATABASE_URL` | `sqlite:///./uconomy.db` | 数据库连接串 |
| `JWT_SECRET` | 占位值 | **生产必须替换为随机长串** |
| `JWT_ALGORITHM` | `HS256` | 签名算法 |
| `ACCESS_TOKEN_EXPIRE_MINUTES` | `1440` | accessToken 有效期（分钟） |
| `REFRESH_TOKEN_EXPIRE_DAYS` | `30` | refreshToken 有效期（天） |
| `AI_ENABLED` | `true` | AI 总开关 |
| `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL` | OpenAI 兼容 | 大模型接入；`AI_API_KEY` 为空则走规则引擎 |
| `AI_TIMEOUT` / `AI_MAX_RETRIES` | `20` / `2` | 大模型调用超时与重试 |
| `PREVIEW_TTL_MINUTES` | `30` | 解析预览有效期 |
| `DEFAULT_TIMEZONE` | `Asia/Shanghai` | 默认时区 |
| `ENABLE_SCHEDULER` / `SCHEDULER_TIMEZONE` | `true` / `Asia/Shanghai` | 定时任务开关与时区 |
| `REGRET_SURVEY_DELAY_DAYS` / `REGRET_SURVEY_MIN_AMOUNT` | `7` / `100` | 后悔度调查触发条件 |
| `DAILY_CHECK_HOUR` / `MISSED_RECORD_MIN_AVG_COUNT` | `21` / `0.5` | 漏记提醒触发条件 |
| `CORS_ORIGINS` | `*` | 跨域白名单（逗号分隔） |

---

## 11. 测试

```powershell
python -m pytest            # 全量
python -m pytest tests/test_ai_rules.py -v    # 只跑规则引擎
```

现状：**56 passed**。覆盖范围：

| 测试文件 | 覆盖点 |
|---|---|
| `test_ai_rules.py` | 全角归一化、余额干扰排除、AA 分摊、商户/收支/中文数字、分句多笔 |
| `test_auth.py` | 注册（默认分类播种）、重名冲突、弱密码、登录/刷新、未认证、改资料与改密 |
| `test_previews.py` | AA 解析、收入识别、空文本、无金额（422）、确认落库、重复确认（409）、人工改写、取消后确认 |
| `test_transactions.py` | 新增/详情、金额校验、类型+分类+关键字过滤、分页排序、修改、软删除、**跨用户越权** |
| `test_notifications.py` | 支付通知金额提取、退款/聊天文本过滤、重复上报幂等、归类成账单、忽略、批量忽略 |
| `test_analysis.py` | 月度汇总、环比、day/week/year、非法 period、归因驱动、趋势、分类占比 |
| `test_proactive.py` | 大额调查生成与幂等、小额排除、填写调查、购买提示命中、漏记提醒、省钱建议 |
| `test_budget.py` | 分类增删改与重名、预算 upsert 与使用率/超额、默认当月、总预算 |

测试要点：`tests/conftest.py` 在**导入应用前**注入 `DATABASE_URL`/`ENABLE_SCHEDULER=false`/`AI_API_KEY=`，保证使用独立测试库且结果可复现（不依赖外网与大模型）。

---

## 12. 部署

### 12.1 直接运行

```powershell
# 开发（自动重载）
uvicorn main:app --host 0.0.0.0 --port 8000 --reload

# 生产（Linux 多进程，注意 ENABLE_SCHEDULER 只在一个进程/实例开启）
uvicorn main:app --host 0.0.0.0 --port 8000 --workers 4
```

### 12.2 Docker

```dockerfile
FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY . .
EXPOSE 8000
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000"]
```

```powershell
docker build -t uconomy-api .
docker run -d -p 8000:8000 -v ${PWD}/data:/app/data `
  -e DATABASE_URL="sqlite:////app/data/uconomy.db" `
  -e JWT_SECRET="<随机长串>" -e AI_API_KEY="<key>" uconomy-api
```

### 12.3 生产检查清单

- [ ] `JWT_SECRET` 换成 32 字节以上随机串，`ENV=prod`、`DEBUG=false`
- [ ] 换 PostgreSQL 并配置连接池上限（`DATABASE_URL` + `pool_size`）
- [ ] `CORS_ORIGINS` 收敛为实际域名（原生 App 不受 CORS 限制）
- [ ] 前置 Nginx/网关做 HTTPS、限流（关键接口 429）
- [ ] 反向代理透传 `X-Request-ID`，日志中已带 `reqId` 便于链路排查
- [ ] 监控：`/api/v1/health` 存活探针、P99 延迟、5xx 比例、AI 降级比例（`engine=rule` 占比）
- [ ] 多副本时关闭进程内调度，改用外部定时触发

---

## 13. Android 对接说明

### 13.1 基础配置

```kotlin
object Api {
    // 真机调试：电脑局域网 IP；模拟器访问宿主机用 10.0.2.2
    const val BASE_URL = "http://10.0.2.2:8000/api/v1/"
    const val PREFIX = "/api/v1"
}
```

`expo`/Android 9+ 需要允许明文流量（仅调试）：`android:usesCleartextTraffic="true"` 或配 `network_security_config`。

### 13.2 统一响应与拦截器

```kotlin
data class ApiEnvelope<T>(val code: Int, val message: String?, val data: T?)
data class PageData<T>(val items: List<T>, val total: Int, val page: Int, val size: Int, val totalPages: Int)

// 认证拦截器：自动带 Token；40102 时刷新一次并重放请求
class AuthInterceptor(private val tokens: TokenStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request().newBuilder()
            .header("Authorization", "Bearer ${tokens.access}")
            .build()
        val resp = chain.proceed(req)
        if (resp.code == 401) {
            val body = resp.peekBody(4096).string()
            if (body.contains("40102") && tokens.refreshOnce()) {   // 保证并发只刷新一次
                resp.close()
                return chain.proceed(chain.request().newBuilder()
                    .header("Authorization", "Bearer ${tokens.access}").build())
            }
        }
        return resp
    }
}
```

### 13.3 一句话记账（核心流程）

```kotlin
// 1) 解析
val parse: ParsePreview = api.parse(ParseTextRequest(text = input)).data!!
// 2) 用户可改（金额/分类/时间），确认
val txs: List<Transaction> = api.confirm(parse.previewId,
        ConfirmPreviewRequest(items = parse.items.map { it.copy(amount = it.amount) })).data!!
```

要点：
- `engine == "llm"` 时置信度通常更高；`confidence` 可用于 UI 高亮"需要确认"的字段。
- 预览有 TTL（`expiresAt`），超时确认会返回 `40403`，此时应提示重新解析。
- 确认接口**幂等**：重复点击返回 `40904`，客户端按"已成功"处理即可。

### 13.4 通知自动录入（NotificationListenerService）

```kotlin
override fun onNotificationPosted(sbn: StatusBarNotification) {
    val pkg = sbn.packageName
    if (pkg !in setOf("com.tencent.mm", "com.eg.android.AlipayGphone")) return
    val extras = sbn.notification.extras
    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    val text  = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return

    // 只在设备端做最小化脱敏：仅上报包名 + 标题 + 正文，不上报账号/余额等敏感信息
    repo.enqueue(NotificationIngestItem(package_name = pkg, app_label = "微信",
        title = title, content = text, posted_at = Instant.ofEpochMilli(sbn.postTime).toString()))
}
```

- 建议**本地攒批**（如 10 条或 5 分钟）后调 `POST /notifications/ingest`，重复上报是安全的（服务端指纹去重）。
- 晚上展示 `GET /notifications/pending` 列表，用户勾选后调 `POST /notifications/bulk` 一次归类。
- 只上报支付类 app；聊天/营销内容由服务端规则过滤（`skipped`）。

### 13.5 主动提醒

| 场景 | 调用 |
|---|---|
| 打开 App 检查是否有待填问卷 | `GET /proactive/regret-surveys?status=pending` |
| 用户填完问卷 | `POST /proactive/regret-surveys/{id}/answer` |
| 进入某分类详情/准备下单 | `GET /proactive/purchase-hint?categoryId=..&merchant=..`，`warn=true` 时弹提示 |
| 每晚推送前自检 | `GET /proactive/daily-check` |
| 月报页 | `GET /analysis/summary?period=month` + `GET /proactive/saving-tips` |

推送通道目前是**占位实现**（`app/core/scheduler.py::_push`）：客户端用 `POST /users/me/device-token` 登记 FCM/厂商 token，接入推送 SDK 后替换 `_push` 即可。

---

## 14. 扩展点一览（预留接口 / 易改点）

| 扩展方向 | 预留位置 |
|---|---|
| 推送通道（FCM/个推/APNs） | `app/core/scheduler.py::_push`、`device_tokens` 表、`POST /users/me/device-token` |
| 多币种/汇率 | `Transaction.currency`、`original_amount`、`User.currency` 已就位，加汇率表 + 换算函数即可 |
| 信用卡账单导入 | 新增 `app/services/import_service.py`，走同一 `transaction_service.create_transaction` |
| 语音/图片记账 | `app/ai/` 增加 ASR/OCR 适配器，复用 `parse_expense_text` 之后的全链路 |
| 分布式调度 | 关闭 `ENABLE_SCHEDULER`，改用外部 CronJob 调 `/proactive/*/refresh` |
| 接口版本升级 | 新增 `app/api/v2/`，`main.py` 里 `include_router(prefix="/api/v2")`，v1 保持兼容 |
| 限流/配额 | 中间件层接入 Redis 令牌桶（错误码 42900 已就绪） |
| 报表导出 | 复用 `analysis_service` 聚合结果生成 CSV/PDF |

---

## 15. 常见问题

**Q：没有 AI Key 能跑吗？**
能。全链路可离线运行，`engine` 字段会显示 `rule`，功能一致，只是复杂句式理解略弱。

**Q：数据库里时间是本地时间还是 UTC？**
统一存 **UTC（naive）**，用户时区只参与"今天/本周/本月"边界计算，出参统一 `...Z` 结尾的 ISO8601。

**Q：为什么金额/分类和用户想的不一样？**
解析结果只是**候选**，必须经 `/previews/{id}/confirm` 才落库，用户可在确认页随意修改（服务端也接受修改后的 items）。

**Q：SQLite 并发够用吗？**
开发/单机演示够用（已开启 WAL、外键、`busy_timeout`）。正式上线请切 PostgreSQL。

**Q：怎么确认接口契约没有意外变更？**
`/docs` 是运行时自动生成的 OpenAPI，测试中的断言即为契约回归测试；修改 schema 后跑 `python -m pytest` 即可发现破坏性变更。

---

## 16. 代码规范与安全清单

- 分层：Controller 只做校验/组装，业务规则与事务在 service，SQL 只在 repository 层（SQLAlchemy `select`，**全部参数化**）。
- 密码：`scrypt` 加盐哈希，永不落明文、不入日志。
- 鉴权：JWT Bearer；每次请求校验 `sub` 与用户存在性/启用状态。
- 越权：所有查询强制 `user_id` 过滤；删除前校验归属，跨用户访问返回 403/404。
- 日志：`reqId` 贯穿请求生命周期；只打印 id/金额等非敏感字段，不打印 Token、密码、通知全文以外的隐私。
- 校验：所有入参 Pydantic 约束（长度/枚举/金额 > 0），错误按字段返回。
- 响应：不向客户端暴露堆栈，统一 `500/50000`。

---

**构建与验证**：`python -m pytest` → `56 passed`；`python main.py` → `http://127.0.0.1:8000/docs` 可交互调试全部接口。
