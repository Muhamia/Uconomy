"""接口契约（Pydantic 模型）。

约定：
- 请求体字段使用 snake_case，与数据库/后端一致；
- 响应体在服务层组装为 dict 后统一输出（金额转 float、时间转 ISO 字符串），
  客户端 Kotlin 侧可用同一个 data class 处理。
"""

from app.schemas.ai import ConfirmPreviewRequest, ParseTextRequest, PreviewItemInput
from app.schemas.auth import (
    AuthResponse,
    LoginRequest,
    RefreshRequest,
    RegisterRequest,
    TokenPair,
)
from app.schemas.budget import BudgetOut, BudgetUpsertRequest
from app.schemas.category import CategoryCreate, CategoryOut, CategoryUpdate
from app.schemas.notification import (
    CategorizeRequest,
    IgnoreRequest,
    NotificationIngestItem,
    NotificationIngestRequest,
    PendingNotificationOut,
)
from app.schemas.proactive import AnswerSurveyRequest, SavingTip
from app.schemas.transaction import TransactionCreate, TransactionOut, TransactionUpdate
from app.schemas.user import ChangePasswordRequest, UpdateProfileRequest, UserOut

__all__ = [
    "RegisterRequest",
    "LoginRequest",
    "RefreshRequest",
    "TokenPair",
    "AuthResponse",
    "UserOut",
    "UpdateProfileRequest",
    "ChangePasswordRequest",
    "CategoryCreate",
    "CategoryUpdate",
    "CategoryOut",
    "TransactionCreate",
    "TransactionUpdate",
    "TransactionOut",
    "ParseTextRequest",
    "PreviewItemInput",
    "ConfirmPreviewRequest",
    "NotificationIngestItem",
    "NotificationIngestRequest",
    "PendingNotificationOut",
    "CategorizeRequest",
    "IgnoreRequest",
    "BudgetUpsertRequest",
    "BudgetOut",
    "AnswerSurveyRequest",
    "SavingTip",
]
