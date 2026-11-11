"""统一错误码与业务异常体系。

约定：
    - 业务层只抛 ``AppException``，不直接抛 HTTPException；
    - 系统级未知异常由全局处理器兜底为 500，绝不把堆栈暴露给客户端；
    - 每个错误码包含 HTTP 状态码 + 业务码 + 默认提示，方便客户端做映射。
"""

from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional


@dataclass(frozen=True)
class ErrorDef:
    """一个错误定义的完整描述。"""

    http_status: int
    code: int
    message: str


class ErrorCode:
    """全局错误码字典。

    业务码规则：HTTP 状态码 * 100 + 序号，便于排查问题。
    """

    # 400 参数/语义错误
    BAD_REQUEST = ErrorDef(400, 40000, "请求参数不合法")
    PASSWORD_MISMATCH = ErrorDef(400, 40001, "原密码不正确")
    INVALID_PERIOD = ErrorDef(400, 40002, "时间范围参数不合法")
    INVALID_AMOUNT = ErrorDef(400, 40003, "金额必须大于 0")
    INVALID_CATEGORY = ErrorDef(400, 40004, "分类不存在或不属于当前用户")

    # 401 未认证
    UNAUTHORIZED = ErrorDef(401, 40100, "未认证或登录已过期")
    INVALID_CREDENTIALS = ErrorDef(401, 40101, "邮箱或密码错误")
    TOKEN_EXPIRED = ErrorDef(401, 40102, "登录已过期，请重新登录")
    INVALID_TOKEN_TYPE = ErrorDef(401, 40103, "Token 类型不正确")

    # 403 无权限
    FORBIDDEN = ErrorDef(403, 40300, "无权访问该资源")

    # 404 资源不存在
    NOT_FOUND = ErrorDef(404, 40400, "资源不存在")
    CATEGORY_NOT_FOUND = ErrorDef(404, 40401, "分类不存在")
    TRANSACTION_NOT_FOUND = ErrorDef(404, 40402, "账单不存在")
    PREVIEW_NOT_FOUND = ErrorDef(404, 40403, "解析结果不存在或已失效")
    NOTIFICATION_NOT_FOUND = ErrorDef(404, 40404, "待归类通知不存在")
    SURVEY_NOT_FOUND = ErrorDef(404, 40405, "调查不存在")
    BUDGET_NOT_FOUND = ErrorDef(404, 40406, "预算不存在")

    # 409 冲突
    EMAIL_EXISTS = ErrorDef(409, 40900, "该邮箱已被注册")
    DUPLICATE_CATEGORY = ErrorDef(409, 40901, "同名分类已存在")
    CATEGORY_IN_USE = ErrorDef(409, 40902, "该分类下仍有账单，无法删除")
    SYSTEM_CATEGORY_LOCKED = ErrorDef(409, 40903, "系统内置分类不可修改或删除")
    PREVIEW_ALREADY_USED = ErrorDef(409, 40904, "该预览已确认或已取消")
    SURVEY_ALREADY_ANSWERED = ErrorDef(409, 40905, "该调查已填写")

    # 422 语义错误（AI 解析类）
    AI_PARSE_FAILED = ErrorDef(422, 42200, "未能从文本中识别出有效金额")
    AI_NO_CATEGORY = ErrorDef(422, 42201, "没有可用的支出分类")

    # 429 限流
    TOO_MANY_REQUESTS = ErrorDef(429, 42900, "操作过于频繁，请稍后再试")

    # 501 预留接口
    NOT_IMPLEMENTED = ErrorDef(501, 50100, "该功能为预留接口，暂未实现")

    # 500 服务端
    SYSTEM_ERROR = ErrorDef(500, 50000, "服务内部错误")
    AI_UPSTREAM_ERROR = ErrorDef(502, 50200, "AI 服务暂时不可用")


class AppException(Exception):
    """业务异常。所有可预期的错误都用它抛出。"""

    def __init__(
        self,
        error: ErrorDef,
        detail: Optional[str] = None,
        errors: Optional[List[Dict[str, Any]]] = None,
    ) -> None:
        self.error = error
        self.detail = detail
        self.errors: List[Dict[str, Any]] = errors or []
        super().__init__(detail or error.message)


# ---------------------------------------------------------------- 便捷构造器
def bad_request(detail: Optional[str] = None) -> AppException:
    return AppException(ErrorCode.BAD_REQUEST, detail)


def unauthorized(detail: Optional[str] = None) -> AppException:
    return AppException(ErrorCode.UNAUTHORIZED, detail)


def forbidden(detail: Optional[str] = None) -> AppException:
    return AppException(ErrorCode.FORBIDDEN, detail)


def not_found(error: ErrorDef = ErrorCode.NOT_FOUND, detail: Optional[str] = None) -> AppException:
    return AppException(error, detail)
