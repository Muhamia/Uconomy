"""全局异常处理与请求日志中间件。

目标：**任何**异常都返回统一 JSON 结构，绝不把堆栈暴露给客户端。
"""

from __future__ import annotations

import logging
import time
import uuid
from typing import Any, Dict

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.core.exceptions import AppException, ErrorCode
from app.core.response import fail

logger = logging.getLogger("uconomy.api")


def _errors_from_validation(exc: RequestValidationError) -> list[Dict[str, Any]]:
    """把 Pydantic 校验错误转成 ``[{field, message}]``。"""
    errors: list[Dict[str, Any]] = []
    for item in exc.errors():
        loc = [str(part) for part in item.get("loc", []) if part not in ("body", "query", "path")]
        errors.append({"field": ".".join(loc) or None, "message": item.get("msg", "参数不合法")})
    return errors


def register_exception_handlers(app: FastAPI) -> None:
    """注册全局异常处理器。"""

    @app.exception_handler(AppException)
    async def handle_app_exception(request: Request, exc: AppException) -> JSONResponse:
        body = fail(
            code=exc.error.code,
            message=exc.error.message,
            status=exc.error.http_status,
            errors=exc.errors,
            detail=exc.detail,
        )
        # 4xx 属于预期内，用 warn；5xx 用 error 并带堆栈
        if exc.error.http_status >= 500:
            logger.error("业务异常(5xx) %s %s: %s", request.method, request.url.path, exc.detail)
        else:
            logger.warning("业务异常 %s %s: %s %s", request.method, request.url.path, exc.error.message, exc.detail or "")
        return JSONResponse(status_code=exc.error.http_status, content=body)

    @app.exception_handler(RequestValidationError)
    async def handle_validation(request: Request, exc: RequestValidationError) -> JSONResponse:
        body = fail(
            code=ErrorCode.BAD_REQUEST.code,
            message=ErrorCode.BAD_REQUEST.message,
            status=400,
            errors=_errors_from_validation(exc),
        )
        return JSONResponse(status_code=400, content=body)

    @app.exception_handler(StarletteHTTPException)
    async def handle_http(request: Request, exc: StarletteHTTPException) -> JSONResponse:
        message = exc.detail if isinstance(exc.detail, str) else "请求失败"
        body = fail(code=exc.status_code * 100, message=message, status=exc.status_code)
        return JSONResponse(status_code=exc.status_code, content=body, headers=getattr(exc, "headers", None))

    @app.exception_handler(Exception)
    async def handle_unexpected(request: Request, exc: Exception) -> JSONResponse:
        logger.exception("未捕获异常 %s %s", request.method, request.url.path)
        body = fail(
            code=ErrorCode.SYSTEM_ERROR.code,
            message=ErrorCode.SYSTEM_ERROR.message,
            status=500,
        )
        return JSONResponse(status_code=500, content=body)


def register_middlewares(app: FastAPI) -> None:
    """请求 ID + 耗时日志。"""

    @app.middleware("http")
    async def add_request_context(request: Request, call_next):
        request_id = request.headers.get("X-Request-Id") or uuid.uuid4().hex[:12]
        started = time.perf_counter()
        response = await call_next(request)
        elapsed_ms = (time.perf_counter() - started) * 1000
        response.headers["X-Request-Id"] = request_id
        response.headers["X-Elapsed-Ms"] = f"{elapsed_ms:.1f}"
        if not request.url.path.startswith(("/docs", "/openapi", "/redoc")):
            logger.info(
                "%s %s -> %s %.1fms reqId=%s",
                request.method,
                request.url.path,
                response.status_code,
                elapsed_ms,
                request_id,
            )
        return response
