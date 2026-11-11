"""时间工具。

时间处理是本项目最容易踩坑的地方，这里统一三条规则：

1. **存储统一用 UTC 无时区 datetime**（数据库里不带时区，跨库兼容性最好）；
2. **周期边界用用户本地时区计算**（"本月"是用户所在时区的本月，而不是 UTC 的本月）；
3. 对外输出 ISO 8601 字符串（带 ``Z``），由 Android 端按本地时区展示。

核心函数：``period_bounds`` / ``previous_period_bounds`` / ``to_utc`` / ``to_local``。
"""

from calendar import monthrange
from datetime import date, datetime, time, timedelta, timezone
from typing import Tuple
from zoneinfo import ZoneInfo

from app.core.config import get_settings
from app.core.exceptions import AppException, ErrorCode

settings = get_settings()

SUPPORTED_PERIODS = ("day", "week", "month", "year")


# ============================================================ 时区
def get_tz(tz_name: str | None = None) -> ZoneInfo:
    """获取时区对象，非法时区名回退到默认时区。"""
    name = tz_name or settings.DEFAULT_TIMEZONE
    try:
        return ZoneInfo(name)
    except Exception:  # noqa: BLE001 - 时区名非法时不应中断业务
        return ZoneInfo(settings.DEFAULT_TIMEZONE)


def local_now(tz: ZoneInfo | None = None) -> datetime:
    """本地当前时间（带时区）。"""
    return datetime.now(tz or get_tz())


def to_local(dt_utc: datetime, tz: ZoneInfo | None = None) -> datetime:
    """UTC 无时区 datetime -> 本地带时区 datetime。"""
    tz = tz or get_tz()
    if dt_utc.tzinfo is None:
        dt_utc = dt_utc.replace(tzinfo=timezone.utc)
    return dt_utc.astimezone(tz)


def to_utc(dt: datetime, tz: ZoneInfo | None = None) -> datetime:
    """任意 datetime -> UTC 无时区 datetime。

    - 带时区：直接换算；
    - 不带时区：**按用户本地时区解释**（客户端只传 "2026-11-11 12:30" 时按本地时间处理）。
    """
    tz = tz or get_tz()
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=tz)
    return dt.astimezone(timezone.utc).replace(tzinfo=None)


def iso_utc(dt: datetime | None) -> str | None:
    """UTC 无时区 datetime -> ``2026-11-11T04:30:00Z``。"""
    if dt is None:
        return None
    if dt.tzinfo is not None:
        dt = dt.astimezone(timezone.utc).replace(tzinfo=None)
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


# ============================================================ 周期
def _validate_period(period: str) -> str:
    p = (period or "").lower()
    if p not in SUPPORTED_PERIODS:
        raise AppException(
            ErrorCode.INVALID_PERIOD,
            detail=f"period 仅支持 {', '.join(SUPPORTED_PERIODS)}",
        )
    return p


def _shift_month(year: int, month: int, delta: int) -> Tuple[int, int]:
    """月份加减，返回 (year, month)。"""
    total = (year * 12 + (month - 1)) + delta
    return total // 12, total % 12 + 1


def period_bounds(
    period: str,
    anchor_local: date | datetime | None = None,
    tz: ZoneInfo | None = None,
) -> Tuple[datetime, datetime]:
    """计算周期边界（左闭右开），返回 UTC 无时区 datetime 二元组。

    - day：anchor 当天 00:00:00 ~ 次日 00:00:00
    - week：anchor 所在周的周一 00:00 ~ 下周一 00:00（周一为一周起点）
    - month：anchor 所在月的 1 号 00:00 ~ 次月 1 号 00:00
    - year：anchor 所在年的 1 月 1 日 00:00 ~ 次年 1 月 1 日 00:00
    """
    period = _validate_period(period)
    tz = tz or get_tz()

    if anchor_local is None:
        anchor = local_now(tz).date()
    elif isinstance(anchor_local, datetime):
        anchor = to_local(anchor_local, tz).date() if anchor_local.tzinfo else anchor_local.date()
    else:
        anchor = anchor_local

    if period == "day":
        start_d = anchor
        end_d = anchor + timedelta(days=1)
    elif period == "week":
        start_d = anchor - timedelta(days=anchor.weekday())
        end_d = start_d + timedelta(days=7)
    elif period == "month":
        start_d = anchor.replace(day=1)
        y, m = _shift_month(start_d.year, start_d.month, 1)
        end_d = date(y, m, 1)
    else:  # year
        start_d = date(anchor.year, 1, 1)
        end_d = date(anchor.year + 1, 1, 1)

    start_utc = datetime.combine(start_d, time.min, tzinfo=tz).astimezone(timezone.utc).replace(tzinfo=None)
    end_utc = datetime.combine(end_d, time.min, tzinfo=tz).astimezone(timezone.utc).replace(tzinfo=None)
    return start_utc, end_utc


def previous_period_bounds(
    period: str,
    anchor_local: date | datetime | None = None,
    tz: ZoneInfo | None = None,
) -> Tuple[datetime, datetime]:
    """上一个同类型周期的边界，用于"环比"分析。"""
    period = _validate_period(period)
    tz = tz or get_tz()

    if anchor_local is None:
        anchor = local_now(tz).date()
    elif isinstance(anchor_local, datetime):
        anchor = anchor_local.date()
    else:
        anchor = anchor_local

    if period == "day":
        prev_anchor = anchor - timedelta(days=1)
    elif period == "week":
        prev_anchor = anchor - timedelta(days=7)
    elif period == "month":
        y, m = _shift_month(anchor.year, anchor.month, -1)
        prev_anchor = date(y, m, min(anchor.day, monthrange(y, m)[1]))
    else:
        prev_anchor = date(anchor.year - 1, 1, 1)

    return period_bounds(period, prev_anchor, tz)


def period_label(period: str, start_utc: datetime, tz: ZoneInfo | None = None) -> str:
    """生成人类可读的周期标签，如 ``2026-11`` / ``2026-W45`` / ``2026-11-11`` / ``2026``。"""
    tz = tz or get_tz()
    local = to_local(start_utc, tz)
    if period == "year":
        return f"{local.year}"
    if period == "month":
        return f"{local.year:04d}-{local.month:02d}"
    if period == "week":
        iso = local.isocalendar()
        return f"{iso.year:04d}-W{iso.week:02d}"
    return local.strftime("%Y-%m-%d")


def days_in_period(start_utc: datetime, end_utc: datetime) -> int:
    """周期覆盖的天数（用于计算日均）。"""
    return max(1, (end_utc - start_utc).days)


def parse_period_value(value: str | None) -> str | None:
    """校验 ``YYYY-MM`` 形式的预算周期键。"""
    if value is None:
        return None
    if len(value) != 7 or value[4] != "-":
        raise AppException(ErrorCode.INVALID_PERIOD, detail="period 需为 YYYY-MM 格式")
    try:
        y, m = int(value[:4]), int(value[5:])
    except ValueError as exc:
        raise AppException(ErrorCode.INVALID_PERIOD, detail="period 需为 YYYY-MM 格式") from exc
    if not (1 <= m <= 12) or not (1970 <= y <= 3000):
        raise AppException(ErrorCode.INVALID_PERIOD, detail="period 需为 YYYY-MM 格式")
    return value
