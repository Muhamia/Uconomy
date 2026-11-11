"""规则引擎单元测试（不依赖数据库，直接调用 app.ai.rules）。"""

from __future__ import annotations

from app.ai import rules


def test_normalize_text_converts_fullwidth():
    assert rules.normalize_text("吃饭，２６８元：AA") == "吃饭,268元:AA"


def test_pick_amount_prefers_paid_over_balance():
    """『支付 32 元，余额 120 元』必须取 32，而不是余额。"""
    text = rules.normalize_text("微信支付凭证:您向星巴克咖啡支付¥32.00,余额¥120.00")
    amount, explicit = rules.pick_amount(text)
    assert amount == 32.0
    assert explicit is True


def test_pick_amount_ignores_remaining_quota():
    text = rules.normalize_text("本月可用额度 5000 元,今天消费 88 元")
    amount, _ = rules.pick_amount(text)
    assert amount == 88.0


def test_detect_divisor_aa():
    assert rules.detect_divisor("跟老王吃饭268,AA") == (2, "AA/对半分摊")
    assert rules.detect_divisor("4个人吃饭320")[0] == 4
    assert rules.detect_divisor("买菜30")[0] == 1


def test_extract_merchant_from_payment_text():
    text = rules.normalize_text("向星巴克咖啡支付¥32.00")
    assert rules.extract_merchant(text) == "星巴克咖啡"


def test_extract_merchant_from_chat_style():
    assert rules.extract_merchant("昨天跟老王吃饭268") == "老王"


def test_detect_kind_income_and_expense():
    assert rules.detect_kind("工资到账 12000 元") == "income"
    assert rules.detect_kind("买菜 30 元") == "expense"


def test_cn_to_number():
    assert rules.cn_to_number("一百二十八") == 128
    assert rules.cn_to_number("三十") == 30
    assert rules.cn_to_number("abc") is None


def test_parse_text_splits_multiple_clauses():
    items, warnings = rules.parse_text("早饭12元,打车35元", options=[], tz_name="Asia/Shanghai")
    assert len(items) == 2
    assert items[0]["amount"] == 12.0
    assert items[1]["amount"] == 35.0
    assert warnings == [] or isinstance(warnings, list)


def test_parse_notification_expense_when_payment_verbs():
    result = rules.parse_notification(
        content="向星巴克咖啡支付¥32.00,余额¥120.00",
        title="微信支付",
        options=[],
    )
    assert result["amount"] == 32.0
    assert result["type"] == "expense"
