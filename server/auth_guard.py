"""
全局访问密码防爆破锁定模块（gateway.py 全局认证防爆破）
- 全局连续输错 AUTH_MAX_FAILURES (5) 次后，锁定新密码认证入口 AUTH_LOCK_SECONDS (24 小时)
- 状态持久化在 server/auth_lock.json（重启不绕过；本机删除该文件即可立即解锁）
"""
from __future__ import annotations

import json
import threading
import time
from pathlib import Path
from typing import Tuple

BASE_DIR = Path(__file__).resolve().parent
LOCK_FILE = BASE_DIR / "auth_lock.json"

AUTH_MAX_FAILURES = 5
AUTH_LOCK_SECONDS = 24 * 3600

_GUARD_LOCK = threading.Lock()


def _load_state() -> dict:
    try:
        if LOCK_FILE.exists():
            data = json.loads(LOCK_FILE.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return {
                    "fail_count": int(data.get("fail_count", 0)),
                    "locked_until": float(data.get("locked_until", 0.0)),
                    "last_fail_at": float(data.get("last_fail_at", 0.0)),
                }
    except Exception:
        pass
    return {"fail_count": 0, "locked_until": 0.0, "last_fail_at": 0.0}


def _save_state(state: dict) -> None:
    try:
        LOCK_FILE.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
    except Exception:
        pass


def format_remaining(seconds: int) -> str:
    seconds = max(1, int(seconds))
    hours, rem = divmod(seconds, 3600)
    minutes, secs = divmod(rem, 60)
    if hours > 0:
        return f"{hours} 小时 {minutes} 分钟"
    if minutes > 0:
        return f"{minutes} 分钟 {secs} 秒"
    return f"{secs} 秒"


def get_lock_remaining() -> int:
    with _GUARD_LOCK:
        state = _load_state()
        now = time.time()
        locked_until = state["locked_until"]
        if locked_until > now:
            return int(locked_until - now)
        if locked_until > 0:
            # 锁定期已自然到期，自动清零重置
            state = {"fail_count": 0, "locked_until": 0.0, "last_fail_at": 0.0}
            _save_state(state)
        return 0


def record_failure() -> Tuple[int, int]:
    """记录一次密码错误，返回 (当前连续失败次数, 锁定剩余秒数; 未锁定为 0)"""
    with _GUARD_LOCK:
        now = time.time()
        state = _load_state()
        if state["locked_until"] > now:
            return state["fail_count"], int(state["locked_until"] - now)
        if state["locked_until"] > 0:
            state["fail_count"] = 0
            state["locked_until"] = 0.0

        state["fail_count"] = int(state["fail_count"]) + 1
        state["last_fail_at"] = now
        remaining = 0
        if state["fail_count"] >= AUTH_MAX_FAILURES:
            state["locked_until"] = now + AUTH_LOCK_SECONDS
            remaining = AUTH_LOCK_SECONDS
        _save_state(state)
        return state["fail_count"], remaining


def record_success() -> None:
    """密码校验成功，清零失败计数"""
    with _GUARD_LOCK:
        state = _load_state()
        if state["fail_count"] != 0 or state["locked_until"] != 0.0:
            _save_state({"fail_count": 0, "locked_until": 0.0, "last_fail_at": 0.0})
