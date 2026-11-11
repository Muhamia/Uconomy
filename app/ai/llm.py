"""OpenAI 兼容协议的大模型客户端。

为什么用 httpx 直接调 REST 而不是官方 SDK：
- 只需要一个 ``/chat/completions``，几十行代码即可；
- 换供应商（DeepSeek / 通义千问 / Moonshot / 本地 Ollama / vLLM）只改 ``AI_BASE_URL`` 与 ``AI_MODEL``；
- 避免额外的 SDK 版本耦合。

可靠性处理：
- 超时、连接失败、5xx 会按 ``AI_MAX_RETRIES`` 重试（指数退避）；
- 4xx（如不支持 response_format）会降级重试一次纯文本模式；
- 所有异常都被吞掉并返回 ``None``，由上层回退到规则引擎，绝不影响主流程。
"""

from __future__ import annotations

import json
import logging
import re
import time
from typing import Any, Dict, List, Optional

import httpx

from app.core.config import Settings, get_settings

logger = logging.getLogger(__name__)

_CODE_FENCE = re.compile(r"^```(?:json)?\s*|\s*```$", re.IGNORECASE)


class LLMClient:
    """最小可用的大模型 JSON 调用客户端。"""

    def __init__(self, settings: Optional[Settings] = None) -> None:
        self.settings = settings or get_settings()
        self._client: Optional[httpx.Client] = None

    # ---------------------------------------------------------------- 状态
    @property
    def available(self) -> bool:
        """是否具备调用条件。"""
        return self.settings.ai_ready

    def _get_client(self) -> httpx.Client:
        """惰性创建连接池，避免未配置 AI 时也建立网络连接。"""
        if self._client is None:
            self._client = httpx.Client(
                base_url=self.settings.AI_BASE_URL.rstrip("/"),
                timeout=self.settings.AI_TIMEOUT,
                headers={
                    "Authorization": f"Bearer {self.settings.AI_API_KEY}",
                    "Content-Type": "application/json",
                },
            )
        return self._client

    def close(self) -> None:
        if self._client is not None:
            self._client.close()
            self._client = None

    # ---------------------------------------------------------------- 调用
    def chat_json(
        self,
        system_prompt: str,
        user_prompt: str,
        temperature: float = 0.1,
        max_tokens: int = 800,
        json_mode: bool = True,
    ) -> Optional[Dict[str, Any]]:
        """请求大模型并解析为 JSON 对象；任何失败都返回 ``None``。"""
        if not self.available:
            return None

        payload: Dict[str, Any] = {
            "model": self.settings.AI_MODEL,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ],
            "temperature": temperature,
            "max_tokens": max_tokens,
        }
        if json_mode:
            payload["response_format"] = {"type": "json_object"}

        attempts = max(1, int(self.settings.AI_MAX_RETRIES) + 1)
        for attempt in range(1, attempts + 1):
            try:
                resp = self._get_client().post("/chat/completions", json=payload)
                if resp.status_code == 400 and json_mode:
                    # 部分兼容实现不支持 response_format，去掉后重试一次
                    logger.warning("LLM 不支持 response_format，降级为纯文本模式: %s", resp.text[:200])
                    json_mode = False
                    payload.pop("response_format", None)
                    continue
                resp.raise_for_status()
                data = resp.json()
                content = (data.get("choices") or [{}])[0].get("message", {}).get("content", "")
                return self._parse_json(content)
            except (httpx.HTTPError, ValueError, KeyError, IndexError) as exc:
                logger.warning("LLM 调用失败(第 %s/%s 次): %s", attempt, attempts, exc)
                if attempt < attempts:
                    time.sleep(min(2 ** (attempt - 1), 4))
            except Exception as exc:  # noqa: BLE001 - 兜底，保证不影响主流程
                logger.warning("LLM 调用出现未知异常: %s", exc)
                break
        return None

    @staticmethod
    def _parse_json(content: str) -> Optional[Dict[str, Any]]:
        """从模型输出中提取 JSON（兼容 markdown 代码块包裹）。"""
        if not content:
            return None
        text = _CODE_FENCE.sub("", content.strip())
        try:
            result = json.loads(text)
            return result if isinstance(result, dict) else {"data": result}
        except json.JSONDecodeError:
            # 尝试截取第一个完整 JSON 对象
            start = text.find("{")
            end = text.rfind("}")
            if start >= 0 and end > start:
                try:
                    return json.loads(text[start : end + 1])
                except json.JSONDecodeError:
                    return None
        return None


def build_messages(system: str, user: str) -> List[Dict[str, str]]:
    """便于单测/复用的消息构造函数。"""
    return [{"role": "system", "content": system}, {"role": "user", "content": user}]
