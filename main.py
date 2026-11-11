"""Uconomy 记账后端应用入口。

启动方式（二选一）：

    python main.py
    uvicorn main:app --host 0.0.0.0 --port 8000 --reload

默认监听 **0.0.0.0:8000**，接口前缀 **/api/v1**，交互式文档 **/docs**。
"""

from __future__ import annotations

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app import __version__
from app.api.errors import register_exception_handlers, register_middlewares
from app.api.v1 import api_router
from app.core.config import get_settings
from app.core.database import engine, init_db
from app.core.response import ok
from app.core.scheduler import shutdown_scheduler, start_scheduler

settings = get_settings()

logging.basicConfig(
    level=logging.DEBUG if settings.DEBUG else logging.INFO,
    format="%(asctime)s | %(levelname)-7s | %(name)s | %(message)s",
)
# httpx 的 INFO 日志会打印每次请求，开发期噪音较大
logging.getLogger("httpx").setLevel(logging.WARNING)
logger = logging.getLogger("uconomy")


@asynccontextmanager
async def lifespan(app: FastAPI):
    """启动：建表 + 启动定时任务；关闭：停止定时任务、释放连接池。"""
    init_db()
    logger.info("数据库就绪: %s", settings.DATABASE_URL)
    if settings.ENABLE_SCHEDULER:
        start_scheduler()
    logger.info("%s v%s 启动完成 -> http://%s:%s/api/v1 (docs: /docs)", settings.APP_NAME, __version__, settings.HOST, settings.PORT)
    yield
    shutdown_scheduler()
    engine.dispose()
    logger.info("服务已关闭")


app = FastAPI(
    title=settings.APP_NAME,
    version=__version__,
    description=(
        "AI 记账 App 后端服务。\n\n"
        "**主功能 1 录入**：`POST /api/v1/previews/parse` 自然语言记账（两步确认）；"
        "`POST /api/v1/notifications/ingest` 通知抓取自动记账。\n\n"
        "**主功能 2 分析**：`GET /api/v1/analysis/summary` 周期总结；"
        "`GET /api/v1/analysis/attribution` 归因分析。\n\n"
        "**主功能 3 主动**：`GET /api/v1/proactive/regret-surveys` 后悔度调查；"
        "`GET /api/v1/proactive/daily-check` 漏记提醒；"
        "`GET /api/v1/proactive/saving-tips` 省钱建议。\n\n"
        "统一响应结构：`{code, message, data, timestamp}`；错误码见 README。"
    ),
    lifespan=lifespan,
    docs_url="/docs",
    redoc_url="/redoc",
    openapi_url="/openapi.json",
)

# 跨域：Android 原生请求不受限，这里主要给 Web 调试页/小程序用
app.add_middleware(
    CORSMiddleware,
    allow_origins=settings.cors_origin_list,
    allow_credentials="*" not in settings.cors_origin_list,
    allow_methods=["*"],
    allow_headers=["*"],
    expose_headers=["X-Request-Id", "X-Elapsed-Ms"],
)

register_middlewares(app)
register_exception_handlers(app)

app.include_router(api_router, prefix="/api/v1")


@app.get("/", tags=["系统"], summary="服务信息与接口索引")
def root() -> dict:
    return ok(
        {
            "app": settings.APP_NAME,
            "version": __version__,
            "env": settings.ENV,
            "baseUrl": "/api/v1",
            "docs": "/docs",
            "openapi": "/openapi.json",
            "features": {
                "aiParse": True,
                "llmEnabled": bool(settings.AI_ENABLED and settings.AI_API_KEY),
                "notifications": True,
                "analysis": True,
                "proactive": True,
                "scheduler": settings.ENABLE_SCHEDULER,
            },
        }
    )


if __name__ == "__main__":  # pragma: no cover
    import uvicorn

    uvicorn.run(
        "main:app",
        host=settings.HOST,
        port=settings.PORT,
        reload=settings.DEBUG,
        log_level="info" if not settings.DEBUG else "debug",
    )
