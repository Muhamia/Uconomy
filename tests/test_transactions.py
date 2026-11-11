"""账单 CRUD 与分页/过滤测试。"""

from __future__ import annotations

from conftest import category_id


def create_tx(client, user, amount, *, cat=None, merchant="店", occurred_at=None, type_="expense", note=None):
    payload = {"amount": amount, "type": type_, "merchant": merchant}
    if cat is not None:
        payload["category_id"] = cat
    if occurred_at is not None:
        payload["occurred_at"] = occurred_at
    if note is not None:
        payload["note"] = note
    resp = client.post("/api/v1/transactions", json=payload, headers=user["headers"])
    assert resp.status_code == 201, resp.text
    return resp.json()["data"]


def test_create_and_get(client, user):
    cat = category_id(user, "餐饮")
    tx = create_tx(client, user, 88.5, cat=cat, merchant="海底捞")
    assert tx["amount"] == 88.5
    assert tx["categoryName"] == "餐饮"
    assert tx["currency"] == "CNY"

    resp = client.get(f"/api/v1/transactions/{tx['id']}", headers=user["headers"])
    assert resp.status_code == 200
    assert resp.json()["data"]["merchant"] == "海底捞"


def test_create_rejects_non_positive_amount(client, user):
    resp = client.post(
        "/api/v1/transactions",
        json={"amount": -5},
        headers=user["headers"],
    )
    assert resp.status_code == 400


def test_list_filters_and_pagination(client, user):
    cat_exp = category_id(user, "餐饮")
    cat_inc = category_id(user, "工资")
    create_tx(client, user, 10, cat=cat_exp, merchant="A")
    create_tx(client, user, 20, cat=cat_exp, merchant="B")
    create_tx(client, user, 3000, cat=cat_inc, merchant="C", type_="income")

    resp = client.get("/api/v1/transactions", params={"type": "expense"}, headers=user["headers"])
    assert resp.status_code == 200
    page = resp.json()["data"]
    assert page["total"] == 2
    assert all(item["type"] == "expense" for item in page["items"])

    resp = client.get(
        "/api/v1/transactions",
        params={"categoryId": cat_inc},
        headers=user["headers"],
    )
    assert resp.json()["data"]["total"] == 1

    resp = client.get(
        "/api/v1/transactions",
        params={"keyword": "B"},
        headers=user["headers"],
    )
    assert resp.json()["data"]["total"] == 1

    resp = client.get(
        "/api/v1/transactions",
        params={"page": 1, "size": 1, "sort": "-amount"},
        headers=user["headers"],
    )
    page = resp.json()["data"]
    assert len(page["items"]) == 1
    assert page["items"][0]["amount"] == 3000.0
    assert page["totalPages"] == 3


def test_update_and_soft_delete(client, user):
    tx = create_tx(client, user, 15, cat=category_id(user, "交通"))
    resp = client.patch(
        f"/api/v1/transactions/{tx['id']}",
        json={"amount": 25, "note": "改价"},
        headers=user["headers"],
    )
    assert resp.status_code == 200
    assert resp.json()["data"]["amount"] == 25.0
    assert resp.json()["data"]["note"] == "改价"

    assert client.delete(f"/api/v1/transactions/{tx['id']}", headers=user["headers"]).status_code == 200
    resp = client.get(f"/api/v1/transactions/{tx['id']}", headers=user["headers"])
    assert resp.status_code == 404
    assert resp.json()["code"] == 40402

    page = client.get("/api/v1/transactions", headers=user["headers"]).json()["data"]
    assert page["total"] == 0


def test_cross_user_access_forbidden(client, user):
    """A 的账单不能被 B 读取（水平越权防护）。"""
    import uuid

    from fastapi.testclient import TestClient

    tx = create_tx(client, user, 12, merchant="私有")
    email = f"other-{uuid.uuid4().hex[:8]}@test.com"
    reg = client.post(
        "/api/v1/auth/register",
        json={"email": email, "username": "other", "password": "pass1234"},
    ).json()["data"]
    other_headers = {"Authorization": f"Bearer {reg['tokens']['accessToken']}"}

    resp = client.get(f"/api/v1/transactions/{tx['id']}", headers=other_headers)
    assert resp.status_code in (403, 404)
    assert isinstance(TestClient, type)
