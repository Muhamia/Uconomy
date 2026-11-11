"""中文规则引擎：自然语言解析 + 归因话术 + 省钱建议 + 漏记判断。

为什么需要它
------------
1. **兜底**：没有配置大模型 API Key 时，App 的核心功能仍然可用；
2. **降本**：简单输入（"午饭25"）不必消耗 token；
3. **可控**：规则结果可解释，出错时能定位到具体规则。

支持的自然语言能力：
- 金额：``268`` / ``268元`` / ``¥268`` / ``两百六十八元`` / ``200块``
- AA 拆分：``AA`` / ``平摊`` / ``分摊`` / ``3人`` / ``一半``
- 时间：``今天/昨天/前天/大前天`` / ``上周三`` / ``周三`` / ``11月10日`` / ``2026-11-10``
- 多笔："早饭12，打车30"（按逗号分句逐条解析）
- 分类：基于各分类关键词打分
- 收入识别：``工资/到账/退款/报销/转入`` 等
"""

from __future__ import annotations

import re
from datetime import date, datetime, time, timedelta
from decimal import Decimal, ROUND_HALF_UP
from typing import Any, Iterable, List, Optional, Sequence, Tuple

from app.ai.base import CategoryOption
from app.core.timeutil import get_tz, to_local, to_utc

# ==================================================================== 常量
_CN_DIGITS = {
    "零": 0, "〇": 0, "一": 1, "壹": 1, "二": 2, "两": 2, "贰": 2, "三": 3, "叁": 3,
    "四": 4, "肆": 4, "五": 5, "伍": 5, "六": 6, "陆": 6, "七": 7, "柒": 7,
    "八": 8, "捌": 8, "九": 9, "玖": 9,
}
_CN_UNITS = {"十": 10, "拾": 10, "百": 100, "佰": 100, "千": 1000, "仟": 1000, "万": 10000}

_CN_NUM = r"[零〇一壹二两贰三叁四肆五伍六陆七柒八捌九玖十拾百佰千仟万]{1,8}"
_NUM = r"\d{1,9}(?:\.\d{1,2})?"

# 金额：带单位 / 带货币符号 / 中文数字
_RE_AMOUNT_SUFFIX = re.compile(rf"(?P<num>{_NUM})\s*(?:元|块钱|块|人民币|RMB|rmb|円)")
_RE_AMOUNT_PREFIX = re.compile(rf"[¥￥]\s*(?P<num>{_NUM})")
_RE_AMOUNT_CN = re.compile(rf"(?P<cn>{_CN_NUM})\s*(?:元|块钱|块)(?!钱)")
# 裸数字：排除日期、时间、百分比、数量单位等干扰
_RE_AMOUNT_BARE = re.compile(
    rf"(?<![\d.\-:/])(?P<num>{_NUM})(?![\d.\-:%])(?!\s*(?:人|个|次|天|号|日|月|年|岁|折|杯|份|斤|克|公里|km|星|周))"
)

# 余额语境：命中的金额通常不是本次消费金额（如"支付32元，余额120元"）
_RE_BALANCE_CTX = re.compile(r"(?:余额|剩余|可用|额度|限额|红包|抵扣后余)\s*(?:为|是)?\s*[¥￥]?\s*$")
# 支付动词语境：其后的金额大概率才是真正的消费金额
_RE_PAID_CTX = re.compile(r"(?:支付|付款|实付|消费|扣款|花费|支出|已付|转账|充值|缴费|收取|收款|退款)\s*[¥￥]?\s*$")

# 日期
_RE_DATE_ISO = re.compile(r"(?<!\d)(\d{4})-(\d{1,2})-(\d{1,2})(?!\d)")
_RE_DATE_MD = re.compile(r"(?<!\d)(\d{1,2})月(\d{1,2})[日号]")
_RE_DATE_REL = re.compile(r"(大前天|前天|前日|昨天|昨日|今天|今日|明天|后天)")
_RE_DATE_WEEKDAY = re.compile(r"(上上周|上星期|上周|这星期|这周|本周|星期|周)([一二三四五六日天])")
_RE_DATE_MONTH_DAY = re.compile(r"(上个月|上月|本月|这个月)(\d{1,2})[日号]")

_REL_DAYS = {
    "今天": 0, "今日": 0,
    "昨天": -1, "昨日": -1,
    "前天": -2, "前日": -2,
    "大前天": -3,
    "明天": 1, "后天": 2,
}
_WEEKDAY_MAP = {"一": 0, "二": 1, "三": 2, "四": 3, "五": 4, "六": 5, "日": 6, "天": 6}

# 时段 -> 小时
_HOUR_HINTS: Sequence[Tuple[str, int]] = (
    ("凌晨", 2), ("早上", 8), ("早晨", 7), ("上午", 9), ("中午", 12),
    ("下午", 14), ("傍晚", 18), ("晚上", 19), ("夜里", 23), ("深夜", 23),
)

# 收入/支出意图
_INCOME_KEYWORDS = (
    "收入", "工资", "发工资", "薪资", "月薪", "到账", "入账", "奖金", "绩效",
    "年终奖", "报销", "退款", "退费", "转入", "收款", "利息", "分红", "收益",
    "兼职", "稿费", "外快", "红包", "中奖",
)
_INCOME_STRONG = ("收入", "工资", "薪资", "月薪", "到账", "入账", "报销", "退款", "退费", "转入", "收款", "利息", "分红", "收益")
_EXPENSE_GUARDS = ("花了", "花掉", "买", "付款", "支付", "付了", "消费", "支出", "请客", "发红包", "包红包", "给")

# AA / 拆分
_RE_PEOPLE = re.compile(r"(\d+)\s*(?:个)?人")
_SPLIT_WORDS = ("aa", "平摊", "均摊", "分摊", "各付各的", "一人一半", "一半", "对半")

# 商户
_MERCHANT_PATTERNS = (
    re.compile(r"(?:收款方|收款人|商户|商家|店铺|对方)[：:\s]*([^\s，,。；;|]{2,20})"),
    re.compile(r"在([\u4e00-\u9fa5A-Za-z0-9·]{2,12})(?:吃|喝|买|消费|花|点了|聚餐|唱歌|玩|住)"),
    re.compile(r"(?:跟|和|与)([\u4e00-\u9fa5]{2,4})(?:一起)?(?:吃|喝|玩|看|逛|聚|AA|aa)"),
    re.compile(r"(?:给|向)([\u4e00-\u9fa5A-Za-z0-9·]{2,12}?)(?:支付|付款|消费|转|付|发|充值|还)"),
)

_FULLWIDTH_MAP = {ord("０") + i: ord("0") + i for i in range(10)}
_FULLWIDTH_MAP.update({ord("．"): ord(".")})

# 全角标点 -> 半角（正则里统一用半角）
_PUNCT_MAP = {
    ord("，"): ord(","),
    ord("："): ord(":"),
    ord("；"): ord(";"),
    ord("（"): ord("("),
    ord("）"): ord(")"),
    ord("！"): ord("!"),
    ord("？"): ord("?"),
    ord("　"): ord(" "),
    ord("￥"): ord("¥"),
}


# ==================================================================== 基础工具
def normalize_text(text: str) -> str:
    """全角转半角、压缩空白，便于正则匹配。"""
    if not text:
        return ""
    text = text.translate(_FULLWIDTH_MAP)
    text = text.translate(_PUNCT_MAP)
    return re.sub(r"\s+", " ", text).strip()


def q2(value: float | Decimal | str) -> Decimal:
    """金额量化到两位小数，四舍五入。"""
    return Decimal(str(value)).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)


def cn_to_number(text: str) -> Optional[float]:
    """中文数字转阿拉伯数字，如 ``两百六十八`` -> 268。"""
    if not text:
        return None
    total = 0
    section = 0
    number = 0
    hit = False
    for ch in text:
        if ch in _CN_DIGITS:
            number = _CN_DIGITS[ch]
            hit = True
        elif ch in _CN_UNITS:
            unit = _CN_UNITS[ch]
            if unit == 10000:
                section = (section + number) * unit
                total += section
                section = 0
            else:
                if number == 0:
                    number = 1
                section += number * unit
            number = 0
            hit = True
        else:
            return None
    if not hit:
        return None
    return float(total + section + number)


# ==================================================================== 金额
def extract_amounts(text: str) -> List[Tuple[float, int, int, bool]]:
    """提取文本中所有金额，返回 ``[(金额, 起, 止, 是否带货币标记), ...]``。"""
    hits: List[Tuple[float, int, int, bool]] = []
    occupied: List[Tuple[int, int]] = []

    def _overlaps(start: int, end: int) -> bool:
        return any(not (end <= s or start >= e) for s, e in occupied)

    for pattern, flag in (
        (_RE_AMOUNT_SUFFIX, True),
        (_RE_AMOUNT_PREFIX, True),
        (_RE_AMOUNT_CN, True),
        (_RE_AMOUNT_BARE, False),
    ):
        for m in pattern.finditer(text):
            s, e = m.span()
            if _overlaps(s, e):
                continue
            # 余额/剩余/可用额度等字段不是本次消费金额，直接跳过
            if _RE_BALANCE_CTX.search(text[max(0, s - 8):s]):
                continue
            raw = m.groupdict().get("num") or m.groupdict().get("cn")
            value = cn_to_number(raw) if raw and not re.fullmatch(_NUM, raw) else float(raw)
            if value is None or value <= 0:
                continue
            # 裸数字过大时视为年份等干扰
            if not flag and value > 1_000_000:
                continue
            hits.append((round(value, 2), s, e, flag))
            occupied.append((s, e))
    return hits


def pick_amount(text: str) -> Optional[Tuple[float, bool]]:
    """从一段文本里选出主金额，返回 ``(金额, 是否显式带单位)``。

    选择顺序：紧跟支付动词（支付/付款/消费/扣款…）的金额 > 带货币标记的金额 > 任意金额，
    同优先级取金额较大者；余额、剩余额度等已在 :func:`extract_amounts` 中排除。
    """
    hits = extract_amounts(text)
    if not hits:
        return None
    explicit = [h for h in hits if h[3]]
    pool = explicit or hits

    def _score(hit: Tuple[float, int, int, bool]) -> Tuple[int, float]:
        head = text[max(0, hit[1] - 10):hit[1]]
        paid = 1 if _RE_PAID_CTX.search(head) else 0
        return paid, hit[0]

    best = max(pool, key=_score)
    return best[0], bool(explicit)


def detect_divisor(text: str) -> Tuple[int, str]:
    """识别 AA / 平摊人数，返回 ``(除数, 说明)``。"""
    m = _RE_PEOPLE.search(text)
    if m:
        try:
            n = int(m.group(1))
            if 1 < n <= 50:
                return n, f"{n}人分摊"
        except ValueError:
            pass
    lowered = text.lower()
    for word in _SPLIT_WORDS:
        if word in lowered:
            return 2, "AA/对半分摊"
    return 1, ""


# ==================================================================== 时间
def _has_date_hint(text: str) -> bool:
    return any(
        p.search(text)
        for p in (_RE_DATE_ISO, _RE_DATE_MD, _RE_DATE_REL, _RE_DATE_WEEKDAY, _RE_DATE_MONTH_DAY)
    )


def parse_datetime_hint(
    text: str,
    tz_name: str | None = None,
    now_local: datetime | None = None,
) -> Tuple[datetime, bool]:
    """解析文本中的日期/时段，返回 ``(UTC 时间, 是否识别到日期)``。"""
    tz = get_tz(tz_name)
    now_local = now_local or datetime.now(tz)
    today: date = now_local.date()
    target: Optional[date] = None

    m = _RE_DATE_ISO.search(text)
    if m:
        try:
            target = date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
        except ValueError:
            target = None

    if target is None:
        m = _RE_DATE_MD.search(text)
        if m:
            month, day = int(m.group(1)), int(m.group(2))
            year = today.year
            try:
                candidate = date(year, month, day)
                # 未来日期视为去年的（记账场景几乎都是过去）
                if candidate > today:
                    candidate = date(year - 1, month, day)
                target = candidate
            except ValueError:
                target = None

    if target is None:
        m = _RE_DATE_REL.search(text)
        if m:
            target = today + timedelta(days=_REL_DAYS.get(m.group(1), 0))

    if target is None:
        m = _RE_DATE_WEEKDAY.search(text)
        if m:
            prefix, wd = m.group(1), _WEEKDAY_MAP[m.group(2)]
            monday = today - timedelta(days=today.weekday())
            if prefix in ("上周", "上星期"):
                target = monday - timedelta(days=7) + timedelta(days=wd)
            elif prefix == "上上周":
                target = monday - timedelta(days=14) + timedelta(days=wd)
            else:
                candidate = monday + timedelta(days=wd)
                # "周三" 若还没到，则指向上周三
                target = candidate if candidate <= today else candidate - timedelta(days=7)

    if target is None:
        m = _RE_DATE_MONTH_DAY.search(text)
        if m:
            day = int(m.group(2))
            base = today.replace(day=1)
            if m.group(1) in ("上个月", "上月"):
                base = (base - timedelta(days=1)).replace(day=1)
            try:
                target = base.replace(day=day)
            except ValueError:
                target = None

    hour: Optional[int] = None
    for word, h in _HOUR_HINTS:
        if word in text:
            hour = h
            break

    if target is None:
        local_dt = now_local if hour is None else now_local.replace(
            hour=hour, minute=0, second=0, microsecond=0
        )
        return to_utc(local_dt, tz), False

    local_dt = datetime.combine(target, time(hour if hour is not None else 12, 0), tzinfo=tz)
    return to_utc(local_dt, tz), True


# ==================================================================== 意图/分类
def detect_kind(text: str, default: str = "expense") -> str:
    """判断是收入还是支出。"""
    income_hit = any(k in text for k in _INCOME_KEYWORDS)
    strong_income = any(k in text for k in _INCOME_STRONG)
    guard = any(k in text for k in _EXPENSE_GUARDS)
    if income_hit and (strong_income or not guard):
        return "income"
    return default


def match_category(
    text: str,
    options: Iterable[CategoryOption],
    kind: str = "expense",
) -> Tuple[Optional[CategoryOption], float]:
    """按关键词打分选出最匹配的分类。分类名命中权重最高。"""
    best: Optional[CategoryOption] = None
    best_score = 0.0
    for opt in options:
        if opt.kind != kind:
            continue
        score = 0.0
        if opt.name and opt.name in text:
            score += 3.0
        for kw in opt.keywords:
            if kw and kw in text:
                score += 1.0 + 0.5 * min(len(kw), 4)
        if score > best_score:
            best, best_score = opt, score
    return best, best_score


def extract_merchant(text: str) -> Optional[str]:
    """启发式提取商户/对方名称。"""
    for pattern in _MERCHANT_PATTERNS:
        m = pattern.search(text)
        if m:
            value = m.group(1).strip(" 　")
            value = re.sub(r"(吃饭|喝酒|聚餐)$", "", value)
            if len(value) >= 2:
                return value[:32]
    return None


def _split_clauses(text: str) -> List[str]:
    """按标点切分多笔消费描述。"""
    parts = [p.strip() for p in re.split(r"[，,；;。\n、]", text) if p.strip()]
    return parts or [text]


# ==================================================================== 主入口
def parse_text(
    text: str,
    options: Sequence[CategoryOption],
    tz_name: str | None = None,
    default_type: str = "expense",
    now_local: datetime | None = None,
) -> Tuple[List[dict[str, Any]], List[str]]:
    """解析自然语言记账文本，返回 ``(候选账单列表, 提示信息)``。

    解析策略：先按标点分句逐条识别（支持一笔输入描述多笔消费），
    分句都没有金额时再对全文兜底，避免"昨天吃饭，AA，268"这类表达漏判。
    """
    warnings: List[str] = []
    normalized = normalize_text(text)
    if not normalized:
        return [], ["输入为空"]

    kind = detect_kind(normalized, default_type)
    occurred_at, date_found = parse_datetime_hint(normalized, tz_name, now_local)
    divisor, split_label = detect_divisor(normalized)
    merchant_global = extract_merchant(normalized)

    items: List[dict[str, Any]] = []

    def _build(clause: str, amount: float, explicit: bool) -> dict[str, Any]:
        """把单条金额 + 分句组装成候选账单。"""
        cat, score = match_category(clause, options, kind)
        if cat is None:  # 分句里没有分类线索就从全文找
            cat, score = match_category(normalized, options, kind)
        final_amount = amount
        original_amount = None
        meta: dict[str, Any] = {}
        if divisor > 1:
            final_amount = float(q2(amount / divisor))
            original_amount = float(q2(amount))
            meta = {"split": split_label, "heads": divisor}
        confidence = 0.55
        if explicit:
            confidence += 0.15
        if cat is not None:
            confidence += 0.2
        if date_found:
            confidence += 0.05
        if divisor > 1:
            confidence -= 0.02
        return {
            "type": kind,
            "amount": round(final_amount, 2),
            "original_amount": original_amount,
            "category_id": cat.id if cat else None,
            "category_name": cat.name if cat else "其他",
            "occurred_at": occurred_at.isoformat(timespec="seconds") + "Z",
            "merchant": extract_merchant(clause) or merchant_global,
            "note": clause[:100],
            "confidence": round(min(confidence, 0.98), 2),
            "meta": meta,
        }

    for clause in _split_clauses(normalized):
        picked = pick_amount(clause)
        if not picked:
            continue
        amount, explicit = picked
        items.append(_build(clause, amount, explicit))

    if not items:
        picked = pick_amount(normalized)
        if picked:
            items.append(_build(normalized, picked[0], picked[1]))

    if not items:
        return [], ["未能从文本中识别出金额，请补充金额（如：午饭25元）"]

    if kind == "expense" and not any(i["category_id"] for i in items):
        warnings.append("未匹配到具体分类，已归入「其他」，可在确认页手动调整")

    return items, warnings


def parse_notification(
    content: str,
    title: str | None,
    options: Sequence[CategoryOption],
    tz_name: str | None = None,
) -> Optional[dict[str, Any]]:
    """解析支付类通知，返回 ``None`` 表示该通知不含可识别金额。"""
    merged = normalize_text(f"{title or ''} {content or ''}")
    if not merged:
        return None
    picked = pick_amount(merged)
    if not picked:
        return None
    amount, explicit = picked
    # 只保留像支付/入账的通知，过滤营销短信里的价格
    if not explicit and not re.search(r"(支付|付款|消费|扣款|入账|到账|收款|退款)", merged):
        return None

    kind = "income" if re.search(r"(入账|到账|退款|退回|收入|收到转账)", merged) else "expense"
    # 微信/支付宝账单里"收款方"是付款对象，不是收入；只要出现支付类动词就一律按支出处理
    if re.search(r"(支付|付款|消费|扣款|已付)", merged) and not re.search(r"(退款|退回)", merged):
        kind = "expense"
    merchant = extract_merchant(merged)
    cat, score = match_category(merged, options, kind)
    confidence = 0.6 + (0.2 if explicit else 0.0) + (0.15 if cat else 0.0)

    return {
        "type": kind,
        "amount": round(float(q2(amount)), 2),
        "merchant": merchant,
        "category_id": cat.id if cat else None,
        "category_name": cat.name if cat else None,
        "confidence": round(min(confidence, 0.95), 2),
        "reason": "关键词+金额提取" if not cat else f"命中关键词「{cat.name}」",
    }


# ==================================================================== 话术生成
def summary_narrative(stats: dict[str, Any]) -> str:
    """周期总结的自然语言模板（无大模型时使用）。"""
    label = stats.get("label", "")
    total = stats.get("total_expense", 0.0)
    prev = stats.get("prev_expense", 0.0)
    change = total - prev
    ratio = (change / prev) if prev > 0 else (1.0 if total > 0 else 0.0)
    cats = stats.get("by_category", [])[:3]
    avg_daily = stats.get("avg_daily_expense", 0.0)

    parts: List[str] = []
    if prev <= 0:
        parts.append(f"{label}共支出 ¥{total:,.2f}，暂无上期数据可对比。")
    elif change >= 0:
        parts.append(f"{label}共支出 ¥{total:,.2f}，比上期增加 ¥{change:,.2f}（+{ratio*100:.1f}%）。")
    else:
        parts.append(f"{label}共支出 ¥{total:,.2f}，比上期减少 ¥{abs(change):,.2f}（{ratio*100:.1f}%）。")

    if cats:
        top = cats[0]
        line = f"支出最多的是「{top['categoryName']}」¥{top['amount']:,.2f}，占 {top['ratio']*100:.0f}%"
        if len(cats) > 1:
            line += f"；其次是「{cats[1]['categoryName']}」¥{cats[1]['amount']:,.2f}"
        parts.append(line + "。")
    parts.append(f"日均支出 ¥{avg_daily:,.2f}。")
    return "".join(parts)


def attribution_narrative(result: dict[str, Any]) -> str:
    """归因分析模板：先给结论，再给可执行建议。"""
    label = result.get("label", "")
    total = result.get("total_expense", 0.0)
    prev = result.get("prev_expense", 0.0)
    change = result.get("change_amount", 0.0)
    drivers = result.get("drivers", [])

    head = f"{label}支出 ¥{total:,.2f}"
    if prev > 0:
        direction = "增加" if change >= 0 else "减少"
        head += f"，比上期{direction} ¥{abs(change):,.2f}"
    head += "。"

    if not drivers:
        return head + "各分类与上期基本持平，没有发现明显的超支来源。"

    reason = "主要变化：" + "；".join(f"{d['title']}（{d['detail']}）" for d in drivers[:3]) + "。"

    advice: List[str] = []
    for d in drivers[:2]:
        if d["type"] == "category" and d.get("impactAmount", 0) > 0:
            advice.append(f"给「{d['title']}」设一个月度预算上限，超 80% 时提醒")
        elif d["type"] == "frequency":
            advice.append(f"减少「{d['title']}」的消费频次，按每周少 2 次估算即可省下约 ¥{d.get('impactAmount', 0) * 0.4:,.0f}")
        elif d["type"] == "large":
            advice.append("大额消费建议冷静期 24 小时后再决策")
    tail = ("建议：" + "；".join(advice[:2]) + "。") if advice else ""
    return head + reason + tail


def saving_tips(stats: dict[str, Any]) -> List[dict[str, Any]]:
    """基于统计结果生成省钱建议（规则版）。

    ``stats`` 需要包含：
        label / total_expense / by_category / large_transactions /
        subscriptions / regrets / budget
    """
    tips: List[dict[str, Any]] = []
    total = float(stats.get("total_expense") or 0)
    label = stats.get("label", "本月")

    # 1) 大额消费
    large = stats.get("large_transactions") or []
    for tx in large[:2]:
        tip = {
            "type": "large_amount",
            "title": f"大额消费提醒：¥{tx['amount']:,.2f}",
            "detail": (
                f"{label}在「{tx.get('category_name') or '其他'}」有一笔 ¥{tx['amount']:,.2f}"
                f"（{tx.get('merchant') or '未记录商户'}）。如果这笔不是刚需，下次可以先放购物车冷静 24 小时。"
            ),
            "severity": "warning",
            "savingEstimate": round(tx["amount"] * 0.5, 2),
            "categoryId": tx.get("category_id"),
        }
        tips.append(tip)

    # 2) 高频小额
    for cat in stats.get("by_category") or []:
        if cat["count"] >= 8 and cat["avgAmount"] <= 50 and cat["amount"] >= 100:
            weekly = cat["avgAmount"] * 2
            tips.append({
                "type": "high_frequency",
                "title": f"「{cat['categoryName']}」消费次数偏多",
                "detail": (
                    f"{label}在「{cat['categoryName']}」共 {cat['count']} 笔，合计 ¥{cat['amount']:,.2f}，"
                    f"笔均 ¥{cat['avgAmount']:,.2f}。每周少 2 次，一个月大约能省 ¥{weekly * 4:,.0f}。"
                ),
                "severity": "info",
                "savingEstimate": round(weekly * 4, 2),
                "categoryId": cat.get("categoryId"),
            })

    # 3) 订阅/自动续费
    subs = stats.get("subscriptions") or []
    if subs:
        sub_total = sum(float(s.get("amount") or 0) for s in subs)
        names = "、".join(sorted({s.get("merchant") or s.get("note") or "订阅服务" for s in subs})[:3])
        tips.append({
            "type": "subscription",
            "title": "检查一下订阅和自动续费",
            "detail": f"{label}检测到 {len(subs)} 笔疑似订阅/会员扣费（{names}），合计 ¥{sub_total:,.2f}，用不上的记得关掉。",
            "severity": "info",
            "savingEstimate": round(sub_total, 2),
        })

    # 4) 后悔度高的分类
    for regret in stats.get("regrets") or []:
        if regret["samples"] >= 3 and regret["avgLevel"] >= 2.5:
            tips.append({
                "type": "regret",
                "title": f"「{regret['categoryName']}」的消费后悔度偏高",
                "detail": (
                    f"最近 {regret['samples']} 笔「{regret['categoryName']}」消费的平均后悔度是 "
                    f"{regret['avgLevel']:.1f}/4，下次下单前先想想是不是真的需要。"
                ),
                "severity": "warning",
                "categoryId": regret.get("categoryId"),
            })

    # 5) 预算超支
    budget = stats.get("budget") or {}
    if budget.get("exceeded"):
        tips.append({
            "type": "budget",
            "title": "本月预算已超支",
            "detail": f"预算 ¥{budget['amount']:,.2f}，已用 ¥{budget['used']:,.2f}，超出 ¥{budget['used'] - budget['amount']:,.2f}。建议接下来只保留必要支出。",
            "severity": "critical",
        })
    elif budget.get("amount") and budget.get("usageRatio", 0) >= 0.8:
        tips.append({
            "type": "budget",
            "title": "本月预算快用完了",
            "detail": f"预算 ¥{budget['amount']:,.2f}，已用 {budget['usageRatio']*100:.0f}%，剩下 ¥{max(budget['amount'] - budget['used'], 0):,.2f}。",
            "severity": "warning",
        })

    if not tips and total > 0:
        tips.append({
            "type": "budget",
            "title": "记账习惯不错，继续保持",
            "detail": f"{label}支出 ¥{total:,.2f}，暂未发现异常消费模式。",
            "severity": "info",
        })
    return tips


def missed_record_message(category_name: str, expected: float, actual: int) -> str:
    """生成漏记提醒文案。"""
    if actual == 0:
        return f"今天还没有「{category_name}」的记录，按你的习惯一般会有 {expected:.1f} 笔，是不是漏记了？"
    return f"今天「{category_name}」只有 {actual} 笔，平时约 {expected:.1f} 笔，看看有没有漏记。"
