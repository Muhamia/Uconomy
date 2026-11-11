"""预算接口：按月设置总预算或分类预算，超支由分析接口一并返回。"""

from __future__ import annotations

import re
from typing import Optional

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy.orm import Session

from app.api.deps import get_current_user
from app.core.database import get_db
from app.core.exceptions import AppException, ErrorCode
from app.core.response import ok
from app.models.user import User
from app.schemas.budget import BudgetOut, BudgetUpsertRequest
from app.schemas.common import ApiResponse
from app.services import budget_service

router = APIRouter(prefix="/budgets", tags=["预算"])

_PERIOD_RE = re.compile(r"^\d{4}-(0[1-9]|1[0-2])$")


@router.get("", response_model=ApiResponse[list[BudgetOut]], summary="某月预算列表（含已用金额）")
def list_budgets(
    period: Optional[str] = Query(default=None, description="YYYY-MM，缺省为当前月"),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    if period is not None and not _PERIOD_RE.match(period):
        raise AppException(ErrorCode.INVALID_PERIOD, detail="period 格式应为 YYYY-MM")
    data = budget_service.list_budgets(db, user, period)
    return ok(data, message="查询成功")


@router.put(
    "",
    response_model=ApiResponse[BudgetOut],
    status_code=status.HTTP_200_OK,
    summary="新增或更新预算（按月+分类唯一，重复提交即覆盖）",
)
def upsert_budget(
    payload: BudgetUpsertRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    if not _PERIOD_RE.match(payload.period):
        raise AppException(ErrorCode.INVALID_PERIOD, detail="period 格式应为 YYYY-MM")
    data = budget_service.upsert_budget(db, user, payload.period, payload.category_id, payload.amount)
    return ok(data, message="保存成功")


@router.delete("/{budget_id}", response_model=ApiResponse[None], summary="删除预算")
def delete_budget(
    budget_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    budget_service.delete_budget(db, user.id, budget_id)
    return ok(None, message="已删除")
