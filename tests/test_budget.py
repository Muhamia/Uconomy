"""分类管理与预算测试。"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

from conftest import category_id


def month(offset: int = 0) -> str:
    first = datetime.now(timezone.utc).replace(day=1, hour=0, minute=0, second=0, microsecond=0)
    year, mon = first.year, first.month - offset
    while mon <= 0:
        mon += 12
        year -= 1
    return f"{year:04d}-{mon:02d}"


def test_create_update_delete_category(client, user):
    resp = client.post(
        "/api/v1/categories",
        json={"name": "宠物", "kind": "expense", "icon": "paw", "keywords": ["猫粮", "狗粮"]},
        headers=user["headers"],
    )
    assert resp.status_code == 201, resp.text
    cat = resp.json()["data"]
    assert cat["name"] == "宠物"
    assert cat["keywords"] == ["猫粮", "狗粮"]
    assert cat["isSystem"] is False

    resp = client.patch(
        f"/api/v1/categories/{cat['id']}",
        json={"name": "萌宠", "sort_order": 3},
        headers=user["headers"],
    )
    assert resp.status_code == 200
    assert resp.json()["data"]["name"] == "萌宠"

    assert client.delete(f"/api/v1/categories/{cat['id']}", headers=user["headers"]).status_code == 200
    names = [c["name"] for c in client.get("/api/v1/categories", headers=user["headers"]).json()["data"]]
    assert "萌宠" not in names


def test_duplicate_category_name_conflict(client, user):
    resp = client.post(
        "/api/v1/categories",
        json={"name": "餐饮", "kind": "expense"},
        headers=user["headers"],
    )
    assert resp.status_code == 409
    assert resp.json()["code"] == 40901  # 同名分类


def test_filter_categories_by_kind(client, user):
    rows = client.get("/api/v1/categories", params={"kind": "income"}, headers=user["headers"]).json()["data"]
    assert rows and all(r["kind"] == "income" for r in rows)


def test_budget_upsert_and_usage(client, user):
    cat = category_id(user, "餐饮")
    occurred = datetime.now(timezone.utc) - timedelta(days=1)
    client.post(
        "/api/v1/transactions",
        json={"amount": 300, "category_id": cat, "occurred_at": occurred.isoformat()},
        headers=user["headers"],
    )

    resp = client.put(
        "/api/v1/budgets",
        json={"period": month(), "category_id": cat, "amount": 1000},
        headers=user["headers"],
    )
    assert resp.status_code == 200, resp.text
    budget = resp.json()["data"]
    assert budget["used"] == 300.0
    assert budget["usageRatio"] == 0.3
    assert budget["exceeded"] is False

    # 重复 PUT 是 upsert，不应产生第二条
    again = client.put(
        "/api/v1/budgets",
        json={"period": month(), "category_id": cat, "amount": 200},
        headers=user["headers"],
    ).json()["data"]
    assert again["id"] == budget["id"]
    assert again["amount"] == 200.0
    assert again["exceeded"] is True

    rows = client.get("/api/v1/budgets", params={"period": month()}, headers=user["headers"]).json()["data"]
    assert len(rows) == 1

    assert client.delete(f"/api/v1/budgets/{budget['id']}", headers=user["headers"]).status_code == 200
    assert client.get("/api/v1/budgets", params={"period": month()}, headers=user["headers"]).json()["data"] == []


def test_budget_defaults_to_current_month(client, user):
    resp = client.get("/api/v1/budgets", headers=user["headers"])
    assert resp.status_code == 200
    assert resp.json()["data"] == []


def test_total_budget(client, user):
    resp = client.put(
        "/api/v1/budgets",
        json={"period": month(1), "category_id": None, "amount": 5000},
        headers=user["headers"],
    )
    assert resp.status_code == 200, resp.text
    data = resp.json()["data"]
    assert data["categoryId"] is None
    assert data["amount"] == 5000.0
