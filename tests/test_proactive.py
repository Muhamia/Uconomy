"""主动提醒：后悔度调查 / 购买提示 / 漏记提醒 / 省钱建议。"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

from conftest import category_id


def add_past_tx(client, user, amount, days_ago, cat, merchant="店", type_="expense"):
    occurred = (datetime.now(timezone.utc) - timedelta(days=days_ago)).replace(microsecond=0)
    resp = client.post(
        "/api/v1/transactions",
        json={
            "amount": amount,
            "type": type_,
            "category_id": cat,
            "merchant": merchant,
            "occurred_at": occurred.isoformat(),
        },
        headers=user["headers"],
    )
    assert resp.status_code == 201, resp.text
    return resp.json()["data"]


def test_refresh_generates_survey_for_large_purchase(client, user):
    add_past_tx(client, user, 800, 10, category_id(user, "购物"), "数码店")

    resp = client.post("/api/v1/proactive/regret-surveys/refresh", headers=user["headers"])
    assert resp.status_code in (200, 201), resp.text
    surveys = resp.json()["data"]
    assert len(surveys) == 1
    survey = surveys[0]
    assert survey["amount"] == 800.0
    assert survey["answered"] is False
    assert survey["categoryName"] == "购物"

    # 重复刷新不应重复生成（refresh 只返回本次新增，已有调查仍在列表里）
    again = client.post("/api/v1/proactive/regret-surveys/refresh", headers=user["headers"]).json()["data"]
    assert again == []
    listed = client.get("/api/v1/proactive/regret-surveys", headers=user["headers"]).json()["data"]
    assert len(listed) == 1


def test_small_purchase_excluded(client, user):
    add_past_tx(client, user, 20, 10, category_id(user, "餐饮"))
    surveys = client.post("/api/v1/proactive/regret-surveys/refresh", headers=user["headers"]).json()["data"]
    assert surveys == []


def test_answer_survey_and_purchase_hint(client, user):
    cat = category_id(user, "购物")
    add_past_tx(client, user, 600, 12, cat, "数码店")
    add_past_tx(client, user, 900, 9, cat, "数码店")
    surveys = client.post("/api/v1/proactive/regret-surveys/refresh", headers=user["headers"]).json()["data"]
    assert len(surveys) == 2

    for survey in surveys:
        resp = client.post(
            f"/api/v1/proactive/regret-surveys/{survey['id']}/answer",
            json={"level": 3, "note": "冲动消费"},
            headers=user["headers"],
        )
        assert resp.status_code == 200, resp.text
        assert resp.json()["data"]["answered"] is True
        assert resp.json()["data"]["level"] == 3
        assert resp.json()["data"]["note"] == "冲动消费"

    hint = client.get(
        "/api/v1/proactive/purchase-hint",
        params={"categoryId": cat},
        headers=user["headers"],
    )
    assert hint.status_code == 200, hint.text
    data = hint.json()["data"]
    assert data["samples"] == 2
    assert data["warn"] is True
    assert data["level"] in ("high", "medium")
    assert data["message"]


def test_answer_unknown_survey(client, user):
    resp = client.post(
        "/api/v1/proactive/regret-surveys/999999/answer",
        json={"level": 2},
        headers=user["headers"],
    )
    assert resp.status_code == 404
    assert resp.json()["code"] == 40405


def test_daily_check_flags_missing_record(client, user):
    """过去 28 天每天都有餐饮支出，今天却为空 → 触发漏记提醒。"""
    cat = category_id(user, "餐饮")
    for i in range(1, 29):
        add_past_tx(client, user, 30, i, cat)

    resp = client.get("/api/v1/proactive/daily-check", headers=user["headers"])
    assert resp.status_code == 200, resp.text
    data = resp.json()["data"]
    assert data["reminders"], "应有漏记提醒"
    assert data["summary"]
    assert data["reminders"][0]["categoryName"] == "餐饮"


def test_saving_tips(client, user):
    cat = category_id(user, "餐饮")
    for _ in range(3):
        add_past_tx(client, user, 15, 1, cat, "奶茶店")
    add_past_tx(client, user, 2000, 2, category_id(user, "购物"), "手机店")

    resp = client.get("/api/v1/proactive/saving-tips", params={"period": "month"}, headers=user["headers"])
    assert resp.status_code == 200, resp.text
    data = resp.json()["data"]
    assert isinstance(data, dict)
    tips = data.get("tips") or []
    assert tips, "应产出省钱建议"
