"""通知自动录入（脱敏文本 → 待归类 → 归类/忽略）测试。"""

from __future__ import annotations

from datetime import datetime, timezone

from conftest import category_id

PAY_CONTENT = "微信支付凭证：您向星巴克咖啡支付￥32.00，余额￥120.00"
REFUND_CONTENT = "支付宝：您的订单发生退款，退款金额 45.00 元已到账"


def ingest(client, user, items):
    return client.post(
        "/api/v1/notifications/ingest",
        json={"items": items},
        headers=user["headers"],
    )


def test_ingest_extracts_amount_as_expense(client, user):
    resp = ingest(
        client,
        user,
        [
            {
                "package_name": "com.tencent.mm",
                "app_label": "微信",
                "title": "微信支付",
                "content": PAY_CONTENT,
                "posted_at": datetime.now(timezone.utc).isoformat(),
            }
        ],
    )
    assert resp.status_code in (200, 201), resp.text

    pending = client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"]
    assert len(pending) == 1
    item = pending[0]
    assert item["amount"] == 32.0
    assert item["status"] == "pending"
    assert item["suggestedCategoryId"] is not None
    assert item["confidence"] is not None


def test_ingest_ignores_refund_and_non_payment(client, user):
    ingest(
        client,
        user,
        [
            {"package_name": "com.eg.android", "content": REFUND_CONTENT},
            {"package_name": "com.tencent.mm", "content": "张三：晚上一起吃饭吗"},
        ],
    )
    # 退款/聊天文本不应生成待归类记录（或至少金额不被误判为收入）
    pending = client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"]
    assert all(item["merchant"] != "支付宝" or item["amount"] != 45.0 for item in pending)


def test_duplicate_ingest_is_idempotent(client, user):
    payload = [{"package_name": "com.tencent.mm", "content": PAY_CONTENT, "posted_at": "2026-03-01T10:00:00+00:00"}]
    ingest(client, user, payload)
    ingest(client, user, payload)
    pending = client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"]
    assert len(pending) == 1, "同一条通知重复上报不应重复入库"


def test_categorize_creates_transaction(client, user):
    ingest(client, user, [{"package_name": "com.tencent.mm", "content": PAY_CONTENT}])
    item = client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"][0]
    cat = category_id(user, "餐饮")

    resp = client.post(
        f"/api/v1/notifications/{item['id']}/categorize",
        json={"category_id": cat},
        headers=user["headers"],
    )
    assert resp.status_code in (200, 201), resp.text
    tx = resp.json()["data"]
    assert tx["amount"] == 32.0
    assert tx["source"] == "auto"  # 通知自动录入
    assert tx["categoryId"] == cat

    pending = client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"]
    assert pending == []


def test_ignore_notification(client, user):
    ingest(client, user, [{"package_name": "com.tencent.mm", "content": PAY_CONTENT}])
    item = client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"][0]
    resp = client.post(f"/api/v1/notifications/{item['id']}/ignore", json={}, headers=user["headers"])
    assert resp.status_code == 200
    assert resp.json()["data"]["status"] == "ignored"


def test_bulk_ignore(client, user):
    ingest(
        client,
        user,
        [
            {"package_name": "com.tencent.mm", "content": PAY_CONTENT},
            {"package_name": "com.tencent.mm", "content": PAY_CONTENT.replace("32.00", "66.00")},
        ],
    )
    ids = [i["id"] for i in client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"]]
    assert len(ids) == 2
    resp = client.post(
        "/api/v1/notifications/bulk",
        json={"ids": ids, "action": "ignore"},
        headers=user["headers"],
    )
    assert resp.status_code == 200
    assert client.get("/api/v1/notifications/pending", headers=user["headers"]).json()["data"] == []
