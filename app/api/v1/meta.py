"""系统接口：健康检查与运行时配置探查（不含任何密钥）。"""

from __future__ import annotations

from fastapi import APIRouter

from app.ai.engine import get_ai_engine
from app.core.config import get_settings
from app.core.response import ok
from app.schemas.common import ApiResponse

router = APIRouter(tags=["系统"])
settings = get_settings()


@router.get("/health", response_model=ApiResponse[dict], summary="健康检查（负载均衡/探针用）")
def health() -> dict:
    return ok({"status": "up", "env": settings.ENV, "version": settings.APP_VERSION})


@router.get("/meta/ai", response_model=ApiResponse[dict], summary="当前 AI 引擎状态")
def ai_status() -> dict:
    """客户端可用它决定是否展示"AI 解析中"的文案。"""
    engine = get_ai_engine()
    return ok(
        {
            "enabled": settings.AI_ENABLED,
            "llmAvailable": bool(engine.client.available),
            "model": settings.AI_MODEL if engine.client.available else None,
            "fallback": "rule",
            "message": "已接入大模型，解析失败会自动回退到本地规则引擎"
            if engine.client.available
            else "未配置 AI_API_KEY，当前使用本地中文规则引擎（功能完整可离线运行）",
        }
    )
