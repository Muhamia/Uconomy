"""主动提醒接口（主功能 3）：后悔度调查、购买前预警、漏记提醒、省钱建议。"""

from __future__ import annotations

from typing import Optional

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy.orm import Session

from app.api.deps import get_current_user, parse_anchor, parse_period
from app.core.database import get_db
from app.core.response import ok
from app.models.user import User
from app.schemas.common import ApiResponse
from app.schemas.proactive import (
    AnswerSurveyRequest,
    DailyCheckResult,
    PurchaseHint,
    RegretSurveyOut,
)
from app.services import proactive_service

router = APIRouter(prefix="/proactive", tags=["主动提醒"])


@router.get(
    "/regret-surveys",
    response_model=ApiResponse[list[RegretSurveyOut]],
    summary="后悔度调查列表（默认待填写）",
)
def list_surveys(
    status_filter: str = Query(default="pending", alias="status", pattern="^(pending|answered|all)$"),
    limit: int = Query(default=50, ge=1, le=200),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = proactive_service.list_surveys(db, user, status=status_filter, limit=limit)
    return ok(data, message="查询成功")


@router.post(
    "/regret-surveys/refresh",
    response_model=ApiResponse[list[RegretSurveyOut]],
    status_code=status.HTTP_201_CREATED,
    summary="立即补生成调查（定时任务每天也会跑一次，此处供客户端主动触发）",
)
def refresh_surveys(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    created = proactive_service.generate_regret_surveys(db, user)
    if not created:
        return ok([], message="暂无需要调查的消费")
    data = proactive_service.list_surveys(db, user, status="pending", limit=len(created))
    return ok(data, message=f"已生成 {len(created)} 条调查", code=status.HTTP_201_CREATED)


@router.post(
    "/regret-surveys/{survey_id}/answer",
    response_model=ApiResponse[RegretSurveyOut],
    summary="填写后悔度（0=不后悔 ... 4=非常后悔）",
    responses={409: {"description": "该调查已填写（code=40905）"}},
)
def answer_survey(
    survey_id: int,
    payload: AnswerSurveyRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = proactive_service.answer_survey(db, user.id, survey_id, payload.level, payload.note)
    return ok(data, message="感谢反馈")


@router.get(
    "/purchase-hint",
    response_model=ApiResponse[PurchaseHint],
    summary="购买前预警（下次买同类东西时提醒）",
)
def purchase_hint(
    category_id: Optional[int] = Query(default=None, alias="categoryId"),
    merchant: Optional[str] = Query(default=None, max_length=64),
    amount: Optional[float] = Query(default=None, gt=0),
    window_days: int = Query(default=180, ge=30, le=730, alias="windowDays"),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = proactive_service.purchase_hint(
        db, user, category_id=category_id, merchant=merchant, amount=amount, window_days=window_days
    )
    return ok(data, message="查询完成")


@router.get(
    "/daily-check",
    response_model=ApiResponse[DailyCheckResult],
    summary="今晚漏记检查",
)
def daily_check(
    date: Optional[str] = Query(default=None, description="默认今天（用户时区）"),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = proactive_service.daily_check(db, user, parse_anchor(date))
    return ok(data, message="检查完成")


@router.get(
    "/saving-tips",
    response_model=ApiResponse[dict],
    summary="省钱建议（大额/高频小额/订阅/高后悔分类/预算）",
)
def saving_tips(
    period: Optional[str] = Query(default="month"),
    date: Optional[str] = Query(default=None),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    data = proactive_service.saving_tips(db, user, parse_period(period), parse_anchor(date))
    return ok(data, message="分析完成")
