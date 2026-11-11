"""Uconomy 后端应用包。

分层结构：
    app/api        —— 接口层（路由、依赖注入、参数校验）
    app/services   —— 业务层（事务边界、业务规则编排）
    app/models     —— 数据模型层（SQLAlchemy ORM）
    app/schemas    —— 接口契约层（Pydantic 请求/响应模型）
    app/ai         —— AI 能力层（大模型客户端 + 规则引擎 + 兜底编排）
    app/jobs       —— 后台定时任务
    app/core       —— 基础设施（配置、数据库、安全、异常、统一响应）
"""

__version__ = "1.0.0"
