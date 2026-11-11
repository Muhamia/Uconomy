"""后台定时任务（APScheduler）。

两个每日任务对应产品的两条"主动"能力：

1. ``regret_survey_job``：把满 N 天的大额消费生成后悔度调查（默认 7 天，可在 .env 调）；
2. ``daily_check_job``：每晚（默认 21 点）按用户习惯检查是否漏记，命中则"应当推送提醒"。

> 推送通道（FCM/厂商通道）属于 DevOps/客户端范畴，这里只落日志 + 预留 ``device_token`` 读取，
> 需要接入时在 ``_push`` 里实现即可。
"""

from __future__ import annotations

import logging
from typing import Optional

from apscheduler.schedulers.background import BackgroundScheduler
from apscheduler.triggers.cron import CronTrigger
from sqlalchemy import select

from app.core.config import get_settings
from app.core.database import SessionLocal
from app.models.user import User
from app.services import proactive_service

logger = logging.getLogger("uconomy.scheduler")
settings = get_settings()

_scheduler: Optional[BackgroundScheduler] = None


def _active_users(db) -> list[User]:
    return list(
        db.execute(
            select(User).where(User.is_active.is_(True), User.deleted_at.is_(None))
        ).scalars().all()
    )


def regret_survey_job() -> None:
    """为所有活跃用户补齐后悔度调查。逐用户提交，单个失败不影响其他用户。"""
    db = SessionLocal()
    try:
        total = 0
        for user in _active_users(db):
            try:
                created = proactive_service.generate_regret_surveys(db, user)
                total += len(created)
            except Exception:  # noqa: BLE001 - 单用户异常不影响整体任务
                db.rollback()
                logger.exception("生成后悔度调查失败 userId=%s", user.id)
        logger.info("后悔度调查任务完成，新增 %s 条", total)
    finally:
        db.close()


def daily_check_job() -> None:
    """漏记检查：命中提醒的用户会写入日志（并预留推送）。"""
    db = SessionLocal()
    try:
        for user in _active_users(db):
            try:
                result = proactive_service.daily_check(db, user)
            except Exception:  # noqa: BLE001
                logger.exception("漏记检查失败 userId=%s", user.id)
                continue
            if result["reminders"]:
                logger.info(
                    "漏记提醒 userId=%s date=%s 命中 %s 类: %s",
                    user.id,
                    result["date"],
                    len(result["reminders"]),
                    "、".join(r["categoryName"] for r in result["reminders"]),
                )
                _push(user, "今晚可能漏记了", result["summary"])
    finally:
        db.close()


def _push(user: User, title: str, body: str) -> None:
    """推送占位实现。接入 FCM/个推后在此替换即可。"""
    if not user.device_token:
        logger.debug("用户 %s 未登记 device_token，跳过推送", user.id)
        return
    logger.info("[PUSH 预留] to=%s... title=%s body=%s", user.device_token[:8], title, body)


def start_scheduler() -> Optional[BackgroundScheduler]:
    """启动调度器（进程内单实例，多副本部署时请改用分布式调度）。"""
    global _scheduler
    if _scheduler is not None:
        return _scheduler

    scheduler = BackgroundScheduler(timezone=settings.SCHEDULER_TIMEZONE)
    scheduler.add_job(
        regret_survey_job,
        trigger=CronTrigger(hour=10, minute=0),
        id="regret_survey",
        replace_existing=True,
        max_instances=1,
    )
    scheduler.add_job(
        daily_check_job,
        trigger=CronTrigger(hour=settings.DAILY_CHECK_HOUR, minute=0),
        id="daily_check",
        replace_existing=True,
        max_instances=1,
    )
    scheduler.start()
    _scheduler = scheduler
    logger.info(
        "定时任务已启动：后悔度调查 每天10:00，漏记检查 每天%02d:00（时区 %s）",
        settings.DAILY_CHECK_HOUR,
        settings.SCHEDULER_TIMEZONE,
    )
    return scheduler


def shutdown_scheduler() -> None:
    global _scheduler
    if _scheduler is not None:
        _scheduler.shutdown(wait=False)
        _scheduler = None
        logger.info("定时任务已停止")
