"""API v1 路由汇总。

统一前缀：``/api/v1``（由 ``main.py`` 挂载）。
"""

from __future__ import annotations

from fastapi import APIRouter

from app.api.v1 import (
    analysis,
    auth,
    budgets,
    categories,
    meta,
    notifications,
    previews,
    proactive,
    transactions,
    users,
)

api_router = APIRouter()

# 认证 / 用户
api_router.include_router(auth.router)
api_router.include_router(users.router)

# 基础数据
api_router.include_router(categories.router)

# 主功能 1：录入（AI 自然语言 + 通知自动抓取 + 手动 CRUD）
api_router.include_router(previews.router)
api_router.include_router(transactions.router)
api_router.include_router(notifications.router)

# 主功能 2：分析
api_router.include_router(analysis.router)

# 主功能 3：主动提醒
api_router.include_router(proactive.router)

# 预算（分析的输入之一）
api_router.include_router(budgets.router)

# 系统
api_router.include_router(meta.router)

__all__ = ["api_router"]
