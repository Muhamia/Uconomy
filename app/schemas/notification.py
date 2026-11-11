"""通知自动录入相关模型。"""

from datetime import datetime
from typing import List, Optional

from pydantic import BaseModel, ConfigDict, Field


class NotificationIngestItem(BaseModel):
    """Android NotificationListenerService 采集到的一条通知。"""

    package_name: str = Field(max_length=128, description="来源包名，如 com.tencent.mm")
    app_label: Optional[str] = Field(default=None, max_length=64, description="应用名，如 微信")
    title: Optional[str] = Field(default=None, max_length=255)
    content: str = Field(min_length=1, max_length=2000, description="通知正文")
    posted_at: Optional[datetime] = Field(default=None, description="通知时间，缺省取服务端时间")


class NotificationIngestRequest(BaseModel):
    """批量上报（建议客户端攒 10~50 条一次性上报，降低耗电）。"""

    model_config = ConfigDict(json_schema_extra={
        "example": {
            "items": [
                {
                    "package_name": "com.tencent.mm",
                    "app_label": "微信",
                    "title": "微信支付",
                    "content": "微信支付凭证 已支付 ¥28.50 收款方：老王烧烤",
                }
            ]
        }
    })

    items: List[NotificationIngestItem] = Field(min_length=1, max_length=100)


class CategorizeRequest(BaseModel):
    """把待归类通知落成账单。"""

    category_id: int = Field(description="用户选择的分类")
    type: str = Field(default="expense", pattern="^(expense|income)$")
    amount: Optional[float] = Field(default=None, gt=0, description="允许修正自动识别的金额")
    note: Optional[str] = Field(default=None, max_length=255)
    occurred_at: Optional[datetime] = None


class IgnoreRequest(BaseModel):
    """忽略待归类通知。"""

    reason: Optional[str] = Field(default=None, max_length=64)


class BulkCategorizeRequest(BaseModel):
    """批量归类 / 批量忽略。"""

    ids: List[int] = Field(min_length=1, max_length=100)
    category_id: Optional[int] = Field(default=None, description="批量归类时必填")
    action: str = Field(default="categorize", pattern="^(categorize|ignore)$")


class PendingNotificationOut(BaseModel):
    id: int
    packageName: Optional[str] = None
    appLabel: Optional[str] = None
    title: Optional[str] = None
    content: str
    amount: float
    merchant: Optional[str] = None
    occurredAt: str
    status: str
    suggestedCategoryId: Optional[int] = None
    confidence: Optional[float] = None
    parseReason: Optional[str] = None
