"""统计 / AI 总结 / 归因测试。"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

from conftest import category_id


def current_month() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m")


def previous_month() -> str:
    first = datetime.now(timezone.utc).replace(day=1)
    prev = first - timedelta(days=1)
    return prev.strftime("%Y-%m")


def add_tx(client, user, amount, days_ago, cat, merchant="店", type_="expense"):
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


def test_summary_aggregates_current_month(client, user):
    cat = category_id(user, "餐饮")
    add_tx(client, user, 100, 1, cat, "A")
    add_tx(client, user, 50.5, 2, cat, "B")
    add_tx(client, user, 5000, 1, category_id(user, "工资"), type_="income")

    resp = client.get(
        "/api/v1/analysis/summary",
        params={"period": "month", "date": current_month()},
        headers=user["headers"],
    )
    assert resp.status_code == 200, resp.text
    data = resp.json()["data"]
    assert data["period"] == "month"
    assert data["totalExpense"] == 150.5
    assert data["totalIncome"] == 5000.0
    assert data["net"] == 4849.5
    assert data["transactionCount"] == 3
    assert data["byCategory"][0]["categoryName"] == "餐饮"
    assert data["narrative"], "应生成汇总文案"
    assert data["engine"] == "rule"


def test_summary_comparison_with_previous_month(client, user):
    cat = category_id(user, "餐饮")
    add_tx(client, user, 400, 40, cat)  # 上月
    add_tx(client, user, 200, 1, cat)  # 本月

    data = client.get(
        "/api/v1/analysis/summary",
        params={"period": "month", "date": current_month()},
        headers=user["headers"],
    ).json()["data"]
    assert data["comparison"]["prevExpense"] == 400.0
    assert data["comparison"]["expenseChange"] == -200.0
    assert data["comparison"]["label"]


def test_summary_accepts_week_and_year(client, user):
    for period in ("day", "week", "year"):
        resp = client.get(
            "/api/v1/analysis/summary",
            params={"period": period},
            headers=user["headers"],
        )
        assert resp.status_code == 200, f"{period}: {resp.text}"
        assert resp.json()["data"]["period"] == period


def test_summary_rejects_bad_period(client, user):
    resp = client.get(
        "/api/v1/analysis/summary",
        params={"period": "quarter"},
        headers=user["headers"],
    )
    assert resp.status_code == 400
    assert resp.json()["code"] == 40002


def test_attribution_finds_driver(client, user):
    """上月只有餐饮小额，本月餐饮暴涨 → 餐饮应为第一驱动因素。"""
    cat = category_id(user, "餐饮")
    add_tx(client, user, 100, 40, cat, "老王")
    add_tx(client, user, 900, 1, cat, "老王")
    add_tx(client, user, 700, 2, cat, "老王")

    resp = client.get(
        "/api/v1/analysis/attribution",
        params={"period": "month", "date": current_month()},
        headers=user["headers"],
    )
    assert resp.status_code == 200, resp.text
    data = resp.json()["data"]
    assert data["totalExpense"] == 1600.0
    assert data["prevExpense"] == 100.0
    assert data["changeAmount"] == 1500.0
    assert data["drivers"], "应有归因明细"
    assert data["drivers"][0]["type"] == "category"
    assert data["drivers"][0]["title"] == "餐饮"
    assert data["drivers"][0]["impactAmount"] == 1500.0
    assert data["narrative"]
    assert data["engine"] == "rule"


def test_trends_and_category_stats(client, user):
    cat = category_id(user, "餐饮")
    add_tx(client, user, 60, 1, cat)
    add_tx(client, user, 40, 2, cat)

    trends = client.get(
        "/api/v1/analysis/trends",
        params={"period": "month", "limit": 6},
        headers=user["headers"],
    )
    assert trends.status_code == 200
    points = trends.json()["data"]
    assert len(points) == 6
    assert points[-1]["expense"] == 100.0

    stats = client.get(
        "/api/v1/analysis/categories",
        params={"period": "month", "type": "expense"},
        headers=user["headers"],
    )
    assert stats.status_code == 200
    rows = stats.json()["data"]
    assert rows[0]["categoryName"] == "餐饮"
    assert rows[0]["amount"] == 100.0
    assert rows[0]["count"] == 2
