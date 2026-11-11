"""分类接口：AI 记账依赖分类的 keywords 做匹配，所以分类是可配置的。"""

from __future__ import annotations

from typing import Optional

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy.orm import Session

from app.api.deps import get_current_user
from app.core.database import get_db
from app.core.response import ok
from app.models.user import User
from app.schemas.category import CategoryCreate, CategoryOut, CategoryUpdate
from app.schemas.common import ApiResponse
from app.services import category_service
from app.services.serializers import category_out

router = APIRouter(prefix="/categories", tags=["分类"])


@router.get("", response_model=ApiResponse[list[CategoryOut]], summary="分类列表")
def list_categories(
    kind: Optional[str] = Query(default=None, pattern="^(expense|income)$", description="expense/income，不传返回全部"),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    rows = category_service.list_categories(db, user.id, kind)
    return ok([category_out(row) for row in rows])


@router.post(
    "",
    response_model=ApiResponse[CategoryOut],
    status_code=status.HTTP_201_CREATED,
    summary="新增分类",
    responses={409: {"description": "同名分类已存在"}},
)
def create_category(
    payload: CategoryCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    category = category_service.create_category(db, user.id, payload)
    return ok(category_out(category), message="创建成功", code=status.HTTP_201_CREATED)


@router.patch(
    "/{category_id}",
    response_model=ApiResponse[CategoryOut],
    summary="修改分类",
    responses={409: {"description": "系统内置分类不可修改"}},
)
def update_category(
    category_id: int,
    payload: CategoryUpdate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    category = category_service.update_category(db, user.id, category_id, payload)
    return ok(category_out(category), message="修改成功")


@router.delete(
    "/{category_id}",
    response_model=ApiResponse[None],
    summary="删除分类（分类下仍有账单时拒绝）",
    responses={409: {"description": "分类下仍有账单"}},
)
def delete_category(
    category_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    category_service.delete_category(db, user.id, category_id)
    return ok(None, message="已删除")
