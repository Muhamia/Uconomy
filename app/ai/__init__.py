"""AI 能力层。

设计目标：**AI 是增强项，不是单点依赖**。

    AIEngine  ──(优先)──> LLMClient（OpenAI 兼容协议，可切 DeepSeek/通义/本地 Ollama）
        └──────(降级)──> rules（纯本地中文规则引擎，零外部依赖、可离线演示）

任何一处大模型调用失败、超时、返回结构不合法，都会自动回退到规则引擎，
并在响应里用 ``engine`` 字段标明本次结果来自 ``llm`` 还是 ``rule``。
"""

from app.ai.base import CategoryOption, ParseOutcome
from app.ai.engine import AIEngine, get_ai_engine

__all__ = ["CategoryOption", "ParseOutcome", "AIEngine", "get_ai_engine"]
