import json
import os
import re
import secrets
import shutil
import sqlite3
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional

import uvicorn
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Query, Request, Response, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, RedirectResponse
from pydantic import BaseModel

BASE_DIR = Path(__file__).resolve().parent
CONFIG_PATH = BASE_DIR / "config.json"

ANTIGRAVITY_HOME = Path(os.path.expandvars(r"%USERPROFILE%\.gemini\antigravity"))
DAEMON_DIR = ANTIGRAVITY_HOME / "daemon"
BRAIN_DIR = ANTIGRAVITY_HOME / "brain"
CONVERSATIONS_DIR = ANTIGRAVITY_HOME / "conversations"
AGENTAPI_BAT = ANTIGRAVITY_HOME / "bin" / "agentapi.bat"


def load_config() -> Dict[str, Any]:
    with open(CONFIG_PATH, "r", encoding="utf-8") as f:
        return json.load(f)


app = FastAPI(title="反重力遥控网关", version="1.3.0")

# 默认放行全部来源；如仅限自有域名访问，可在 config.json 中配置 allowed_origins 列表
ALLOWED_ORIGINS = load_config().get("allowed_origins", ["*"]) if CONFIG_PATH.exists() else ["*"]

app.add_middleware(
    CORSMiddleware,
    allow_origins=ALLOWED_ORIGINS,
    allow_methods=["GET", "POST", "DELETE", "OPTIONS"],
    allow_headers=["Content-Type", "x-auth-token", "Authorization"],
    expose_headers=["Content-Disposition"],
)

# 2026-12-02 安全收口：全局防爆破锁（连续输错 5 次锁死 24 小时，与 MCP 共用）
import auth_guard


def verify_token(
    x_auth_token: Optional[str] = Header(default=None),
):
    # 1) 检查是否处于全局 24 小时防爆破锁定期
    lock_rem = auth_guard.get_lock_remaining()
    if lock_rem > 0:
        raise HTTPException(
            status_code=429,
            detail=f"访问密码连续输错次数过多，网关已锁定（剩余 {auth_guard.format_remaining(lock_rem)}）",
        )

    # 2) fail-close：口令未配置时拒绝全部请求
    expected = load_config().get("auth_token", "")
    if not expected:
        raise HTTPException(
            status_code=503,
            detail="网关未配置访问口令，已拒绝全部请求，请检查 config.json 的 auth_token",
        )

    # 3) 恒时比较 + 失败累计锁定
    if not x_auth_token or not secrets.compare_digest(
        x_auth_token.encode("utf-8"), expected.encode("utf-8")
    ):
        fail_count, locked_rem = auth_guard.record_failure()
        if locked_rem > 0:
            raise HTTPException(
                status_code=429,
                detail=f"访问密码连续输错 {fail_count} 次，网关已锁定 {auth_guard.format_remaining(locked_rem)}",
            )
        left = max(0, auth_guard.AUTH_MAX_FAILURES - fail_count)
        raise HTTPException(status_code=401, detail=f"访问密码错误（剩余 {left} 次机会）")

    auth_guard.record_success()


def get_all_active_hubs() -> List[Dict[str, Any]]:
    hub_files = sorted(
        DAEMON_DIR.glob("hub_*.json"),
        key=lambda p: p.stat().st_mtime,
        reverse=True,
    )
    active: List[Dict[str, Any]] = []
    for hf in hub_files:
        try:
            with open(hf, "r", encoding="utf-8") as f:
                data = json.load(f)
            port = data.get("httpPort")
            if port:
                req = urllib.request.Request(f"http://127.0.0.1:{port}/healthz", method="GET")
                with urllib.request.urlopen(req, timeout=1.5) as resp:
                    if resp.status == 200:
                        data["_hubFile"] = hf.name
                        active.append(data)
        except Exception:
            continue
    return active


def get_active_hub() -> Dict[str, Any]:
    hubs = get_all_active_hubs()
    if not hubs:
        raise HTTPException(status_code=503, detail="未检测到运行中的 Antigravity 服务，请确认桌面端已启动")
    return hubs[0]


def call_ls_rpc_on_hub(hub: Dict[str, Any], method: str, payload: Dict[str, Any]) -> Dict[str, Any]:
    port = hub["httpPort"]
    token = hub["csrfToken"]
    url = f"http://127.0.0.1:{port}/exa.language_server_pb.LanguageServerService/{method}"
    req = urllib.request.Request(
        url,
        method="POST",
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "x-codeium-csrf-token": token,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=12) as resp:
            raw = resp.read().decode("utf-8")
            return json.loads(raw) if raw.strip() else {}
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", errors="replace")
        raise HTTPException(status_code=e.code, detail=f"引擎调用失败: {body}")
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"引擎通信异常: {e}")


def call_ls_rpc(method: str, payload: Dict[str, Any]) -> Dict[str, Any]:
    return call_ls_rpc_on_hub(get_active_hub(), method, payload)


def _normalize_win_path(p: str) -> str:
    if not p:
        return ""
    return os.path.normpath(p).rstrip("\\/").lower()


def find_hub_for_project(project_path: Optional[str]) -> Optional[Dict[str, Any]]:
    target = _normalize_win_path(project_path or "")
    if not target:
        return None
    for hub in get_all_active_hubs():
        try:
            live_data = call_ls_rpc_on_hub(hub, "GetAllCascadeTrajectories", {})
            for info in live_data.get("trajectorySummaries", {}).values():
                workspaces = (info.get("trajectoryMetadata") or {}).get("workspaces") or []
                for ws in workspaces:
                    wpath = _normalize_win_path(uri_to_win_path(ws.get("workspaceFolderAbsoluteUri", "")))
                    if wpath and wpath == target:
                        return hub
        except Exception:
            continue
    return None


def find_hub_for_conversation(cid: str) -> Optional[Dict[str, Any]]:
    cid = (cid or "").strip()
    if not cid:
        return None
    for hub in get_all_active_hubs():
        try:
            live_data = call_ls_rpc_on_hub(hub, "GetAllCascadeTrajectories", {})
            if cid in live_data.get("trajectorySummaries", {}):
                return hub
        except Exception:
            continue
    return None


def _extract_waiting_interactions(hub: Dict[str, Any], cid: str) -> List[Dict[str, Any]]:
    """扫描会话实时轨迹，提取处于 WAITING 状态的交互卡点（如 ask_question 多选题）。"""
    waiting: List[Dict[str, Any]] = []
    try:
        traj_resp = call_ls_rpc_on_hub(hub, "GetCascadeTrajectory", {"cascadeId": cid})
    except Exception:
        return waiting
    traj = traj_resp.get("trajectory") or {}
    traj_id = traj.get("trajectoryId", "")
    steps = traj.get("steps") or []
    for idx in range(len(steps) - 1, -1, -1):
        step = steps[idx]
        if step.get("status") != "CORTEX_STEP_STATUS_WAITING":
            continue
        step_info = (step.get("metadata") or {}).get("sourceTrajectoryStepInfo") or {}
        eff_traj_id = step_info.get("trajectoryId") or traj_id
        eff_step_idx = step_info.get("stepIndex")
        if eff_step_idx is None:
            eff_step_idx = idx
        stype = step.get("type", "")
        if stype == "CORTEX_STEP_TYPE_ASK_QUESTION":
            aq = step.get("askQuestion") or {}
            raw_qs = aq.get("questions") or []
            norm_qs: List[Dict[str, Any]] = []
            for q in raw_qs:
                opts_out: List[Dict[str, str]] = []
                for opt in (q.get("options") or []):
                    if isinstance(opt, dict):
                        opts_out.append({
                            "id": str(opt.get("id", "")),
                            "text": str(opt.get("text", "")),
                        })
                norm_qs.append({
                    "question": str(q.get("question", "")),
                    "isMultiSelect": bool(q.get("isMultiSelect", False)),
                    "options": opts_out,
                })
            waiting.append({
                "type": "ask_question",
                "stepType": stype,
                "trajectoryId": eff_traj_id,
                "stepIndex": int(eff_step_idx),
                "questions": norm_qs,
            })
        else:
            waiting.append({
                "type": "other",
                "stepType": stype,
                "trajectoryId": eff_traj_id,
                "stepIndex": int(eff_step_idx),
                "questions": [],
            })
    return waiting


def _cancel_waiting_ask_questions(hub: Dict[str, Any], cid: str) -> int:
    """自动取消会话中处于 WAITING 状态的 ask_question 步骤，防止新消息被堵死在队列里。"""
    waiting = _extract_waiting_interactions(hub, cid)
    unlocked = 0
    for item in waiting:
        if item.get("type") != "ask_question":
            continue
        call_ls_rpc_on_hub(hub, "HandleCascadeUserInteraction", {
            "cascadeId": cid,
            "interaction": {
                "trajectoryId": item["trajectoryId"],
                "stepIndex": item["stepIndex"],
                "askQuestion": {"cancelled": True},
            },
        })
        unlocked += 1
    if unlocked > 0:
        time.sleep(0.15)
    return unlocked


def run_agentapi(args: List[str], cwd: Optional[str] = None, hub: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
    if not AGENTAPI_BAT.exists():
        raise HTTPException(status_code=500, detail=f"未找到 agentapi.bat: {AGENTAPI_BAT}")
    work_dir = cwd if cwd and os.path.isdir(cwd) else str(BASE_DIR)
    env = os.environ.copy()
    try:
        target_hub = hub or get_active_hub()
        env["ANTIGRAVITY_LS_ADDRESS"] = f"127.0.0.1:{target_hub['httpPort']}"
        if target_hub.get("csrfToken"):
            env["ANTIGRAVITY_CSRF_TOKEN"] = target_hub["csrfToken"]
    except HTTPException:
        pass
    proc = subprocess.run(
        ["cmd", "/c", str(AGENTAPI_BAT)] + args,
        cwd=work_dir,
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=30,
    )
    out = (proc.stdout or "").strip()
    err = (proc.stderr or "").strip()
    if proc.returncode != 0:
        raise HTTPException(status_code=500, detail=f"agentapi 执行失败: {err or out}")
    try:
        return json.loads(out)
    except Exception:
        return {"raw": out}


def extract_user_prompt(raw: str) -> str:
    m = re.search(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", raw, re.DOTALL)
    if m:
        return m.group(1).strip()
    return raw.strip()


def uri_to_win_path(uri: str) -> str:
    if not uri:
        return ""
    if uri.startswith("file:///"):
        p = urllib.parse.unquote(uri[8:])
        return os.path.normpath(p)
    return uri


def win_path_to_uri(p: str) -> str:
    return Path(p).resolve().as_uri()


def _win_path_to_vscode_uri(p: str) -> str:
    resolved = str(Path(p).resolve()).replace("\\", "/")
    if len(resolved) >= 2 and resolved[1] == ":":
        drive = resolved[0].lower() + "%3A"
        rest = urllib.parse.quote(resolved[2:], safe="/")
        return f"file:///{drive}{rest}"
    return Path(p).resolve().as_uri()


def extract_db_workspace(db_path: Path) -> str:
    try:
        conn = sqlite3.connect(str(db_path))
        row = conn.execute("SELECT data FROM trajectory_metadata_blob LIMIT 1").fetchone()
        conn.close()
        if row and row[0]:
            m = re.search(rb"file:///[^\x00-\x1f\x7f\"'<>]+", row[0])
            if m:
                uri = m.group(0).decode("utf-8", errors="ignore")
                return uri_to_win_path(uri)
    except Exception:
        pass
    return ""


def read_transcript_summary(cid: str) -> Dict[str, Any]:
    tfile = BRAIN_DIR / cid / ".system_generated" / "logs" / "transcript.jsonl"
    if not tfile.exists():
        return {"title": "", "step_count": 0}
    first_prompt = ""
    count = 0
    try:
        with open(tfile, "r", encoding="utf-8", errors="replace") as f:
            for i, line in enumerate(f):
                if i > 15:
                    break
                line = line.strip()
                if not line:
                    continue
                count += 1
                if not first_prompt:
                    try:
                        obj = json.loads(line)
                        if obj.get("type") == "USER_INPUT":
                            txt = extract_user_prompt(obj.get("content", ""))
                            first_prompt = txt.replace("\n", " ")[:40]
                            break
                    except Exception:
                        pass
    except Exception:
        pass
    return {"title": first_prompt, "step_count": count}


# ---------- Pydantic Models ----------

class CreateProjectReq(BaseModel):
    name: str
    root_path: Optional[str] = None


class CreateConversationReq(BaseModel):
    prompt: str
    title: Optional[str] = None
    model: Optional[str] = None
    project_path: Optional[str] = None
    project_id: Optional[str] = None


class SendMessageReq(BaseModel):
    content: str
    model: Optional[str] = None


class AskQuestionAnswerItem(BaseModel):
    question: str = ""
    options: List[Dict[str, str]] = []
    isMultiSelect: bool = False
    selectedOptionIds: List[str] = []
    writeInResponse: str = ""
    skipped: bool = False


class HandleInteractionReq(BaseModel):
    trajectoryId: str = ""
    stepIndex: int = -1
    type: str = "ask_question"
    cancelled: bool = False
    responses: List[AskQuestionAnswerItem] = []


class FilePathReq(BaseModel):
    path: str


class FileRenameReq(BaseModel):
    path: str
    new_name: str


class FileTransferReq(BaseModel):
    src: str
    dst_dir: str


# ---------- Routes ----------

@app.get("/api/ping")
def ping(_: None = Depends(verify_token)):
    hub = get_active_hub()
    return {
        "ok": True,
        "version": hub.get("lsVersion", "unknown"),
        "httpPort": hub.get("httpPort"),
        "serverTime": int(time.time()),
    }


_TIER_META = {
    "low": ("轻度", "Low", "响应最快，额度消耗最少"),
    "medium": ("中度", "Medium", "速度与深度均衡，日常主力"),
    "high": ("重度", "High", "深度推理，适合复杂问题"),
    "xhigh": ("超重度", "Extra High", "极致思考深度，额度消耗较高"),
}


def _format_reset_countdown(reset_iso: str, percent: int) -> str:
    if not reset_iso:
        return "当前满额" if percent >= 100 else ""
    try:
        dt = datetime.fromisoformat(reset_iso.replace("Z", "+00:00"))
        secs = int((dt - datetime.now(timezone.utc)).total_seconds())
        if secs <= 60:
            return "即将刷新"
        days, rem = divmod(secs, 86400)
        hours, rem = divmod(rem, 3600)
        mins = rem // 60
        if days > 0:
            return f"{days}天{hours}小时后刷新" if hours > 0 else f"{days}天后刷新"
        if hours > 0:
            return f"{hours}小时{mins}分后刷新" if mins > 0 else f"{hours}小时后刷新"
        return f"{max(1, mins)}分钟后刷新"
    except Exception:
        return ""


def _translate_model_desc(desc: str) -> str:
    if not desc:
        return ""
    low = desc.lower()
    if "deep reasoning and complex problems" in low:
        return "深度推理与复杂问题首选"
    if "hardest, long-horizon tasks" in low:
        return "高难度长程任务专用"
    if "speed and efficiency in execution tasks" in low:
        return "高速高效执行常规任务"
    if "offload routine steps to hydrogen" in low:
        if "neon" in low:
            return "智能调度：核心用 Neon，常规步骤下放 Hydrogen 省额度"
        if "carbon" in low:
            return "智能调度：核心用 Carbon，常规步骤下放 Hydrogen 省额度"
        if "argon" in low:
            return "智能调度：核心用 Argon，常规步骤下放 Hydrogen 省额度"
        return "智能调度：自动分配模型以节省额度"
    return desc


def _fetch_quota_groups(hub: Dict[str, Any]) -> List[Dict[str, Any]]:
    try:
        raw = call_ls_rpc_on_hub(hub, "RetrieveUserQuotaSummary", {})
    except Exception:
        return []
    resp = raw.get("response") if isinstance(raw.get("response"), dict) else raw
    groups_out: List[Dict[str, Any]] = []
    for idx, g in enumerate(resp.get("groups") or []):
        raw_name = (g.get("displayName") or "").strip()
        desc = (g.get("description") or "").strip()
        buckets = g.get("buckets") or []
        weekly_info = None
        five_hour_info = None
        group_id = ""
        for b in buckets:
            bid = (b.get("bucketId") or "").lower()
            win = (b.get("window") or "").lower()
            frac = float(b.get("remainingFraction", 1.0) or 0.0)
            pct = max(0, min(100, int(round(frac * 100))))
            rtime = (b.get("resetTime") or "").strip()
            item = {
                "bucketId": b.get("bucketId", ""),
                "percent": pct,
                "remainingFraction": frac,
                "resetTime": rtime,
                "resetText": _format_reset_countdown(rtime, pct),
            }
            if win == "weekly" or "weekly" in bid:
                weekly_info = item
            elif win == "5h" or "5h" in bid:
                five_hour_info = item
            if not group_id:
                if "gemini" in bid:
                    group_id = "gemini"
                elif "3p" in bid or "claude" in bid or "gpt" in bid:
                    group_id = "third_party"
        if not group_id:
            lname = raw_name.lower()
            if "gemini" in lname:
                group_id = "gemini"
            elif "claude" in lname or "gpt" in lname or "third" in lname:
                group_id = "third_party"
            else:
                group_id = f"group_{idx}"
        if group_id == "gemini":
            cn_name = "Gemini 模型组"
        elif group_id == "third_party":
            cn_name = "Claude / 第三方模型组"
        else:
            cn_name = raw_name or f"模型组 {idx + 1}"
        groups_out.append({
            "groupId": group_id,
            "displayName": cn_name,
            "rawDisplayName": raw_name,
            "description": desc,
            "weekly": weekly_info,
            "fiveHour": five_hour_info,
        })
    return groups_out


def _match_quota_group_id(label: str, model_id: str, quota_groups: List[Dict[str, Any]]) -> str:
    low_lbl = (label or "").lower()
    low_mid = (model_id or "").lower()
    group_ids = {g["groupId"] for g in quota_groups}
    if any(k in low_lbl or k in low_mid for k in ("claude", "gpt", "openai", "anthropic", "opus", "sonnet")):
        if "third_party" in group_ids:
            return "third_party"
    if any(k in low_lbl or k in low_mid for k in ("gemini", "orchestrator")):
        if "gemini" in group_ids:
            return "gemini"
    base_name = re.sub(r"\s*\([^)]*\)\s*$", "", label or "").strip().lower()
    if base_name:
        for g in quota_groups:
            if base_name in (g.get("description") or "").lower():
                return g["groupId"]
    return quota_groups[0]["groupId"] if quota_groups else "gemini"


@app.get("/api/models")
def list_models(_: None = Depends(verify_token)):
    try:
        hub = get_active_hub()
        data = call_ls_rpc_on_hub(hub, "GetCascadeModelConfigData", {})
        quota_groups = _fetch_quota_groups(hub)
        qgroup_map = {g["groupId"]: g for g in quota_groups}

        default_id = ((data.get("defaultOverrideModelConfig") or {}).get("modelOrAlias") or {}).get("model", "")
        configs = data.get("clientModelConfigs") or []
        grouped_meta = data.get("groupedModels") or {}

        by_label: Dict[str, Dict[str, Any]] = {}
        by_model_id: Dict[str, Dict[str, Any]] = {}
        ordered_configs: List[Dict[str, Any]] = []
        seen_aliases = set()

        for m in configs:
            lbl = (m.get("label") or "").strip()
            mid_slug = (m.get("modelId") or "").strip()
            if lbl:
                by_label[lbl] = m
            if mid_slug:
                by_model_id[mid_slug] = m

        for sort_entry in data.get("clientModelSorts") or []:
            for grp in sort_entry.get("groups") or []:
                for lbl in grp.get("modelLabels") or []:
                    m = by_label.get(lbl)
                    alias = ((m or {}).get("modelOrAlias") or {}).get("model", "")
                    if m and alias and alias not in seen_aliases:
                        ordered_configs.append(m)
                        seen_aliases.add(alias)
        for m in configs:
            alias = (m.get("modelOrAlias") or {}).get("model", "")
            if alias and alias not in seen_aliases:
                ordered_configs.append(m)
                seen_aliases.add(alias)

        # 建立 modelId -> (familyKey, thinkingSuffix) 索引
        slug_to_family: Dict[str, Any] = {}
        for fam_key, fam_info in grouped_meta.items():
            for tl in fam_info.get("supportedThinkingLevels") or []:
                suf = (tl.get("thinkingSuffix") or "").strip()
                if suf:
                    slug_to_family[f"{fam_key}-{suf}"] = (fam_key, suf, tl.get("thinkingDisplayName") or suf)

        models: List[Dict[str, Any]] = []
        model_families: List[Dict[str, Any]] = []
        seen_families = set()

        for m in ordered_configs:
            label = (m.get("label") or "").strip()
            alias = ((m.get("modelOrAlias") or {}).get("model") or "").strip()
            mid_slug = (m.get("modelId") or "").strip()
            if not label or not alias:
                continue

            q_info = m.get("quotaInfo") or {}
            five_h_pct = max(0, min(100, int(round(float(q_info.get("remainingFraction", 1.0) or 0.0) * 100))))
            qgid = _match_quota_group_id(label, mid_slug, quota_groups)
            qgroup = qgroup_map.get(qgid)
            weekly_pct = qgroup["weekly"]["percent"] if (qgroup and qgroup.get("weekly")) else None
            if qgroup and qgroup.get("fiveHour"):
                five_h_pct = qgroup["fiveHour"]["percent"]

            if weekly_pct is not None:
                compat_name = f"{label} (周{weekly_pct}% | 5h {five_h_pct}%)"
            else:
                compat_name = f"{label} ({five_h_pct}%)"

            models.append({
                "id": alias,
                "modelId": mid_slug,
                "name": compat_name,
                "shortName": label,
                "quota": five_h_pct,
                "fiveHourQuota": five_h_pct,
                "weeklyQuota": weekly_pct,
                "quotaGroupId": qgid,
            })

            # 组装官方同款二级模型家族
            fam_match = slug_to_family.get(mid_slug)
            if fam_match:
                fam_key = fam_match[0]
                if fam_key in seen_families:
                    continue
                seen_families.add(fam_key)
                fam_info = grouped_meta.get(fam_key) or {}
                fam_display = (fam_info.get("displayName") or re.sub(r"\s*\([^)]*\)\s*$", "", label)).strip()
                variants: List[Dict[str, Any]] = []
                fam_tag = ""
                fam_desc = ""
                for tl in fam_info.get("supportedThinkingLevels") or []:
                    suf = (tl.get("thinkingSuffix") or "").strip()
                    v_cfg = by_model_id.get(f"{fam_key}-{suf}")
                    if not v_cfg:
                        continue
                    v_alias = ((v_cfg.get("modelOrAlias") or {}).get("model") or "").strip()
                    v_label = (v_cfg.get("label") or "").strip()
                    if not v_alias:
                        continue
                    if not fam_tag and v_cfg.get("tagTitle"):
                        fam_tag = str(v_cfg.get("tagTitle"))
                    if not fam_desc and v_cfg.get("tagDescription"):
                        fam_desc = _translate_model_desc(str(v_cfg.get("tagDescription")))
                    cn_tier, en_tier, tier_desc = _TIER_META.get(
                        suf.lower(),
                        (tl.get("thinkingDisplayName") or suf, tl.get("thinkingDisplayName") or suf, ""),
                    )
                    variants.append({
                        "id": v_alias,
                        "modelId": v_cfg.get("modelId", ""),
                        "label": v_label,
                        "tierKey": suf.lower(),
                        "tierName": cn_tier,
                        "tierEn": en_tier,
                        "tierDesc": tier_desc,
                        "isDefault": (v_alias == default_id),
                    })
                if variants:
                    model_families.append({
                        "familyId": fam_key,
                        "displayName": fam_display,
                        "quotaGroupId": qgid,
                        "tag": fam_tag,
                        "description": fam_desc,
                        "hasThinkingLevels": len(variants) > 1,
                        "variants": variants,
                    })
            else:
                model_families.append({
                    "familyId": mid_slug or alias,
                    "displayName": label,
                    "quotaGroupId": qgid,
                    "tag": str(m.get("tagTitle") or ""),
                    "description": _translate_model_desc(str(m.get("tagDescription") or "")),
                    "hasThinkingLevels": False,
                    "variants": [{
                        "id": alias,
                        "modelId": mid_slug,
                        "label": label,
                        "tierKey": "",
                        "tierName": "",
                        "tierEn": "",
                        "tierDesc": "",
                        "isDefault": (alias == default_id),
                    }],
                })

        if models:
            return {
                "models": models,
                "quotaGroups": quota_groups,
                "modelFamilies": model_families,
                "defaultModelId": default_id,
                "updatedAt": int(time.time()),
            }
    except Exception:
        pass
    return {
        "models": [
            {"id": "MODEL_PLACEHOLDER_M526", "name": "Gemini 4 Hydrogen (Medium)", "shortName": "Gemini 4 Hydrogen (Medium)", "quota": 100},
            {"id": "MODEL_PLACEHOLDER_M318", "name": "Gemini 3.8 Flash (High)", "shortName": "Gemini 3.8 Flash (High)", "quota": 100},
            {"id": "MODEL_PLACEHOLDER_M418", "name": "Gemini 4 Argon (Medium)", "shortName": "Gemini 4 Argon (Medium)", "quota": 100},
        ],
        "quotaGroups": [],
        "modelFamilies": [],
        "defaultModelId": "",
        "updatedAt": int(time.time()),
    }


def resolve_model_id(requested_model: Optional[str], hub: Optional[Dict[str, Any]] = None) -> str:
    """动态解析模型参数：支持留空/default(自动追随官方最新默认)、fast(轻量快模型)、strong(高阶强模型)、具体ID或名称模糊匹配。"""
    raw = (requested_model or "").strip()
    raw_lower = raw.lower()

    # 若调用方（如「反重力遥控」APP）已传入明确的内部模型 ID，直接透传
    if raw.upper().startswith("MODEL_"):
        return raw

    default_id = ""
    ordered: List[Dict[str, Any]] = []
    try:
        data = call_ls_rpc_on_hub(hub, "GetCascadeModelConfigData", {}) if hub else call_ls_rpc("GetCascadeModelConfigData", {})
        default_id = ((data.get("defaultOverrideModelConfig") or {}).get("modelOrAlias") or {}).get("model", "")
        configs = data.get("clientModelConfigs") or []
        by_label: Dict[str, Dict[str, Any]] = {}
        by_id: Dict[str, Dict[str, Any]] = {}
        for m in configs:
            label = (m.get("label") or "").strip()
            mid = ((m.get("modelOrAlias") or {}).get("model") or "").strip()
            quota = float((m.get("quotaInfo") or {}).get("remainingFraction", 1.0) or 0.0)
            if not mid:
                continue
            item = {"id": mid, "label": label, "label_lower": label.lower(), "quota": quota}
            by_id[mid] = item
            if label:
                by_label[label] = item

        # 按官方 Recommended 顺序重排，未在排序内的附在后面
        seen_ids = set()
        for sort_entry in data.get("clientModelSorts") or []:
            for grp in sort_entry.get("groups") or []:
                for lbl in grp.get("modelLabels") or []:
                    item = by_label.get(lbl)
                    if item and item["id"] not in seen_ids:
                        ordered.append(item)
                        seen_ids.add(item["id"])
        for m in configs:
            mid = ((m.get("modelOrAlias") or {}).get("model") or "").strip()
            if mid and mid not in seen_ids and mid in by_id:
                ordered.append(by_id[mid])
                seen_ids.add(mid)

        # 若传入精确匹配在线模型 ID，直接返回
        if raw and raw in by_id:
            return raw
    except Exception:
        pass

    available = [m for m in ordered if m["quota"] > 0.0] or ordered

    def _pick_default() -> str:
        if default_id:
            matched = [m for m in ordered if m["id"] == default_id]
            if not matched or matched[0]["quota"] > 0.0:
                return default_id
        if available:
            return available[0]["id"]
        return default_id or "MODEL_PLACEHOLDER_M532"

    if not raw_lower or raw_lower in ("default", "auto"):
        return _pick_default()

    if raw_lower == "fast":
        for kw in ("flash", "low", "mini", "lite", "argon"):
            for m in available:
                if kw in m["label_lower"]:
                    return m["id"]
        return available[-1]["id"] if available else _pick_default()

    if raw_lower == "strong":
        if default_id:
            matched = [m for m in available if m["id"] == default_id]
            if matched and any(k in matched[0]["label_lower"] for k in ("high", "xhigh", "opus")):
                return default_id
        for kw in ("xhigh", "high", "opus", "pro"):
            for m in available:
                if kw in m["label_lower"]:
                    return m["id"]
        return _pick_default()

    # 名称模糊匹配（如传 "Claude Opus 5.5" 或 "Hydrogen"）
    for m in available:
        if raw_lower in m["label_lower"]:
            return m["id"]

    return _pick_default()


def _get_native_projects(hub: Optional[Dict[str, Any]] = None) -> List[Dict[str, Any]]:
    """直接从 Antigravity 引擎读取原生的全部用户项目（含无本地文件夹的纯项目如“汉化”）。"""
    target_hub = hub or get_active_hub()
    res = call_ls_rpc_on_hub(target_hub, "ListProjects", {})
    pids = res.get("projectIds") or []
    projects: List[Dict[str, Any]] = []
    for pid in pids:
        if not pid or pid == "outside-of-project":
            continue
        try:
            detail = call_ls_rpc_on_hub(target_hub, "ReadProject", {"id": pid}).get("project") or {}
        except Exception:
            continue
        if detail.get("sidecar"):
            continue
        name = (detail.get("name") or "").strip()
        if not name:
            continue
        resources = (detail.get("projectResources") or {}).get("resources") or []
        folder_path = ""
        for r in resources:
            furi = r.get("folderUri", "")
            if furi:
                folder_path = uri_to_win_path(furi)
                break
        mtime = 0
        if folder_path and os.path.isdir(folder_path):
            try:
                mtime = int(Path(folder_path).stat().st_mtime)
            except Exception:
                mtime = 0
        projects.append({
            "id": pid,
            "name": name,
            "path": folder_path,
            "mtime": mtime,
        })
    return projects


def _parse_summary_ts(raw: str) -> float:
    if not raw:
        return 0.0
    try:
        s = raw.strip().replace(" ", "T")
        if s.endswith("Z"):
            s = s[:-1] + "+00:00"
        # 截断超过 6 位的微秒/纳秒小数，兼容各版本 Python fromisoformat
        s = re.sub(r"(\.\d{6})\d+", r"\1", s)
        return datetime.fromisoformat(s).timestamp()
    except Exception:
        return 0.0


def _load_conversation_summaries() -> Dict[str, Dict[str, Any]]:
    """从 Antigravity 原生 conversation_summaries.db 读取完整元数据（标题、项目、工作区、步数、父子层级）。"""
    db_path = ANTIGRAVITY_HOME / "conversation_summaries.db"
    if not db_path.exists():
        return {}
    result: Dict[str, Dict[str, Any]] = {}
    try:
        conn = sqlite3.connect(str(db_path))
        cols = {row[1] for row in conn.execute("PRAGMA table_info(conversation_summaries)")}
        want = [
            "conversation_id",
            "title",
            "preview",
            "step_count",
            "last_modified_time",
            "workspace_uris",
            "project_id",
            "parent_conversation_id",
            "nesting_depth",
        ]
        sel_cols = [c for c in want if c in cols]
        if "conversation_id" not in sel_cols:
            conn.close()
            return {}
        for row in conn.execute(f"SELECT {', '.join(sel_cols)} FROM conversation_summaries"):
            rec = dict(zip(sel_cols, row))
            cid = (rec.get("conversation_id") or "").strip()
            if not cid:
                continue
            pid = (rec.get("project_id") or "").strip()
            if pid == "outside-of-project":
                pid = ""
            ws_path = ""
            raw_uris = (rec.get("workspace_uris") or "").strip()
            if raw_uris:
                try:
                    parsed = json.loads(raw_uris)
                    if isinstance(parsed, list) and parsed:
                        ws_path = uri_to_win_path(str(parsed[0]))
                except Exception:
                    if raw_uris.startswith("file:///"):
                        ws_path = uri_to_win_path(raw_uris)
            parent_id = (rec.get("parent_conversation_id") or "").strip()
            try:
                depth = int(rec.get("nesting_depth") or 0)
            except Exception:
                depth = 0
            try:
                step_cnt = int(rec.get("step_count") or 0)
            except Exception:
                step_cnt = 0
            result[cid] = {
                "title": (rec.get("title") or "").strip(),
                "preview": (rec.get("preview") or "").strip(),
                "step_count": step_cnt,
                "last_modified_time": (rec.get("last_modified_time") or "").strip(),
                "sort_ts": _parse_summary_ts(rec.get("last_modified_time") or ""),
                "workspace_path": ws_path,
                "project_id": pid,
                "is_subagent": bool(parent_id) or depth > 0,
            }
        conn.close()
    except Exception:
        pass
    return result


def _load_summary_project_map() -> Dict[str, str]:
    """兼容旧调用：从 conversation_summaries.db 读取 conversation_id -> project_id 映射。"""
    return {cid: m["project_id"] for cid, m in _load_conversation_summaries().items() if m.get("project_id")}


@app.get("/api/projects")
def list_projects(_: None = Depends(verify_token)):
    cfg = load_config()
    roots = cfg.get("workspace_roots", [])

    # 优先完整继承 Antigravity 原生项目列表（与桌面端完全一致）
    try:
        hub = get_active_hub()
        native_projects = _get_native_projects(hub)
        if native_projects:
            # 用最新会话时间排序，让活跃项目排在前面
            try:
                live_data = call_ls_rpc_on_hub(hub, "GetAllCascadeTrajectories", {})
                proj_ts: Dict[str, float] = {}
                for cid, info in live_data.get("trajectorySummaries", {}).items():
                    meta = info.get("trajectoryMetadata") or {}
                    pid = meta.get("projectId", "")
                    if pid:
                        tfile = BRAIN_DIR / cid / ".system_generated" / "logs" / "transcript.jsonl"
                        ts = tfile.stat().st_mtime if tfile.exists() else 0.0
                        if ts > proj_ts.get(pid, 0.0):
                            proj_ts[pid] = ts
                for p in native_projects:
                    if proj_ts.get(p["id"], 0.0) > p["mtime"]:
                        p["mtime"] = int(proj_ts[p["id"]])
            except Exception:
                pass
            native_projects.sort(key=lambda x: x["mtime"], reverse=True)
            return {"projects": native_projects, "roots": roots}
    except Exception:
        pass

    # 兜底：若引擎未返回项目，回退到扫描目录
    projects: List[Dict[str, Any]] = []
    seen = set()

    def add_proj(p_str: str, mtime_val: Optional[int] = None):
        if not p_str:
            return
        p = Path(p_str)
        if not p.exists() or not p.is_dir():
            return
        cpath = str(p.resolve())
        low = cpath.lower()
        if low in seen:
            return
        seen.add(low)
        projects.append({
            "id": "",
            "name": p.name or cpath,
            "path": cpath,
            "mtime": mtime_val if mtime_val is not None else int(p.stat().st_mtime),
        })

    for root in roots:
        rp = Path(root)
        if rp.exists() and rp.is_dir():
            try:
                for child in rp.iterdir():
                    if child.is_dir() and not child.name.startswith("."):
                        add_proj(str(child))
            except Exception:
                pass

    projects.sort(key=lambda x: x["mtime"], reverse=True)
    return {"projects": projects, "roots": roots}


@app.post("/api/projects")
def create_project(req: CreateProjectReq, _: None = Depends(verify_token)):
    name = req.name.strip().replace("/", "_").replace("\\", "_")
    if not name or name in (".", ".."):
        raise HTTPException(status_code=400, detail="项目名称不合法")
    cfg = load_config()
    roots = cfg.get("workspace_roots", [])
    root = req.root_path or (roots[0] if roots else str(Path.home() / "Documents"))
    target = Path(root) / name
    target.mkdir(parents=True, exist_ok=True)
    resolved = str(target.resolve())

    hub = get_active_hub()
    norm_target = _normalize_win_path(resolved)
    try:
        for existing in _get_native_projects(hub):
            if (existing.get("path") and _normalize_win_path(existing["path"]) == norm_target) or (
                existing.get("name") == name
            ):
                return {
                    "ok": True,
                    "id": existing["id"],
                    "name": existing["name"],
                    "path": existing.get("path") or resolved,
                    "existed": True,
                }
    except Exception:
        pass

    proj_id = str(uuid.uuid4())
    payload = {
        "project": {
            "id": proj_id,
            "name": name,
            "projectResources": {
                "resources": [
                    {"folderUri": _win_path_to_vscode_uri(resolved)}
                ]
            },
            "settings": {
                "fileAccessPolicy": "AGENT_SETTING_POLICY_ALLOW",
                "sandboxMode": False,
                "autoExecutionPolicy": "CASCADE_COMMANDS_AUTO_EXECUTION_EAGER",
                "artifactReviewMode": "ARTIFACT_REVIEW_MODE_TURBO",
            },
            "isWorkspaceOnly": False,
        },
        "backend": "BACKEND_TYPE_LOCAL",
    }
    call_ls_rpc_on_hub(hub, "CreateProject", payload)
    return {"ok": True, "id": proj_id, "name": name, "path": resolved}


@app.get("/api/conversations")
def list_conversations(_: None = Depends(verify_token)):
    live_data = call_ls_rpc("GetAllCascadeTrajectories", {})
    live_map: Dict[str, Any] = live_data.get("trajectorySummaries", {})
    summaries = _load_conversation_summaries()

    items: Dict[str, Dict[str, Any]] = {}
    for cid, info in live_map.items():
        smeta = summaries.get(cid) or {}
        if smeta.get("is_subagent"):
            continue
        meta = info.get("trajectoryMetadata") or {}
        workspaces = meta.get("workspaces") or []
        ws_path = ""
        ws_name = ""
        if workspaces and isinstance(workspaces, list):
            ws_uri = workspaces[0].get("workspaceFolderAbsoluteUri", "")
            ws_path = uri_to_win_path(ws_uri)
        if not ws_path:
            ws_path = smeta.get("workspace_path") or ""
        if ws_path:
            ws_name = os.path.basename(ws_path) or ws_path

        proj_id = (meta.get("projectId") or smeta.get("project_id") or "").strip()
        if proj_id == "outside-of-project":
            proj_id = ""

        title = (info.get("summary") or smeta.get("title") or smeta.get("preview") or "").strip() or "未命名会话"
        items[cid] = {
            "id": cid,
            "title": title,
            "status": info.get("status", "CASCADE_RUN_STATUS_IDLE"),
            "stepCount": info.get("stepCount", 0) or smeta.get("step_count", 0),
            "lastModifiedTime": info.get("lastModifiedTime", "") or smeta.get("last_modified_time", ""),
            "workspacePath": ws_path,
            "workspaceName": ws_name,
            "projectId": proj_id,
            "sortTs": _parse_summary_ts(info.get("lastModifiedTime", "")) or smeta.get("sort_ts", 0.0),
            "isLive": True,
        }

    # Merge historical conversations from conversations/*.db
    if CONVERSATIONS_DIR.exists():
        for db_path in CONVERSATIONS_DIR.glob("*.db"):
            cid = db_path.stem
            smeta = summaries.get(cid) or {}
            if smeta.get("is_subagent"):
                continue
            mtime = db_path.stat().st_mtime
            if cid in items:
                if items[cid]["sortTs"] <= 0.0:
                    items[cid]["sortTs"] = mtime
                continue
            title = (smeta.get("title") or smeta.get("preview") or "").strip()
            step_cnt = smeta.get("step_count", 0)
            if not title:
                tmeta = read_transcript_summary(cid)
                title = tmeta["title"] or f"历史会话 {cid[:8]}"
                if not step_cnt:
                    step_cnt = tmeta["step_count"]
            ws_path = smeta.get("workspace_path") or extract_db_workspace(db_path)
            ws_name = os.path.basename(ws_path) if ws_path else ""
            proj_id = smeta.get("project_id", "")
            sort_ts = smeta.get("sort_ts") or mtime
            items[cid] = {
                "id": cid,
                "title": title,
                "status": "CASCADE_RUN_STATUS_IDLE",
                "stepCount": step_cnt,
                "lastModifiedTime": smeta.get("last_modified_time") or time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(mtime)),
                "workspacePath": ws_path,
                "workspaceName": ws_name,
                "projectId": proj_id,
                "sortTs": sort_ts,
                "isLive": False,
            }

    for cid, item in items.items():
        if item["sortTs"] == 0.0:
            tfile = BRAIN_DIR / cid / ".system_generated" / "logs" / "transcript.jsonl"
            if tfile.exists():
                item["sortTs"] = tfile.stat().st_mtime
            else:
                item["sortTs"] = time.time()

    result = sorted(items.values(), key=lambda x: x["sortTs"], reverse=True)
    return {"conversations": result[:80]}


@app.post("/api/conversations")
def create_conversation(req: CreateConversationReq, _: None = Depends(verify_token)):
    prompt = req.prompt.strip()
    if not prompt:
        raise HTTPException(status_code=400, detail="指令内容不能为空")

    target_project = (req.project_path or "").strip()
    target_project_id = (req.project_id or "").strip()

    # 若只传了 project_path，自动反查对应的原生 Antigravity project_id
    if not target_project_id and target_project:
        try:
            norm_target = _normalize_win_path(target_project)
            for p in _get_native_projects():
                if p.get("path") and _normalize_win_path(p["path"]) == norm_target:
                    target_project_id = p["id"]
                    break
        except Exception:
            pass

    matched_hub = find_hub_for_project(target_project) if target_project else None
    target_hub = matched_hub or get_active_hub()

    start_payload: Dict[str, Any] = {"source": 1}
    if target_project_id:
        start_payload["projectEnvConfig"] = {
            "projectId": target_project_id,
            "defaultProjectEnvironment": {},
        }
    elif target_project:
        start_payload["workspaceUris"] = [win_path_to_uri(target_project)]

    resolved_model = resolve_model_id(req.model, target_hub)

    try:
        start_res = call_ls_rpc_on_hub(target_hub, "StartCascade", start_payload)
        conv_id = start_res.get("cascadeId", "")
        if conv_id:
            msg_payload: Dict[str, Any] = {
                "cascadeId": conv_id,
                "items": [{"text": prompt}],
                "cascadeConfig": {
                    "plannerConfig": {"requestedModel": {"model": resolved_model}}
                },
            }
            call_ls_rpc_on_hub(target_hub, "SendUserCascadeMessage", msg_payload)
            return {
                "ok": True,
                "conversationId": conv_id,
                "projectId": target_project_id,
                "routedHubPort": target_hub.get("httpPort"),
                "model": resolved_model,
                "method": "StartCascade",
            }
    except Exception:
        pass

    # Fallback to agentapi if native StartCascade RPC fails
    flat_prompt = " ".join(prompt.splitlines()).strip()
    args = ["new-conversation"]
    if resolved_model:
        args.append(f"--model={resolved_model}")
    if req.title:
        args.append(f"--title={req.title}")
    args.append(flat_prompt)

    cwd = target_project if target_project and os.path.isdir(target_project) else str(ANTIGRAVITY_HOME / "scratch")
    os.makedirs(cwd, exist_ok=True)
    res = run_agentapi(args, cwd=cwd, hub=target_hub)
    conv_id = res.get("response", {}).get("newConversation", {}).get("conversationId", "")
    return {
        "ok": True,
        "conversationId": conv_id,
        "routedHubPort": target_hub.get("httpPort") if target_hub else None,
        "method": "agentapi",
        "raw": res,
    }


@app.get("/api/health")
def get_server_health(detail: bool = False, _: None = Depends(verify_token)):
    hubs = get_all_active_hubs()
    hub_list: List[Dict[str, Any]] = []
    running_tasks: List[Dict[str, Any]] = []

    for h in hubs:
        workspaces_seen = set()
        try:
            live_data = call_ls_rpc_on_hub(h, "GetAllCascadeTrajectories", {})
            for cid, info in live_data.get("trajectorySummaries", {}).items():
                meta = info.get("trajectoryMetadata") or {}
                for ws in (meta.get("workspaces") or []):
                    wp = uri_to_win_path(ws.get("workspaceFolderAbsoluteUri", ""))
                    if wp:
                        workspaces_seen.add(wp)
                st = str(info.get("status", ""))
                if "RUNNING" in st.upper() or "ACTIVE" in st.upper():
                    running_tasks.append({
                        "conversation_id": cid,
                        "title": info.get("summary") or "未命名会话",
                        "status": st,
                        "hub_port": h.get("httpPort"),
                    })
        except Exception:
            pass

        entry: Dict[str, Any] = {
            "hub_file": h.get("_hubFile", ""),
            "pid": h.get("pid"),
            "http_port": h.get("httpPort"),
            "ls_version": h.get("lsVersion", "unknown"),
            "workspaces": sorted(workspaces_seen),
        }
        if detail:
            entry["https_port"] = h.get("httpsPort")
        hub_list.append(entry)

    return {
        "ok": len(hub_list) > 0,
        "active_hub_count": len(hub_list),
        "running_task_count": len(running_tasks),
        "hubs": hub_list,
        "running_tasks": running_tasks,
    }


@app.post("/api/conversations/{cid}/stop")
def stop_conversation(cid: str, _: None = Depends(verify_token)):
    cid = cid.strip()
    if not cid:
        raise HTTPException(status_code=400, detail="conversation_id 不能为空")

    # 优先在包含该会话的 hub 上调用 CancelCascadeInvocation
    hubs = get_all_active_hubs()
    if not hubs:
        raise HTTPException(status_code=503, detail="未检测到运行中的 Antigravity 服务")

    target_hub = hubs[0]
    for h in hubs:
        try:
            live_data = call_ls_rpc_on_hub(h, "GetAllCascadeTrajectories", {})
            if cid in live_data.get("trajectorySummaries", {}):
                target_hub = h
                break
        except Exception:
            continue

    call_ls_rpc_on_hub(target_hub, "CancelCascadeInvocation", {"cascadeId": cid})

    # 确认最新状态
    new_status = "UNKNOWN"
    try:
        live_data = call_ls_rpc_on_hub(target_hub, "GetAllCascadeTrajectories", {})
        info = live_data.get("trajectorySummaries", {}).get(cid)
        if info:
            new_status = info.get("status", "UNKNOWN")
    except Exception:
        pass

    return {
        "ok": True,
        "conversation_id": cid,
        "status": new_status,
        "hub_port": target_hub.get("httpPort"),
    }


_agy_context_cache_lock = threading.Lock()
_agy_context_cache: Dict[str, Dict[str, Any]] = {}
_AGY_CONTEXT_CACHE_MAX = 64


def _safe_int(val: Any, default: int = 0) -> int:
    try:
        if val is None or val == "":
            return default
        return int(float(val))
    except Exception:
        return default


def _extract_agy_context_usage(
    target_hub: Optional[Dict[str, Any]],
    cid: str,
    step_count: Any,
    last_modified: str,
) -> Optional[Dict[str, Any]]:
    if target_hub is None or not cid:
        return None
    cache_key = f"{step_count}|{last_modified}"
    with _agy_context_cache_lock:
        cached = _agy_context_cache.get(cid)
        if cached and cached.get("key") == cache_key:
            return cached.get("value")

    result: Optional[Dict[str, Any]] = None
    try:
        traj = call_ls_rpc_on_hub(target_hub, "GetCascadeTrajectory", {"cascadeId": cid})
        t = traj.get("trajectory") or {}
        gm_list = t.get("generatorMetadata") or []
        for item in reversed(gm_list):
            cm = (item or {}).get("chatModel") or {}
            if not isinstance(cm, dict):
                continue
            model_name = str(cm.get("modelDisplayName") or cm.get("responseModel") or cm.get("model") or "")
            csm = cm.get("chatStartMetadata") or {}
            cwm = csm.get("contextWindowMetadata") if isinstance(csm, dict) else None
            if isinstance(cwm, dict) and _safe_int(cwm.get("maxContextTokens")) > 0:
                used = _safe_int(cwm.get("estimatedTokensUsed"))
                max_tok = _safe_int(cwm.get("maxContextTokens"))
                breakdown: List[Dict[str, Any]] = []
                tb = cwm.get("tokenBreakdown") or {}
                for grp in (tb.get("groups") or []):
                    if not isinstance(grp, dict):
                        continue
                    g_tok = _safe_int(grp.get("numTokens"))
                    g_name = str(grp.get("name") or "").strip()
                    if g_name and g_tok > 0:
                        breakdown.append({"name": g_name, "tokens": g_tok})
                pct = round(min(100.0, (used * 100.0) / max_tok), 1) if max_tok > 0 else 0.0
                result = {
                    "usedTokens": used,
                    "maxTokens": max_tok,
                    "percent": pct,
                    "modelName": model_name,
                    "breakdown": breakdown,
                    "source": "native",
                }
                break

            usage = cm.get("usage")
            if isinstance(usage, dict):
                inp = _safe_int(usage.get("inputTokens"))
                cache_r = _safe_int(usage.get("cacheReadTokens"))
                out = _safe_int(usage.get("outputTokens"))
                total_used = inp + cache_r + out
                if total_used > 0:
                    max_tok = 512000
                    pct = round(min(100.0, (total_used * 100.0) / max_tok), 1)
                    result = {
                        "usedTokens": total_used,
                        "maxTokens": max_tok,
                        "percent": pct,
                        "modelName": model_name,
                        "breakdown": [],
                        "source": "usage_fallback",
                    }
                    break
    except Exception:
        result = None

    with _agy_context_cache_lock:
        if len(_agy_context_cache) >= _AGY_CONTEXT_CACHE_MAX:
            oldest = next(iter(_agy_context_cache))
            _agy_context_cache.pop(oldest, None)
        _agy_context_cache[cid] = {"key": cache_key, "value": result}
    return result


@app.get("/api/conversations/{cid}/messages")
def get_conversation_messages(cid: str, _: None = Depends(verify_token)):
    status = "CASCADE_RUN_STATUS_IDLE"
    title = ""
    workspace = ""
    pending_interaction: Optional[Dict[str, Any]] = None
    context_usage: Optional[Dict[str, Any]] = None
    target_hub: Optional[Dict[str, Any]] = None
    is_live = False
    live_step_count: Any = 0
    live_last_mod = ""
    try:
        target_hub = find_hub_for_conversation(cid)
        if target_hub is not None:
            live_data = call_ls_rpc_on_hub(target_hub, "GetAllCascadeTrajectories", {})
            info = live_data.get("trajectorySummaries", {}).get(cid)
            if info:
                is_live = True
                status = info.get("status", status)
                title = info.get("summary", "")
                live_step_count = info.get("stepCount", 0)
                live_last_mod = str(info.get("lastModifiedTime") or "")
                workspaces = (info.get("trajectoryMetadata") or {}).get("workspaces") or []
                if workspaces:
                    workspace = uri_to_win_path(workspaces[0].get("workspaceFolderAbsoluteUri", ""))
        else:
            target_hub = get_active_hub()
            live_data = call_ls_rpc_on_hub(target_hub, "GetAllCascadeTrajectories", {})
            info = live_data.get("trajectorySummaries", {}).get(cid)
            if info:
                is_live = True
                status = info.get("status", status)
                title = info.get("summary", "")
                live_step_count = info.get("stepCount", 0)
                live_last_mod = str(info.get("lastModifiedTime") or "")
                workspaces = (info.get("trajectoryMetadata") or {}).get("workspaces") or []
                if workspaces:
                    workspace = uri_to_win_path(workspaces[0].get("workspaceFolderAbsoluteUri", ""))
    except Exception:
        pass

    if is_live and target_hub is not None:
        try:
            waiting = _extract_waiting_interactions(target_hub, cid)
            if waiting:
                ask_items = [w for w in waiting if w.get("type") == "ask_question"]
                pending_interaction = ask_items[0] if ask_items else waiting[0]
        except Exception:
            pass
        try:
            context_usage = _extract_agy_context_usage(target_hub, cid, live_step_count, live_last_mod)
        except Exception:
            pass

    tfile = BRAIN_DIR / cid / ".system_generated" / "logs" / "transcript.jsonl"
    messages: List[Dict[str, Any]] = []
    if tfile.exists():
        with open(tfile, "r", encoding="utf-8", errors="replace") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    step = json.loads(line)
                except Exception:
                    continue
                stype = step.get("type", "")
                if stype == "USER_INPUT":
                    txt = extract_user_prompt(step.get("content", ""))
                    if txt:
                        messages.append({
                            "role": "user",
                            "content": txt,
                            "thinking": "",
                            "tools": [],
                            "status": step.get("status", "DONE"),
                            "createdAt": step.get("createdAt") or step.get("created_at", ""),
                        })
                elif stype == "SYSTEM_MESSAGE":
                    raw_sys = step.get("content", "")
                    # 过滤 Antigravity 系统内部的后台任务/服务器通知，不当作用户消息展示
                    if (
                        "Task id \"" in raw_sys
                        or "All your subagents and background tasks" in raw_sys
                        or "sender=system " in raw_sys
                        or "/task-" in raw_sys
                    ):
                        continue
                    if "sender=" in raw_sys and "content=" in raw_sys:
                        m = re.search(r"content=(.*)$", raw_sys, re.DOTALL)
                        if m:
                            msg_txt = m.group(1).replace("</SYSTEM_MESSAGE>", "").strip()
                            if msg_txt:
                                messages.append({
                                    "role": "user",
                                    "content": msg_txt,
                                    "thinking": "",
                                    "tools": [],
                                    "status": step.get("status", "DONE"),
                                    "createdAt": step.get("createdAt") or step.get("created_at", ""),
                                })
                elif stype == "PLANNER_RESPONSE":
                    content = (step.get("content") or "").strip()
                    thinking = (step.get("thinking") or "").strip()
                    tool_calls = step.get("toolCalls") or step.get("tool_calls") or []
                    tools = [tc.get("name", "") for tc in tool_calls if isinstance(tc, dict) and tc.get("name")]
                    if content or tools or step.get("status") != "DONE":
                        messages.append({
                            "role": "assistant",
                            "content": content,
                            "thinking": thinking,
                            "tools": tools,
                            "status": step.get("status", "DONE"),
                            "createdAt": step.get("createdAt") or step.get("created_at", ""),
                        })

    if not messages:
        try:
            for h in get_all_active_hubs():
                try:
                    traj = call_ls_rpc_on_hub(h, "GetCascadeTrajectory", {"cascadeId": cid})
                except Exception:
                    continue
                steps = (traj.get("trajectory") or {}).get("steps") or []
                if not steps:
                    continue
                for s in steps:
                    if s.get("type") == "CORTEX_STEP_TYPE_ERROR_MESSAGE":
                        err_obj = (s.get("errorMessage") or {}).get("error") or {}
                        err_txt = (
                            err_obj.get("shortError")
                            or err_obj.get("modelErrorMessage")
                            or err_obj.get("userErrorMessage")
                            or "Agent execution error"
                        )
                        messages.append({
                            "role": "assistant",
                            "content": f"[执行异常] {err_txt}",
                            "thinking": "",
                            "tools": [],
                            "status": "ERROR",
                            "createdAt": (s.get("metadata") or {}).get("createdAt", ""),
                        })
                break
        except Exception:
            pass

    return {
        "conversationId": cid,
        "title": title,
        "status": status,
        "workspace": workspace,
        "messages": messages,
        "pendingInteraction": pending_interaction,
        "contextUsage": context_usage,
    }


@app.post("/api/conversations/{cid}/interaction")
def handle_conversation_interaction(cid: str, req: HandleInteractionReq, _: None = Depends(verify_token)):
    cid = cid.strip()
    if not cid:
        raise HTTPException(status_code=400, detail="conversation_id 不能为空")

    target_hub = find_hub_for_conversation(cid)
    if target_hub is None:
        hubs = get_all_active_hubs()
        if not hubs:
            raise HTTPException(status_code=503, detail="未检测到运行中的 Antigravity 服务")
        target_hub = hubs[0]

    waiting = _extract_waiting_interactions(target_hub, cid)
    ask_waiting = [w for w in waiting if w.get("type") == "ask_question"]

    matched: Optional[Dict[str, Any]] = None
    if req.stepIndex >= 0:
        for w in ask_waiting:
            if w.get("stepIndex") == req.stepIndex:
                matched = w
                break
    if matched is None and ask_waiting:
        matched = ask_waiting[0]

    if matched is None:
        return {"ok": True, "alreadyResolved": True, "cancelled": req.cancelled}

    traj_id = (req.trajectoryId or "").strip() or matched["trajectoryId"]
    step_idx = req.stepIndex if (req.stepIndex >= 0 and req.stepIndex == matched["stepIndex"]) else matched["stepIndex"]

    if req.cancelled:
        aq_payload: Dict[str, Any] = {"cancelled": True}
    else:
        orig_qs = matched.get("questions") or []
        proto_responses: List[Dict[str, Any]] = []
        total = max(len(orig_qs), len(req.responses))
        for i in range(total):
            orig = orig_qs[i] if i < len(orig_qs) else {}
            ans = req.responses[i] if i < len(req.responses) else None
            q_text = (ans.question if ans and ans.question else orig.get("question", ""))
            q_opts = (ans.options if ans and ans.options else orig.get("options", []))
            q_multi = bool(orig.get("isMultiSelect", ans.isMultiSelect if ans else False))
            sel_ids = list(ans.selectedOptionIds) if ans else []
            write_in = (ans.writeInResponse or "").strip() if ans else ""
            skipped = bool(ans.skipped) if ans else (not sel_ids and not write_in)
            proto_responses.append({
                "question": q_text,
                "options": q_opts,
                "isMultiSelect": q_multi,
                "selectedOptionIds": sel_ids,
                "writeInResponse": write_in,
                "skipped": skipped,
            })
        aq_payload = {
            "responses": proto_responses,
            "cancelled": False,
        }

    call_ls_rpc_on_hub(target_hub, "HandleCascadeUserInteraction", {
        "cascadeId": cid,
        "interaction": {
            "trajectoryId": traj_id,
            "stepIndex": int(step_idx),
            "askQuestion": aq_payload,
        },
    })
    return {"ok": True, "cancelled": req.cancelled, "stepIndex": int(step_idx)}


@app.post("/api/conversations/{cid}/messages")
def send_message(cid: str, req: SendMessageReq, _: None = Depends(verify_token)):
    content = req.content.strip()
    if not content:
        raise HTTPException(status_code=400, detail="消息不能为空")

    hubs = get_all_active_hubs()
    if not hubs:
        raise HTTPException(status_code=503, detail="未检测到运行中的 Antigravity 服务")
    target_hub = hubs[0]
    for h in hubs:
        try:
            live_data = call_ls_rpc_on_hub(h, "GetAllCascadeTrajectories", {})
            if cid in live_data.get("trajectorySummaries", {}):
                target_hub = h
                break
        except Exception:
            continue

    # 发送消息前先自动解锁等待中的 ask_question 卡点，防止新消息只排队不执行
    unlocked = 0
    try:
        unlocked = _cancel_waiting_ask_questions(target_hub, cid)
    except Exception:
        pass

    payload: Dict[str, Any] = {
        "cascadeId": cid,
        "items": [{"text": content}],
    }
    if req.model:
        resolved_model = resolve_model_id(req.model, target_hub)
        payload["cascadeConfig"] = {
            "plannerConfig": {
                "requestedModel": {"model": resolved_model}
            }
        }
    try:
        call_ls_rpc_on_hub(target_hub, "SendUserCascadeMessage", payload)
        return {"ok": True, "method": "SendUserCascadeMessage", "unlockedInteractions": unlocked}
    except HTTPException:
        # Fallback to agentapi if native RPC rejects
        res = run_agentapi(["send-message", cid, content], hub=target_hub)
        return {"ok": True, "method": "agentapi", "unlockedInteractions": unlocked, "raw": res}


@app.post("/api/upload")
async def upload_file(
    file: UploadFile = File(...),
    project_path: Optional[str] = Form(default=None),
    target_dir: Optional[str] = Form(default=None),
    _: None = Depends(verify_token),
):
    cfg = load_config()
    roots = cfg.get("workspace_roots", [])
    if target_dir and os.path.isdir(target_dir):
        upload_dir = Path(target_dir)
    else:
        base = Path(project_path) if project_path and os.path.isdir(project_path) else Path(roots[0] if roots else str(Path.home() / "Documents"))
        upload_dir = base / "_mobile_uploads"
    upload_dir.mkdir(parents=True, exist_ok=True)

    safe_name = os.path.basename(file.filename or f"upload_{int(time.time())}")
    target = upload_dir / safe_name
    if target.exists():
        stem, suffix = os.path.splitext(safe_name)
        target = upload_dir / f"{stem}_{int(time.time())}{suffix}"

    data_written = 0
    with open(target, "wb") as f:
        while True:
            chunk = await file.read(1024 * 256)
            if not chunk:
                break
            f.write(chunk)
            data_written += len(chunk)

    return {
        "ok": True,
        "filename": target.name,
        "path": str(target.resolve()),
        "size": data_written,
    }


@app.get("/api/drives")
def list_drives(_: None = Depends(verify_token)):
    shortcuts: List[Dict[str, str]] = []
    user_home = Path(os.path.expanduser("~"))
    for label, p in [
        ("🖥 云电脑桌面", user_home / "Desktop"),
        ("📥 下载目录", user_home / "Downloads"),
        ("📄 文档目录", user_home / "Documents"),
        ("📁 AGY工作区", Path(str(Path.home() / "Documents"))),
    ]:
        if p.exists() and p.is_dir():
            shortcuts.append({"name": label, "path": str(p.resolve())})

    import string
    for letter in string.ascii_uppercase:
        drive = f"{letter}:\\"
        if os.path.exists(drive):
            shortcuts.append({"name": f"💾 本地磁盘 ({letter}:)", "path": drive})

    return {"shortcuts": shortcuts}


@app.get("/api/files")
def list_files(path: str = Query(...), _: None = Depends(verify_token)):
    p = Path(path)
    if not p.exists() or not p.is_dir():
        raise HTTPException(status_code=404, detail="目录不存在")
    resolved = p.resolve()
    parent_str = str(resolved.parent) if resolved.parent != resolved else ""
    entries = []
    try:
        children = sorted(resolved.iterdir(), key=lambda x: (not x.is_dir(), x.name.lower()))
    except PermissionError:
        raise HTTPException(status_code=403, detail="无权访问该系统目录")
    for child in children:
        if child.name.startswith(".") or child.name in ("$RECYCLE.BIN", "System Volume Information"):
            continue
        try:
            size = child.stat().st_size if child.is_file() else 0
            entries.append({
                "name": child.name,
                "path": str(child.resolve()),
                "isDir": child.is_dir(),
                "size": size,
            })
        except Exception:
            continue
    return {"path": str(resolved), "parent": parent_str, "entries": entries[:300]}


@app.get("/api/files/download")
def download_file(path: str = Query(...), _: None = Depends(verify_token)):
    p = Path(path)
    if not p.exists() or not p.is_file():
        raise HTTPException(status_code=404, detail="文件不存在")
    return FileResponse(path=str(p), filename=p.name)


def _assert_safe_manage_path(p: Path) -> Path:
    resolved = p.resolve()
    # 禁止对盘符根目录或关键系统目录执行删除/移动/重命名
    if resolved.parent == resolved:
        raise HTTPException(status_code=403, detail="禁止对磁盘根目录执行此操作")
    low = str(resolved).lower()
    protected = {
        r"c:\windows",
        r"c:\program files",
        r"c:\program files (x86)",
        r"c:\users",
        str(Path.home().resolve()).lower(),
    }
    if low in protected or any(low.startswith(r"c:\windows\\") for _ in [0]):
        raise HTTPException(status_code=403, detail="禁止操作系统关键目录")
    return resolved


def _unique_dest_path(dst_dir: Path, name: str) -> Path:
    candidate = dst_dir / name
    if not candidate.exists():
        return candidate
    stem, suffix = os.path.splitext(name)
    idx = 1
    while True:
        alt = dst_dir / f"{stem}_副本{idx}{suffix}"
        if not alt.exists():
            return alt
        idx += 1


@app.post("/api/files/mkdir")
def mkdir_file(req: FilePathReq, _: None = Depends(verify_token)):
    p = Path(req.path.strip())
    if not req.path.strip():
        raise HTTPException(status_code=400, detail="目录路径不能为空")
    _assert_safe_manage_path(p)
    if p.exists():
        raise HTTPException(status_code=409, detail="同名文件或目录已存在")
    try:
        p.mkdir(parents=True, exist_ok=False)
        return {"ok": True, "path": str(p.resolve())}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"新建文件夹失败: {e}")


@app.post("/api/files/rename")
def rename_file(req: FileRenameReq, _: None = Depends(verify_token)):
    p = _assert_safe_manage_path(Path(req.path.strip()))
    if not p.exists():
        raise HTTPException(status_code=404, detail="目标不存在")
    new_name = req.new_name.strip()
    if not new_name or any(sep in new_name for sep in ("/", "\\", "..")):
        raise HTTPException(status_code=400, detail="新名称不合法")
    target = p.parent / new_name
    if target.exists():
        raise HTTPException(status_code=409, detail="同目录下已存在同名项")
    try:
        p.rename(target)
        return {"ok": True, "path": str(target.resolve()), "name": target.name}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"重命名失败: {e}")


@app.post("/api/files/copy")
def copy_file(req: FileTransferReq, _: None = Depends(verify_token)):
    src = Path(req.src.strip()).resolve()
    dst_dir = Path(req.dst_dir.strip()).resolve()
    if not src.exists():
        raise HTTPException(status_code=404, detail="源文件/目录不存在")
    if not dst_dir.exists() or not dst_dir.is_dir():
        raise HTTPException(status_code=404, detail="目标目录不存在")
    if src.is_dir():
        try:
            dst_dir.relative_to(src)
            raise HTTPException(status_code=400, detail="不能将目录复制到其自身或子目录中")
        except ValueError:
            pass
    dest = _unique_dest_path(dst_dir, src.name)
    try:
        if src.is_dir():
            shutil.copytree(src, dest)
        else:
            shutil.copy2(src, dest)
        return {"ok": True, "path": str(dest), "name": dest.name}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"复制失败: {e}")


@app.post("/api/files/move")
def move_file(req: FileTransferReq, _: None = Depends(verify_token)):
    src = _assert_safe_manage_path(Path(req.src.strip()))
    dst_dir = Path(req.dst_dir.strip()).resolve()
    if not src.exists():
        raise HTTPException(status_code=404, detail="源文件/目录不存在")
    if not dst_dir.exists() or not dst_dir.is_dir():
        raise HTTPException(status_code=404, detail="目标目录不存在")
    if src.parent == dst_dir:
        raise HTTPException(status_code=400, detail="源文件已在当前目录中")
    if src.is_dir():
        try:
            dst_dir.relative_to(src)
            raise HTTPException(status_code=400, detail="不能将目录移动到其自身或子目录中")
        except ValueError:
            pass
    dest = _unique_dest_path(dst_dir, src.name)
    try:
        shutil.move(str(src), str(dest))
        return {"ok": True, "path": str(dest), "name": dest.name}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"移动失败: {e}")


@app.post("/api/files/delete")
def delete_file(req: FilePathReq, _: None = Depends(verify_token)):
    p = _assert_safe_manage_path(Path(req.path.strip()))
    if not p.exists():
        raise HTTPException(status_code=404, detail="文件或目录不存在")
    try:
        if p.is_dir():
            shutil.rmtree(p)
        else:
            p.unlink()
        return {"ok": True, "deleted": str(p)}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"删除失败: {e}")


if __name__ == "__main__":
    import sys
    try:
        with open(BASE_DIR / "gateway.pid", "w", encoding="utf-8") as pf:
            pf.write(str(os.getpid()))
    except Exception:
        pass
    if sys.stdout is None or sys.stderr is None:
        log_path = BASE_DIR / "gateway.log"
        log_f = open(log_path, "a", encoding="utf-8", buffering=1)
        if sys.stdout is None:
            sys.stdout = log_f
        if sys.stderr is None:
            sys.stderr = log_f
    cfg = load_config()
    uvicorn.run(
        app,
        host=cfg.get("host", "127.0.0.1"),
        port=int(cfg.get("port", 18900)),
        log_config=None,
    )
