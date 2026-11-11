"""全局配置。

所有可调参数集中在这里，通过环境变量 / .env 文件覆盖，
代码中不出现任何硬编码的密钥、地址或阈值。

设计要点：
1. 使用 pydantic-settings 做类型校验，配置错误在启动阶段就暴露；
2. ``ai_ready`` 属性用于判断是否具备调用大模型的条件（未配置则自动降级到规则引擎）；
3. 单例（lru_cache）避免每次请求重复解析环境变量。
"""

from functools import lru_cache
from typing import List

from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """应用配置项。字段名即环境变量名（大小写不敏感）。"""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
    )

    # ------------------------------------------------------------------ 基础
    APP_NAME: str = "Uconomy API"
    APP_VERSION: str = "1.0.0"
    ENV: str = "dev"          # dev / test / prod
    DEBUG: bool = True

    # ------------------------------------------------- 服务监听（预留端口）
    # 后端 HTTP 端口，Android 模拟器访问宿主机为 http://10.0.2.2:PORT
    HOST: str = "0.0.0.0"
    PORT: int = 8000
    API_V1_PREFIX: str = "/api/v1"

    # ------------------------------------------------------------------ 数据库
    # 开发用 SQLite；生产换 PostgreSQL 只需改这一行
    DATABASE_URL: str = "sqlite:///./uconomy.db"

    # ------------------------------------------------------------------ 认证
    JWT_SECRET: str = "please-change-this-to-a-long-random-secret"
    JWT_ALGORITHM: str = "HS256"
    ACCESS_TOKEN_EXPIRE_MINUTES: int = 60 * 24          # 1 天
    REFRESH_TOKEN_EXPIRE_DAYS: int = 30

    # ------------------------------------------------------------------ AI
    AI_ENABLED: bool = True
    AI_BASE_URL: str = "https://api.openai.com/v1"     # 兼容 DeepSeek / 通义 / 本地 Ollama 等
    AI_API_KEY: str = ""
    AI_MODEL: str = "gpt-4o-mini"
    AI_TIMEOUT: float = 20.0
    AI_MAX_RETRIES: int = 2

    # ------------------------------------------------------------------ 业务
    PREVIEW_TTL_MINUTES: int = 30                       # 解析预览有效期
    DEFAULT_TIMEZONE: str = "Asia/Shanghai"

    # ------------------------------------------------------------------ 定时任务
    ENABLE_SCHEDULER: bool = True
    SCHEDULER_TIMEZONE: str = "Asia/Shanghai"
    REGRET_SURVEY_DELAY_DAYS: int = 7                   # 消费后第 N 天调查后悔度
    REGRET_SURVEY_MIN_AMOUNT: float = 100.0             # 只调查大额消费
    DAILY_CHECK_HOUR: int = 21                          # 每晚几点做漏记检查
    MISSED_RECORD_MIN_AVG_COUNT: float = 0.5            # 历史日均笔数阈值

    # ------------------------------------------------------------------ CORS
    CORS_ORIGINS: str = "*"

    @field_validator("PORT")
    @classmethod
    def _check_port(cls, v: int) -> int:
        """端口必须合法，避免启动后才发现监听失败。"""
        if not (1 <= v <= 65535):
            raise ValueError("PORT 必须在 1-65535 之间")
        return v

    @property
    def cors_origin_list(self) -> List[str]:
        """把逗号分隔的 CORS_ORIGINS 解析成列表。"""
        if not self.CORS_ORIGINS or self.CORS_ORIGINS.strip() == "*":
            return ["*"]
        return [o.strip() for o in self.CORS_ORIGINS.split(",") if o.strip()]

    @property
    def ai_ready(self) -> bool:
        """是否具备调用大模型的条件：开关打开 + 密钥非空。"""
        return bool(self.AI_ENABLED and self.AI_API_KEY.strip())

    @property
    def is_sqlite(self) -> bool:
        return self.DATABASE_URL.startswith("sqlite")


@lru_cache
def get_settings() -> Settings:
    """获取配置单例。测试中可通过 ``get_settings.cache_clear()`` 重建。"""
    return Settings()
