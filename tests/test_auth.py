"""认证与用户资料测试。"""

from __future__ import annotations


def test_register_creates_default_categories(client, user):
    """注册后自动生成默认分类，且支出/收入都有。"""
    kinds = {c["kind"] for c in user["categories"]}
    assert kinds == {"expense", "income"}
    assert len(user["categories"]) >= 6


def test_register_duplicate_email_conflict(client, user):
    resp = client.post(
        "/api/v1/auth/register",
        json={"email": user["email"], "username": "other", "password": "pass1234"},
    )
    assert resp.status_code == 409
    assert resp.json()["code"] == 40900


def test_register_rejects_weak_password(client):
    resp = client.post(
        "/api/v1/auth/register",
        json={"email": "weak@test.com", "username": "weak", "password": "123"},
    )
    assert resp.status_code == 400
    assert resp.json()["errors"], "应返回字段级错误"


def test_login_and_refresh(client, user):
    resp = client.post("/api/v1/auth/login", json={"email": user["email"], "password": user["password"]})
    assert resp.status_code == 200
    tokens = resp.json()["data"]["tokens"]
    assert tokens["tokenType"] == "Bearer"

    resp = client.post("/api/v1/auth/refresh", json={"refresh_token": user["refreshToken"]})
    assert resp.status_code == 200
    assert resp.json()["data"]["accessToken"]


def test_login_wrong_password(client, user):
    resp = client.post("/api/v1/auth/login", json={"email": user["email"], "password": "wrong-pass1"})
    assert resp.status_code == 401
    assert resp.json()["code"] == 40101


def test_me_requires_token(client):
    resp = client.get("/api/v1/users/me")
    assert resp.status_code == 401
    assert resp.json()["code"] == 40100


def test_update_profile_and_password(client, user):
    resp = client.patch(
        "/api/v1/users/me",
        json={"nickname": "小明", "timezone": "Asia/Shanghai", "reminder_hour": 22},
        headers=user["headers"],
    )
    assert resp.status_code == 200
    assert resp.json()["data"]["nickname"] == "小明"
    assert resp.json()["data"]["reminderHour"] == 22

    resp = client.post(
        "/api/v1/users/me/password",
        json={"old_password": user["password"], "new_password": "newpass123"},
        headers=user["headers"],
    )
    assert resp.status_code == 200

    resp = client.post("/api/v1/auth/login", json={"email": user["email"], "password": "newpass123"})
    assert resp.status_code == 200
