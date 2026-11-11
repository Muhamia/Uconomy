"""AI 编排层：大模型优先，规则兜底。

对上层（services）只暴露 4 个方法：
    - parse_expense_text   自然语言 -> 候选账单
    - narrate_summary      周期统计 -> 一句话总结
    - narrate_attribution  两期差异 -> 归因结论
    - suggest_tips         统计特征 -> 省钱建议列表

每个方法都保证"永远有结果"：大模型不可用/输出不合规时自动走规则实现。
"""

from __future__ import annotations

import json
import logging
from datetime import datetime
from functools import lru_cache
from typing import Any, Dict, List, Optional, Sequence

from app.ai import prompts, rules
from app.ai.base import CategoryOption, ParseOutcome
from app.ai.llm import LLMClient
from app.core.config import Settings, get_settings
from app.core.timeutil import get_tz, to_utc

logger = logging.getLogger(__name__)


class AIEngine:
    """AI 能力统一入口。"""

    def __init__(self, settings: Optional[Settings] = None, client: Optional[LLMClient] = None) -> None:
        self.settings = settings or get_settings()
        self.client = client or LLMClient(self.settings)

    # ------------------------------------------------------------ 解析记账
    def parse_expense_text(
        self,
        text: str,
        options: Sequence[CategoryOption],
        tz_name: Optional[str] = None,
        default_type: str = "expense",
        now_local: Optional[datetime] = None,
    ) -> ParseOutcome:
        """解析自然语言记账。"""
        tz = get_tz(tz_name)
        now_local = now_local or datetime.now(tz)

        # ---------- 1) 大模型 ----------
        if self.client.available:
            try:
                raw = self.client.chat_json(
                    prompts.PARSER_SYSTEM,
                    prompts.build_parser_prompt(
                        text=text,
                        options=options,
                        now_local_iso=now_local.isoformat(timespec="seconds"),
                        timezone=str(tz),
                        default_type=default_type,
                    ),
                )
                items, warnings = self._validate_llm_items(raw, options, tz_name, default_type)
                if items:
                    return ParseOutcome(items=items, warnings=warnings, engine="llm")
                logger.info("大模型解析结果为空，回退规则引擎")
            except Exception as exc:  # noqa: BLE001
                logger.warning("大模型解析异常，回退规则引擎: %s", exc)

        # ---------- 2) 规则兜底 ----------
        items_rule, warnings_rule = rules.parse_text(
            text=text,
            options=options,
            tz_name=tz_name,
            default_type=default_type,
            now_local=now_local,
        )
        return ParseOutcome(items=items_rule, warnings=warnings_rule, engine="rule")

    def _validate_llm_items(
        self,
        raw: Optional[Dict[str, Any]],
        options: Sequence[CategoryOption],
        tz_name: Optional[str],
        default_type: str,
    ) -> tuple[List[Dict[str, Any]], List[str]]:
        """校验并规范化大模型输出，任何不合规条目直接丢弃。"""
        if not raw:
            return [], []
        raw_items = raw.get("items")
        if not isinstance(raw_items, list):
            return [], []

        by_name = {o.name: o for o in options}
        fallback_cat = self._fallback_category(options, default_type)
        warnings: List[str] = [str(w) for w in raw.get("warnings") or [] if str(w).strip()]
        items: List[Dict[str, Any]] = []

        for raw_item in raw_items:
            if not isinstance(raw_item, dict):
                continue
            try:
                amount = float(raw_item.get("amount"))
            except (TypeError, ValueError):
                continue
            if amount <= 0 or amount > 1_000_000_000:
                continue

            kind = raw_item.get("type") if raw_item.get("type") in ("expense", "income") else default_type
            cat = by_name.get(str(raw_item.get("category") or "").strip())
            if cat is not None and cat.kind != kind:
                cat = None
            if cat is None:
                cat = self._fallback_category(options, kind)

            occurred_at = self._parse_iso(raw_item.get("occurred_at"), tz_name)
            note = str(raw_item.get("note") or "")[:100] or None
            merchant = str(raw_item.get("merchant") or "")[:32] or None
            confidence = raw_item.get("confidence")
            try:
                confidence = max(0.0, min(float(confidence), 0.99))
            except (TypeError, ValueError):
                confidence = 0.8

            original_amount = raw_item.get("original_amount")
            try:
                original_amount = float(original_amount) if original_amount is not None else None
            except (TypeError, ValueError):
                original_amount = None

            items.append(
                {
                    "type": kind,
                    "amount": round(amount, 2),
                    "original_amount": round(original_amount, 2) if original_amount else None,
                    "category_id": cat.id if cat else None,
                    "category_name": cat.name if cat else "其他",
                    "occurred_at": occurred_at,
                    "merchant": merchant,
                    "note": note,
                    "confidence": round(confidence, 2),
                    "meta": {"source": "llm"},
                }
            )

        if items and all(i["category_id"] is None for i in items):
            warnings.append("未匹配到具体分类，已归入「其他」")
        return items, warnings

    @staticmethod
    def _fallback_category(options: Sequence[CategoryOption], kind: str) -> Optional[CategoryOption]:
        """兜底分类：优先「其他」/「其他收入」，否则取该类型第一个分类。"""
        preferred = "其他" if kind == "expense" else "其他收入"
        for opt in options:
            if opt.kind == kind and opt.name == preferred:
                return opt
        for opt in options:
            if opt.kind == kind:
                return opt
        return None

    @staticmethod
    def _parse_iso(value: Any, tz_name: Optional[str]) -> str:
        """把模型返回的时间统一成 UTC 的 ISO 字符串（带 Z）。"""
        tz = get_tz(tz_name)
        if isinstance(value, str) and value:
            try:
                dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
                return to_utc(dt, tz).isoformat(timespec="seconds") + "Z"
            except ValueError:
                pass
        return to_utc(datetime.now(tz), tz).isoformat(timespec="seconds") + "Z"

    # ------------------------------------------------------------ 总结话术
    def narrate_summary(self, stats: Dict[str, Any]) -> tuple[str, str]:
        """生成周期总结，返回 ``(文本, engine)``。"""
        rule_text = rules.summary_narrative(stats)
        if self.client.available:
            raw = self.client.chat_json(
                prompts.SUMMARY_SYSTEM,
                json.dumps(stats, ensure_ascii=False, default=str),
                temperature=0.3,
                max_tokens=400,
            )
            text = (raw or {}).get("narrative")
            if isinstance(text, str) and 5 <= len(text) <= 800:
                return text.strip(), "llm"
        return rule_text, "rule"

    def narrate_attribution(self, result: Dict[str, Any]) -> tuple[str, str]:
        """生成归因结论，返回 ``(文本, engine)``。"""
        rule_text = rules.attribution_narrative(result)
        if self.client.available:
            raw = self.client.chat_json(
                prompts.ATTRIBUTION_SYSTEM,
                json.dumps(result, ensure_ascii=False, default=str),
                temperature=0.3,
                max_tokens=500,
            )
            text = (raw or {}).get("narrative")
            if isinstance(text, str) and 5 <= len(text) <= 900:
                return text.strip(), "llm"
        return rule_text, "rule"

    def suggest_tips(self, stats: Dict[str, Any]) -> tuple[List[Dict[str, Any]], str]:
        """生成省钱建议，返回 ``(建议列表, engine)``。"""
        rule_tips = rules.saving_tips(stats)
        if self.client.available:
            raw = self.client.chat_json(
                prompts.TIPS_SYSTEM,
                json.dumps(stats, ensure_ascii=False, default=str),
                temperature=0.5,
                max_tokens=800,
            )
            tips = (raw or {}).get("tips")
            if isinstance(tips, list) and tips:
                normalized: List[Dict[str, Any]] = []
                for tip in tips[:4]:
                    if not isinstance(tip, dict) or not tip.get("title") or not tip.get("detail"):
                        continue
                    estimate = tip.get("saving_estimate")
                    try:
                        estimate = round(float(estimate), 2) if estimate is not None else None
                    except (TypeError, ValueError):
                        estimate = None
                    severity = tip.get("severity") if tip.get("severity") in ("info", "warning", "critical") else "info"
                    normalized.append(
                        {
                            "type": str(tip.get("type") or "general"),
                            "title": str(tip["title"])[:60],
                            "detail": str(tip["detail"])[:300],
                            "severity": severity,
                            "savingEstimate": estimate,
                            "categoryId": tip.get("category_id"),
                        }
                    )
                if normalized:
                    return normalized, "llm"
        return rule_tips, "rule"


@lru_cache
def get_ai_engine() -> AIEngine:
    """全局单例（连接池复用）。"""
    return AIEngine()
