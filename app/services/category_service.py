"""分类服务。

职责：
1. 注册时为用户初始化一套默认分类（含关键词，供规则引擎匹配）；
2. 分类的增删改查（内置分类不可删改，避免 AI 匹配与历史数据错乱）；
3. 把 ORM 分类转换成 AI 层使用的 ``CategoryOption``。
"""

from __future__ import annotations

from typing import Any, Dict, List, Optional, Sequence

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.ai.base import CategoryOption
from app.core.exceptions import AppException, ErrorCode
from app.models.category import Category
from app.models.transaction import Transaction

# 默认分类：keywords 越具体越好，规则引擎按关键词命中长度加权打分
DEFAULT_EXPENSE_CATEGORIES: List[Dict[str, Any]] = [
    {
        "name": "餐饮", "icon": "food", "color": "#FF7043", "sort_order": 10,
        "keywords": ["吃饭", "吃", "早餐", "早饭", "午饭", "午餐", "晚饭", "晚餐", "外卖", "聚餐",
                     "火锅", "烧烤", "咖啡", "奶茶", "食堂", "餐厅", "买菜", "水果", "零食", "夜宵", "喝酒"],
    },
    {
        "name": "交通", "icon": "transport", "color": "#42A5F5", "sort_order": 20,
        "keywords": ["打车", "地铁", "公交", "滴滴", "出租车", "高铁", "火车", "机票", "飞机",
                     "加油", "停车", "共享单车", "骑车", "过路费", "船票"],
    },
    {
        "name": "购物", "icon": "shopping", "color": "#AB47BC", "sort_order": 30,
        "keywords": ["淘宝", "京东", "拼多多", "网购", "衣服", "鞋", "裤子", "日用品", "超市",
                     "化妆品", "护肤", "数码", "耳机", "手机壳", "快递", "买东西", "购物"],
    },
    {
        "name": "娱乐", "icon": "entertainment", "color": "#FFA726", "sort_order": 40,
        "keywords": ["电影", "游戏", "KTV", "唱歌", "演唱会", "健身", "旅游", "门票", "剧本杀",
                     "密室", "桌游", "网吧", "会员", "订阅", "续费"],
    },
    {
        "name": "居住", "icon": "home", "color": "#26A69A", "sort_order": 50,
        "keywords": ["房租", "租金", "水电", "电费", "水费", "物业", "燃气", "宽带", "网费", "押金"],
    },
    {
        "name": "医疗", "icon": "medical", "color": "#EF5350", "sort_order": 60,
        "keywords": ["医院", "看病", "买药", "药店", "挂号", "体检", "牙", "疫苗", "药"],
    },
    {
        "name": "通讯", "icon": "phone", "color": "#5C6BC0", "sort_order": 70,
        "keywords": ["话费", "流量", "手机费", "充值", "套餐"],
    },
    {
        "name": "学习", "icon": "study", "color": "#66BB6A", "sort_order": 80,
        "keywords": ["书", "买书", "课程", "培训", "考试", "学费", "教材", "网课", "辅导"],
    },
    {
        "name": "人情", "icon": "gift", "color": "#EC407A", "sort_order": 90,
        "keywords": ["红包", "份子钱", "礼金", "送礼", "请客", "随礼", "生日礼物"],
    },
    {
        "name": "其他", "icon": "more", "color": "#90A4AE", "sort_order": 999,
        "keywords": ["其他", "杂项"],
    },
]

DEFAULT_INCOME_CATEGORIES: List[Dict[str, Any]] = [
    {
        "name": "工资", "icon": "salary", "color": "#43A047", "sort_order": 10,
        "keywords": ["工资", "薪资", "月薪", "发工资", "底薪"],
    },
    {
        "name": "奖金", "icon": "bonus", "color": "#7CB342", "sort_order": 20,
        "keywords": ["奖金", "绩效", "年终奖", "提成", "补贴"],
    },
    {
        "name": "兼职", "icon": "parttime", "color": "#00ACC1", "sort_order": 30,
        "keywords": ["兼职", "稿费", "外快", "副业", "接单"],
    },
    {
        "name": "理财", "icon": "invest", "color": "#8D6E63", "sort_order": 40,
        "keywords": ["理财", "利息", "分红", "收益", "基金", "股票"],
    },
    {
        "name": "其他收入", "icon": "more", "color": "#78909C", "sort_order": 999,
        "keywords": ["退款", "报销", "转入", "收款", "红包", "其他收入"],
    },
]


def seed_default_categories(db: Session, user_id: int) -> List[Category]:
    """为新用户初始化默认分类（每个用户一份，便于用户自定义关键词）。"""
    created: List[Category] = []
    for kind, group in (("expense", DEFAULT_EXPENSE_CATEGORIES), ("income", DEFAULT_INCOME_CATEGORIES)):
        for item in group:
            category = Category(
                user_id=user_id,
                name=item["name"],
                kind=kind,
                icon=item.get("icon"),
                color=item.get("color"),
                keywords=list(item.get("keywords", [])),
                sort_order=item.get("sort_order", 0),
                is_system=True,
            )
            db.add(category)
            created.append(category)
    db.flush()
    return created


def list_categories(db: Session, user_id: int, kind: Optional[str] = None) -> List[Category]:
    """列出用户可用分类（含内置分类），按排序值升序。"""
    stmt = (
        select(Category)
        .where(Category.user_id == user_id, Category.deleted_at.is_(None))
        .order_by(Category.kind, Category.sort_order, Category.id)
    )
    if kind:
        stmt = stmt.where(Category.kind == kind)
    return list(db.execute(stmt).scalars().all())


def get_category(db: Session, user_id: int, category_id: int) -> Category:
    """按 ID 取分类，并校验归属（防水平越权）。"""
    category = db.get(Category, category_id)
    if category is None or category.deleted_at is not None or category.user_id != user_id:
        raise AppException(ErrorCode.CATEGORY_NOT_FOUND)
    return category


def get_by_name(db: Session, user_id: int, name: str, kind: str = "expense") -> Optional[Category]:
    stmt = select(Category).where(
        Category.user_id == user_id,
        Category.name == name,
        Category.kind == kind,
        Category.deleted_at.is_(None),
    )
    return db.execute(stmt).scalars().first()


def get_default_category(db: Session, user_id: int, kind: str = "expense") -> Optional[Category]:
    """取兜底分类：支出 -> 其他；收入 -> 其他收入。"""
    name = "其他" if kind == "expense" else "其他收入"
    category = get_by_name(db, user_id, name, kind)
    if category is None:
        category = db.execute(
            select(Category)
            .where(Category.user_id == user_id, Category.kind == kind, Category.deleted_at.is_(None))
            .order_by(Category.sort_order.desc())
        ).scalars().first()
    return category


def resolve_category_id(
    db: Session,
    user_id: int,
    category_id: Optional[int],
    kind: str = "expense",
) -> Optional[int]:
    """解析并校验分类 ID；未传则返回兜底分类 ID。"""
    if category_id is None:
        fallback = get_default_category(db, user_id, kind)
        return fallback.id if fallback else None
    category = get_category(db, user_id, category_id)
    if category.kind != kind:
        raise AppException(ErrorCode.INVALID_CATEGORY, detail="分类类型与账单类型不一致")
    return category.id


def create_category(db: Session, user_id: int, payload: Any) -> Category:
    """新建自定义分类。"""
    if get_by_name(db, user_id, payload.name, payload.kind) is not None:
        raise AppException(ErrorCode.DUPLICATE_CATEGORY)
    category = Category(
        user_id=user_id,
        name=payload.name,
        kind=payload.kind,
        icon=payload.icon,
        color=payload.color,
        keywords=list(payload.keywords or []),
        sort_order=payload.sort_order,
        is_system=False,
    )
    db.add(category)
    db.commit()
    db.refresh(category)
    return category


def update_category(db: Session, user_id: int, category_id: int, payload: Any) -> Category:
    """更新分类；内置分类只允许改排序和图标。"""
    category = get_category(db, user_id, category_id)
    data = payload.model_dump(exclude_unset=True)

    if category.is_system:
        for field in ("name", "keywords"):
            if field in data:
                raise AppException(ErrorCode.SYSTEM_CATEGORY_LOCKED)
        data = {k: v for k, v in data.items() if k in ("icon", "color", "sort_order")}

    if "name" in data and data["name"] != category.name:
        if get_by_name(db, user_id, data["name"], category.kind) is not None:
            raise AppException(ErrorCode.DUPLICATE_CATEGORY)

    for key, value in data.items():
        setattr(category, key, value)
    db.commit()
    db.refresh(category)
    return category


def delete_category(db: Session, user_id: int, category_id: int) -> None:
    """删除自定义分类：内置分类禁止删除；有账单引用时禁止删除。"""
    category = get_category(db, user_id, category_id)
    if category.is_system:
        raise AppException(ErrorCode.SYSTEM_CATEGORY_LOCKED)

    used = db.execute(
        select(func.count(Transaction.id)).where(
            Transaction.user_id == user_id,
            Transaction.category_id == category_id,
            Transaction.is_deleted.is_(False),
        )
    ).scalar_one()
    if used:
        raise AppException(ErrorCode.CATEGORY_IN_USE)

    from app.models.base import now_utc

    category.deleted_at = now_utc()
    db.commit()


def to_options(categories: Sequence[Category]) -> List[CategoryOption]:
    """转换成 AI 层使用的候选分类。"""
    return [
        CategoryOption(
            id=c.id,
            name=c.name,
            kind=c.kind,
            keywords=tuple(c.keyword_list()),
        )
        for c in categories
        if c.deleted_at is None
    ]


def name_map(db: Session, user_id: int) -> Dict[int, str]:
    """分类 ID -> 名称映射，避免 N+1 查询。"""
    rows = db.execute(
        select(Category.id, Category.name).where(Category.user_id == user_id)
    ).all()
    return {row[0]: row[1] for row in rows}
