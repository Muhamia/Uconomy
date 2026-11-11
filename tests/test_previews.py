"""AI 解析 / 预览 / 确认流程测试（离线规则引擎）。"""

from __future__ import annotations


def parse(client, user, text: str):
    return client.post(
        "/api/v1/previews/parse",
        json={"text": text},
        headers=user["headers"],
    )


def test_parse_aa_split_divides_amount(client, user):
    """『跟老王吃饭268,AA』应拆成 134 元、餐饮支出。"""
    resp = parse(client, user, "昨天跟老王吃饭268,AA")
    assert resp.status_code == 201, resp.text
    data = resp.json()["data"]
    assert data["engine"] == "rule"
    assert data["status"] == "pending"
    item = data["items"][0]
    assert item["amount"] == 134.0
    assert item["type"] == "expense"
    assert item["categoryName"] == "餐饮"
    assert item["originalAmount"] == 268.0
    assert item["occurredAt"].endswith("Z")


def test_parse_income_text(client, user):
    resp = parse(client, user, "工资到账 12000 元")
    assert resp.status_code == 201, resp.text
    item = resp.json()["data"]["items"][0]
    assert item["type"] == "income"
    assert item["amount"] == 12000.0


def test_parse_empty_text_rejected(client, user):
    resp = parse(client, user, "   ")
    assert resp.status_code in (400, 422)
    assert resp.json()["code"] in (40000, 42200)


def test_parse_rejects_text_without_amount(client, user):
    resp = parse(client, user, "今天心情不错")
    assert resp.status_code == 422
    assert resp.json()["code"] == 42200


def test_confirm_creates_transaction_and_is_single_use(client, user):
    pid = parse(client, user, "打车 35 元").json()["data"]["previewId"]

    resp = client.post(f"/api/v1/previews/{pid}/confirm", json={}, headers=user["headers"])
    assert resp.status_code in (200, 201), resp.text
    created = resp.json()["data"]
    assert len(created) == 1
    assert created[0]["amount"] == 35.0
    assert created[0]["source"] == "ai"  # 经 AI 解析后确认

    # 同一预览不能重复确认
    again = client.post(f"/api/v1/previews/{pid}/confirm", json={}, headers=user["headers"])
    assert again.status_code == 409


def test_confirm_with_override(client, user):
    pid = parse(client, user, "奶茶 18 元").json()["data"]["previewId"]
    cat = next(c["id"] for c in user["categories"] if c["name"] == "餐饮")
    resp = client.post(
        f"/api/v1/previews/{pid}/confirm",
        json={"items": [{"amount": 20, "category_id": cat, "merchant": "喜茶", "note": "改价"}]},
        headers=user["headers"],
    )
    assert resp.status_code in (200, 201), resp.text
    tx = resp.json()["data"][0]
    assert tx["amount"] == 20.0
    assert tx["merchant"] == "喜茶"
    assert tx["categoryId"] == cat


def test_confirm_partial_override_keeps_parsed_fields(client, user):
    """只改金额时，分类/商户/时间应沿用解析结果，而不是被默认值覆盖。"""
    parsed = parse(client, user, "昨天跟老王吃饭268,AA").json()["data"]
    pid = parsed["previewId"]
    parsed_item = parsed["items"][0]
    resp = client.post(
        f"/api/v1/previews/{pid}/confirm",
        json={"items": [{"amount": 150}]},  # 仅改金额，其余省略
        headers=user["headers"],
    )
    assert resp.status_code in (200, 201), resp.text
    tx = resp.json()["data"][0]
    assert tx["amount"] == 150.0
    assert tx["categoryId"] == parsed_item["categoryId"]
    assert tx["merchant"] == parsed_item["merchant"]
    assert tx["originalAmount"] == parsed_item["originalAmount"]


def test_confirm_camel_case_roundtrip(client, user):
    """Android 端把预览 JSON 原样回传（camelCase）也要能正确落库。"""
    parsed = parse(client, user, "打车 36 元").json()["data"]
    pid = parsed["previewId"]
    resp = client.post(
        f"/api/v1/previews/{pid}/confirm",
        json={"items": [parsed["items"][0]]},
        headers=user["headers"],
    )
    assert resp.status_code in (200, 201), resp.text
    tx = resp.json()["data"][0]
    assert tx["amount"] == parsed["items"][0]["amount"]
    assert tx["categoryId"] == parsed["items"][0]["categoryId"]


def test_cancel_preview_then_confirm_fails(client, user):
    pid = parse(client, user, "买书 59 元").json()["data"]["previewId"]
    assert client.post(f"/api/v1/previews/{pid}/cancel", headers=user["headers"]).status_code == 200
    resp = client.post(f"/api/v1/previews/{pid}/confirm", json={}, headers=user["headers"])
    assert resp.status_code >= 400


def test_preview_not_found(client, user):
    resp = client.get("/api/v1/previews/not-exists", headers=user["headers"])
    assert resp.status_code == 404
    assert resp.json()["code"] == 40403
