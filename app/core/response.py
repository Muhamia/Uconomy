"""统一响应包装。

所有接口返回同一外层结构，客户端（Android）可以写一个泛型解包器：

    {
      "code": 200,
      "message": "操作成功",
      "data": { ... },
      "timestamp": "2026-11-11T09:30:00Z"
    }

分页数据放在 ``data`` 内：
    {"items": [...], "total": 100, "page": 1, "size": 20, "totalPages": 5}
"""

from datetime import datetime, timezone
from typing import Any, Dict, Optional, Sequence


def utc_now_iso() -> str:
    """当前 UTC 时间的 ISO 8601 字符串（带 Z 后缀，便于 Kotlin 解析）。"""
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def ok(data: Any = None, message: str = "操作成功", code: int = 200) -> Dict[str, Any]:
    """成功响应包装。"""
    return {
        "code": code,
        "message": message,
        "data": data,
        "timestamp": utc_now_iso(),
    }


def paginated(
    items: Sequence[Any],
    total: int,
    page: int,
    size: int,
    message: str = "查询成功",
) -> Dict[str, Any]:
    """分页响应包装。"""
    total_pages = (total + size - 1) // size if size > 0 else 0
    return ok(
        data={
            "items": list(items),
            "total": total,
            "page": page,
            "size": size,
            "totalPages": total_pages,
        },
        message=message,
    )


def fail(
    code: int,
    message: str,
    status: Optional[int] = None,
    errors: Optional[Sequence[Dict[str, Any]]] = None,
    detail: Optional[str] = None,
) -> Dict[str, Any]:
    """错误响应体（由全局异常处理器调用）。

    HTTP 状态码已表达 4xx/5xx，因此 ``status`` 参数不写入 body，保持结构简单：
    ``{code, message, data: null, timestamp, detail?, errors?}``
    """
    body: Dict[str, Any] = {
        "code": code,
        "message": message,
        "data": None,
        "timestamp": utc_now_iso(),
    }
    if detail:
        body["detail"] = detail
    if errors:
        body["errors"] = list(errors)
    return body
