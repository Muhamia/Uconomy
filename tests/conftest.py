"""pytest 公共夹具。

要点：
- **在导入应用前**设置环境变量，保证 ``Settings`` 使用独立的测试库；
- 使用真实 SQLite 文件（非内存），避免多线程连接看到不同数据库；
- 每个测试用独立用户，互不影响。
"""

from __future__ import annotations

import os
import uuid
from pathlib import Path

import pytest

DB_FILE = Path(__file__).parent / "test_uconomy.db"
if DB_FILE.exists():
    DB_FILE.unlink()

os.environ["DATABASE_URL"] = f"sqlite:///{DB_FILE.as_posix()}"
os.environ["ENABLE_SCHEDULER"] = "false"
os.environ["AI_API_KEY"] = ""  # 强制走规则引擎，测试结果可复现
os.environ["AI_ENABLED"] = "false"
os.environ["JWT_SECRET"] = "test-secret-key-for-pytest-only-0123456789"
os.environ["ENV"] = "test"

from fastapi.testclient import TestClient  # noqa: E402

import main  # noqa: E402
from app.core.database import SessionLocal, init_db  # noqa: E402


@pytest.fixture(scope="session")
def client() -> TestClient:
    """整个测试会话共享一个应用实例。"""
    init_db()
    with TestClient(main.app) as test_client:
        yield test_client


@pytest.fixture()
def db():
    """直接访问数据库（用于构造历史数据）。"""
    session = SessionLocal()
    try:
        yield session
    finally:
        session.close()


@pytest.fixture()
def user(client: TestClient) -> dict:
    """注册一个全新用户，返回 id / headers / 分类列表。"""
    email = f"user-{uuid.uuid4().hex[:8]}@test.com"
    resp = client.post(
        "/api/v1/auth/register",
        json={"email": email, "username": "tester", "password": "pass1234"},
    )
    assert resp.status_code == 201, resp.text
    data = resp.json()["data"]
    headers = {"Authorization": f"Bearer {data['tokens']['accessToken']}"}
    categories = client.get("/api/v1/categories", headers=headers).json()["data"]
    return {
        "id": data["user"]["id"],
        "email": email,
        "password": "pass1234",
        "headers": headers,
        "categories": categories,
        "refreshToken": data["tokens"]["refreshToken"],
    }


def category_id(user: dict, name: str) -> int:
    """按分类名取 id（默认分类随注册自动创建）。"""
    for item in user["categories"]:
        if item["name"] == name:
            return item["id"]
    raise AssertionError(f"分类不存在: {name}")
