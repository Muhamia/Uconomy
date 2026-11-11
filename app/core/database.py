"""数据库连接与会话管理。

- 使用 SQLAlchemy 2.0 的同步 API（FastAPI 会把同步端点放到线程池执行）。
- SQLite 需要额外打开外键约束，并放开 ``check_same_thread`` 以便线程池复用连接。
- ``get_db`` 作为 FastAPI 依赖，保证每个请求一个 Session、请求结束自动关闭。
"""

from typing import Generator

from sqlalchemy import create_engine, event
from sqlalchemy.orm import DeclarativeBase, Session, sessionmaker

from app.core.config import get_settings

settings = get_settings()

# SQLite 在多线程下需要关闭 check_same_thread；其他数据库不需要该参数
_connect_args = {"check_same_thread": False} if settings.is_sqlite else {}

engine = create_engine(
    settings.DATABASE_URL,
    connect_args=_connect_args,
    pool_pre_ping=True,      # 取连接前先探活，避免使用失效连接
    future=True,
    echo=False,              # 需要看 SQL 时打开
)


if settings.is_sqlite:  # pragma: no cover - 仅 SQLite 分支

    @event.listens_for(engine, "connect")
    def _set_sqlite_pragma(dbapi_connection, _connection_record):  # noqa: ANN001
        """SQLite 默认不校验外键，这里显式开启。"""
        cursor = dbapi_connection.cursor()
        cursor.execute("PRAGMA foreign_keys=ON")
        cursor.close()


SessionLocal = sessionmaker(
    bind=engine,
    autocommit=False,
    autoflush=False,
    expire_on_commit=False,   # 提交后仍可读取对象属性，避免额外的懒加载
    class_=Session,
)


class Base(DeclarativeBase):
    """所有 ORM 模型的基类。"""


def get_db() -> Generator[Session, None, None]:
    """FastAPI 依赖：提供请求级数据库会话。"""
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def init_db() -> None:
    """建表（开发/演示用）。生产环境应改用 Alembic 迁移。"""
    from app import models  # noqa: F401  导入以注册所有模型元数据

    Base.metadata.create_all(bind=engine)
