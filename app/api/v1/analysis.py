"""分析接口（主功能 2）：周期总结、归因分析、趋势、结构。

所有接口都支持 ``period=day|week|month|year`` + ``date=YYYY-MM-DD`` 定位周期，
返回的 ``narrative`` 是 AI（或规则兜底）生成的自然语言结论。
"""

from __future__ import annotations

from typing import Optional

from fastapi import APIRouter, Depends, Query
from sqlalchemy.orm import Session

from app.api.deps import get_current_user, parse_anchor, parse_period
from app.core.database import get_db
from app.core.response import ok
from app.core.timeutil import get_tz, period_bounds
from app.models.user import User
from app.schemas.analysis import AnalysisSummary, AttributionResult, CategoryStat, TrendPoint
from app.schemas.common import ApiResponse
from app.services import analysis_service

router = APIRouter(prefix="/analysis", tags=["分析"])


@router.get(
    "/summary",
    response_model=ApiResponse[AnalysisSummary],
    summary="周期总结（含环比、预算、AI 总结话术）",
)
def summary(
    period: Optional[str] = Query(default="month", description="day/week/month/year"),
    date: Optional[str] = Query(default=None, description="锚点日期，默认今天"),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = analysis_service.summary(db, user, parse_period(period), parse_anchor(date))
    return ok(data, message="统计完成")


@router.get(
    "/attribution",
    response_model=ApiResponse[AttributionResult],
    summary="归因分析（为什么超支：分类变化/频次变化/大额消费）",
)
def attribution(
    period: Optional[str] = Query(default="month"),
    date: Optional[str] = Query(default=None),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = analysis_service.attribution(db, user, parse_period(period), parse_anchor(date))
    return ok(data, message="分析完成")


@router.get(
    "/trends",
    response_model=ApiResponse[list[TrendPoint]],
    summary="最近 N 个周期的支出/收入趋势",
)
def trends(
    period: Optional[str] = Query(default="month"),
    limit: int = Query(default=6, ge=1, le=24),
    date: Optional[str] = Query(default=None),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = analysis_service.trends(db, user, parse_period(period), limit, parse_anchor(date))
    return ok(data, message="查询成功")


@router.get(
    "/categories",
    response_model=ApiResponse[list[CategoryStat]],
    summary="分类结构（支出占比，用于环形图）",
)
def categories(
    period: Optional[str] = Query(default="month"),
    date: Optional[str] = Query(default=None),
    type: str = Query(default="expense", pattern="^(expense|income)$"),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    tz = get_tz(user.timezone)
    start, end = period_bounds(parse_period(period), parse_anchor(date), tz)
    detail, _total = analysis_service.category_detail(db, user.id, start, end, type)
    return ok(detail, message="查询成功")
