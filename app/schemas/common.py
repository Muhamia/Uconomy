"""通用响应模型（用于 OpenAPI 文档，让接口契约一目了然）。

真实返回值由 ``app.core.response.ok / paginated`` 生成，结构与这里完全一致：

    { "code": 200, "message": "操作成功", "data": {...}, "timestamp": "..." }
"""

from __future__ import annotations

from typing import Generic, List, Optional, TypeVar

from pydantic import BaseModel, Field

from app.core.response import utc_now_iso

T = TypeVar("T")


class ApiResponse(BaseModel, Generic[T]):
    """统一成功响应。"""

    code: int = Field(default=200, description="业务状态码，与 HTTP 状态码基本一致")
    message: str = Field(default="操作成功")
    data: Optional[T] = Field(default=None)
    timestamp: str = Field(default_factory=utc_now_iso, description="服务器 UTC 时间")


class PageData(BaseModel, Generic[T]):
    """分页数据。"""

    items: List[T] = Field(default_factory=list)
    total: int = Field(default=0, description="总条数")
    page: int = Field(default=1)
    size: int = Field(default=20)
    totalPages: int = Field(default=0)


class PageResponse(ApiResponse[PageData[T]], Generic[T]):
    """分页响应。"""


class ErrorItem(BaseModel):
    field: Optional[str] = None
    message: str


class ErrorResponse(BaseModel):
    """统一失败响应（HTTP 状态码为 4xx/5xx）。"""

    code: int = Field(description="业务错误码，如 40402")
    message: str
    errors: List[ErrorItem] = Field(default_factory=list)
    detail: Optional[str] = None
    timestamp: str = Field(default_factory=utc_now_iso)
