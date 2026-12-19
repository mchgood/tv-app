"""播放源健康检测：服务端定期或按需探测线路状态，遵守家庭专属线路不全局停用边界。"""

import asyncio
import os
import re
import sqlite3
import time
from contextlib import asynccontextmanager
from dataclasses import dataclass
from threading import Lock

import httpx
from fastapi import APIRouter, Body, HTTPException
from pydantic import Field

from catalog import Channel, Input, line_entries

PROBE_SOURCE = "server"
PROBE_NOTICE = "检测结果仅代表服务器所在网络，家庭专属线路以电视端实际播放为准。"
FAMILY_UNREACHABLE_NOTE = "服务端不可达（以电视端为准）"
DEGRADED_NOTE = "连续失败已自动降级，恢复后重新启用"
MAX_PROBE_BYTES = 65536


@dataclass(frozen=True)
class ProbeResult:
    ok: bool
    latency_ms: int | None = None
    resolution: str | None = None
    error: str = ""


class CheckRequest(Input):
    channelId: str | None = Field(default=None, pattern=r"^[a-f0-9]{32}$")


class LinePolicy(Input):
    familyOnly: bool


def sanitize_error(message: str) -> str:
    """脱敏错误摘要，移除地址、凭据与多余换行。"""
    if not message:
        return ""
    cleaned = re.sub(r"https?://\S+", "[已脱敏地址]", str(message))
    cleaned = re.sub(
        r"(?i)(token|password|passwd|secret|auth|key|cookie)\s*[=:]\s*\S+",
        r"\1=[已脱敏]",
        cleaned,
    )
    cleaned = re.sub(r"\b(?:\d{1,3}\.){3}\d{1,3}\b", "[已脱敏主机]", cleaned)
    cleaned = " ".join(cleaned.split())
    return cleaned[:80]


def extract_resolution(text: str = "", headers: dict | None = None) -> str | None:
    """从 HLS 主播放列表的 RESOLUTION= 或响应头提取可得分辨率。"""
    if headers:
        for key in ("x-video-resolution", "x-stream-resolution"):
            for hk, hv in headers.items():
                if hk.lower() == key and re.fullmatch(r"\d{2,5}x\d{2,5}", hv.strip()):
                    return hv.strip()
    if not text:
        return None
    matches = re.findall(r"RESOLUTION\s*=\s*(\d{2,5})x(\d{2,5})", text, flags=re.I)
    if not matches:
        return None
    best = max(matches, key=lambda pair: int(pair[0]) * int(pair[1]))
    return f"{int(best[0])}x{int(best[1])}"


def _approved_origins() -> set[str]:
    raw = os.getenv("PUBLIC_ORIGINS", "")
    return {item.strip() for item in raw.split(",") if item.strip()}


def _family_only_origins() -> set[str]:
    raw = os.getenv("HEALTH_FAMILY_ONLY_ORIGINS", "")
    return {item.strip() for item in raw.split(",") if item.strip()}


def _url_origin(url: str) -> str:
    return "/".join(url.split("/", 3)[:3])


def is_family_only_line(channel: Channel, url: str, manual_flag: bool = False) -> bool:
    """判断线路是否属于家庭专属/内网保护范围（服务器不可达时不降级、不禁用）。"""
    return bool(
        manual_flag
        or channel.familyOnly
        or channel.skipGlobalDisable
        or url in channel.familyOnlyUrls
        or _url_origin(url) in _family_only_origins()
    )


def probe_url(url: str, *, timeout: float = 5.0) -> ProbeResult:
    """默认服务端探测：仅允许获准公开来源，无重定向，限时限量读取。"""
    try:
        Channel.public_url(url)
    except ValueError:
        return ProbeResult(ok=False, error="地址不符合探测规范")
    if _url_origin(url) not in _approved_origins():
        return ProbeResult(ok=False, error="来源未获准探测")

    started = time.monotonic()
    try:
        with httpx.stream(
            "GET",
            url,
            timeout=timeout,
            trust_env=False,
            follow_redirects=False,
            headers={"Accept-Encoding": "identity"},
        ) as response:
            latency_ms = max(0, int((time.monotonic() - started) * 1000))
            if 300 <= response.status_code < 400:
                return ProbeResult(ok=False, latency_ms=latency_ms, error="响应发生跳转")
            if response.status_code < 200 or response.status_code >= 300:
                return ProbeResult(
                    ok=False,
                    latency_ms=latency_ms,
                    error=f"HTTP {response.status_code}",
                )
            content_type = response.headers.get("content-type", "").lower()
            is_playlist = (
                url.lower().endswith((".m3u8", ".m3u"))
                or "mpegurl" in content_type
                or "text/" in content_type
            )
            data = bytearray()
            for chunk in response.iter_bytes():
                data.extend(chunk)
                if not is_playlist or len(data) >= MAX_PROBE_BYTES:
                    break
            text = data[:MAX_PROBE_BYTES].decode("utf-8", errors="ignore")
            resolution = extract_resolution(text, dict(response.headers))
            return ProbeResult(ok=True, latency_ms=latency_ms, resolution=resolution)
    except (httpx.TimeoutException, TimeoutError):
        latency_ms = max(0, int((time.monotonic() - started) * 1000))
        return ProbeResult(ok=False, latency_ms=latency_ms, error="探测超时")
    except (httpx.HTTPError, OSError):
        latency_ms = max(0, int((time.monotonic() - started) * 1000))
        return ProbeResult(ok=False, latency_ms=latency_ms, error="连接失败")
    except Exception:
        return ProbeResult(ok=False, error="探测异常")


def _normalize_probe_result(raw) -> ProbeResult:
    if isinstance(raw, ProbeResult):
        return ProbeResult(
            ok=bool(raw.ok),
            latency_ms=int(raw.latency_ms) if raw.latency_ms is not None else None,
            resolution=raw.resolution,
            error="" if raw.ok else sanitize_error(raw.error or "探测失败"),
        )
    if isinstance(raw, dict):
        ok = bool(raw.get("ok"))
        latency = raw.get("latencyMs", raw.get("latency_ms"))
        resolution = raw.get("resolution")
        if resolution is None and raw.get("playlist"):
            resolution = extract_resolution(str(raw["playlist"]))
        error = "" if ok else sanitize_error(str(raw.get("error") or "探测失败"))
        return ProbeResult(
            ok=ok,
            latency_ms=max(0, int(latency)) if latency is not None else None,
            resolution=str(resolution) if resolution else None,
            error=error,
        )
    raise TypeError("探测结果格式无效")


def _ensure_tables(db: sqlite3.Connection) -> None:
    db.execute(
        """CREATE TABLE IF NOT EXISTS health_lines (
            line_id TEXT PRIMARY KEY,
            channel_id TEXT NOT NULL,
            url TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'unknown',
            latency_ms INTEGER,
            resolution TEXT,
            consecutive_failures INTEGER NOT NULL DEFAULT 0,
            degraded INTEGER NOT NULL DEFAULT 0,
            family_only INTEGER NOT NULL DEFAULT 0,
            checked_at INTEGER,
            error TEXT NOT NULL DEFAULT ''
        )"""
    )
    db.execute(
        """CREATE TABLE IF NOT EXISTS health_history (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            line_id TEXT NOT NULL,
            channel_id TEXT NOT NULL,
            status TEXT NOT NULL,
            latency_ms INTEGER,
            resolution TEXT,
            error TEXT NOT NULL DEFAULT '',
            checked_at INTEGER NOT NULL,
            probe_source TEXT NOT NULL DEFAULT 'server'
        )"""
    )


def _has_health_table(db: sqlite3.Connection) -> bool:
    row = db.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='health_lines'"
    ).fetchone()
    return row is not None


def degraded_line_ids(db: sqlite3.Connection, draft) -> set[str]:
    """返回当前草稿中允许自动降级（且非家庭专属）的线路编号集合。"""
    if not _has_health_table(db):
        return set()
    rows = {
        line_id: (bool(degraded), bool(family_only))
        for line_id, degraded, family_only in db.execute(
            "SELECT line_id, degraded, family_only FROM health_lines"
        )
    }
    result = set()
    for channel in draft.channels:
        for line_id, url, _ in line_entries(channel):
            degraded, manual_family = rows.get(line_id, (False, False))
            if degraded and not is_family_only_line(channel, url, manual_family):
                result.add(line_id)
    return result


def _build_snapshot(db: sqlite3.Connection, draft) -> tuple[dict, list[dict], list[dict]]:
    stored = {}
    history = []
    if _has_health_table(db):
        for row in db.execute(
            """SELECT line_id, status, latency_ms, resolution, consecutive_failures,
                      degraded, family_only, checked_at, error
               FROM health_lines"""
        ):
            stored[row[0]] = row
        for row in db.execute(
            """SELECT line_id, channel_id, status, latency_ms, resolution, error, checked_at, probe_source
               FROM health_history
               ORDER BY id DESC
               LIMIT 50"""
        ):
            history.append(
                {
                    "lineId": row[0],
                    "channelId": row[1],
                    "status": row[2],
                    "latencyMs": row[3],
                    "resolution": row[4],
                    "error": row[5],
                    "checkedAt": row[6],
                    "probeSource": row[7],
                }
            )

    active_line_ids = set()
    degraded_ids = degraded_line_ids(db, draft)
    channels_view = []
    total_lines = ok_lines = failed_lines = unknown_lines = degraded_lines = family_only_lines = 0
    last_checked_at = None

    for channel in draft.channels:
        entries = line_entries(channel)
        ordered = sorted(entries, key=lambda item: (item[0] in degraded_ids, item[2]))
        effective_map = {line_id: pos for pos, (line_id, _, _) in enumerate(ordered, 1)}
        lines_view = []
        for line_id, url, orig_priority in entries:
            active_line_ids.add(line_id)
            total_lines += 1
            rec = stored.get(line_id)
            status = rec[1] if rec else "unknown"
            latency_ms = rec[2] if rec else None
            resolution = rec[3] if rec else None
            consecutive_failures = rec[4] if rec else 0
            manual_family = bool(rec[6]) if rec else False
            checked_at = rec[7] if rec else None
            error = rec[8] if rec else ""

            family_only = is_family_only_line(channel, url, manual_family)
            degraded = line_id in degraded_ids
            if family_only:
                family_only_lines += 1
                degraded = False
            if status == "ok":
                ok_lines += 1
            elif status == "failed":
                failed_lines += 1
            else:
                unknown_lines += 1
            if degraded:
                degraded_lines += 1
            if checked_at is not None:
                last_checked_at = (
                    checked_at
                    if last_checked_at is None
                    else max(last_checked_at, checked_at)
                )

            note = ""
            if family_only and status == "failed":
                note = FAMILY_UNREACHABLE_NOTE
            elif degraded:
                note = DEGRADED_NOTE

            lines_view.append(
                {
                    "lineId": line_id,
                    "url": url,
                    "originalPriority": orig_priority,
                    "effectivePriority": effective_map[line_id],
                    "status": status,
                    "latencyMs": latency_ms,
                    "resolution": resolution,
                    "consecutiveFailures": consecutive_failures,
                    "degraded": degraded,
                    "familyOnly": family_only,
                    "skipGlobalDisable": family_only,
                    "checkedAt": checked_at,
                    "error": error,
                    "note": note,
                    "probeSource": PROBE_SOURCE,
                }
            )
        channels_view.append(
            {
                "channelId": channel.id,
                "name": channel.name,
                "group": channel.group,
                "familyOnly": bool(channel.familyOnly or channel.skipGlobalDisable),
                "lines": lines_view,
            }
        )

    filtered_history = [item for item in history if item["lineId"] in active_line_ids]
    summary = {
        "probeSource": PROBE_SOURCE,
        "totalChannels": len(draft.channels),
        "totalLines": total_lines,
        "okLines": ok_lines,
        "failedLines": failed_lines,
        "unknownLines": unknown_lines,
        "degradedLines": degraded_lines,
        "familyOnlyLines": family_only_lines,
        "lastCheckedAt": last_checked_at,
    }
    return summary, channels_view, filtered_history


def health_summary(catalog) -> dict:
    """供管理后台家庭概览（如 #17）复用的播放源健康汇总查询函数。"""
    with catalog.transaction() as db:
        draft = catalog.read(db)
        summary, _, _ = _build_snapshot(db, draft)
        return summary


def _env_bool(name: str, default: bool = False) -> bool:
    val = os.getenv(name)
    if val is None:
        return default
    return val.strip().lower() in {"1", "true", "yes", "on"}


def _env_float(name: str, default: float) -> float:
    raw = os.getenv(name)
    if not raw:
        return default
    try:
        parsed = float(raw)
        return parsed if parsed > 0 else default
    except ValueError:
        return default


def _env_int(name: str, default: int, minimum: int = 1) -> int:
    raw = os.getenv(name)
    if not raw:
        return default
    try:
        parsed = int(raw)
        return parsed if parsed >= minimum else default
    except ValueError:
        return default


class HealthMonitor:
    def __init__(
        self,
        catalog,
        *,
        probe=None,
        interval: float | None = None,
        enabled: bool | None = None,
        degrade_threshold: int | None = None,
        history_limit: int = 200,
    ):
        self.catalog = catalog
        self.probe = probe or probe_url
        self.enabled = _env_bool("HEALTH_CHECK_ENABLED", False) if enabled is None else bool(enabled)
        self.interval = (
            _env_float("HEALTH_CHECK_INTERVAL", 3600.0)
            if interval is None
            else float(interval)
        )
        self.degrade_threshold = max(
            1,
            _env_int("HEALTH_DEGRADE_THRESHOLD", 2, minimum=1)
            if degrade_threshold is None
            else int(degrade_threshold),
        )
        self.history_limit = max(20, int(history_limit))
        self.lock = Lock()
        with catalog.transaction() as db:
            _ensure_tables(db)
        self.router = APIRouter(prefix="/health")
        self.router.get("")(self.status)
        self.router.post("/check")(self.check)
        self.router.put("/lines/{line_id}")(self.update_line)

    def summary(self) -> dict:
        return health_summary(self.catalog)

    def status(self) -> dict:
        with self.catalog.transaction() as db:
            _ensure_tables(db)
            draft = self.catalog.read(db)
            summary, channels_view, history = _build_snapshot(db, draft)
        return {
            "probeSource": PROBE_SOURCE,
            "probeNotice": PROBE_NOTICE,
            "degradeThreshold": self.degrade_threshold,
            "scheduledEnabled": self.enabled,
            "intervalSeconds": self.interval,
            "lastCheckedAt": summary["lastCheckedAt"],
            "summary": summary,
            "channels": channels_view,
            "history": history,
        }

    def update_line(self, line_id: str, body: LinePolicy) -> dict:
        with self.catalog.transaction() as db:
            _ensure_tables(db)
            draft = self.catalog.read(db)
            target = None
            for channel in draft.channels:
                for cid, url, _ in line_entries(channel):
                    if cid == line_id:
                        target = (channel, url)
                        break
                if target:
                    break
            if not target:
                raise HTTPException(404, "找不到指定的播放线路")
            channel, url = target
            existing = db.execute(
                "SELECT consecutive_failures, status FROM health_lines WHERE line_id=?",
                (line_id,),
            ).fetchone()
            family_only = is_family_only_line(channel, url, body.familyOnly)
            if existing:
                failures, status = existing
                degraded = (
                    0
                    if family_only
                    else int(status == "failed" and failures >= self.degrade_threshold)
                )
                db.execute(
                    "UPDATE health_lines SET family_only=?, degraded=? WHERE line_id=?",
                    (int(body.familyOnly), degraded, line_id),
                )
            else:
                db.execute(
                    """INSERT INTO health_lines(line_id, channel_id, url, family_only, degraded)
                       VALUES (?, ?, ?, ?, 0)""",
                    (line_id, channel.id, url, int(body.familyOnly)),
                )
        return self.status()

    def _run_probe(self, url: str) -> ProbeResult:
        try:
            return _normalize_probe_result(self.probe(url))
        except TimeoutError:
            return ProbeResult(ok=False, error="探测超时")
        except (OSError, httpx.HTTPError):
            return ProbeResult(ok=False, error="连接失败")
        except Exception as exc:
            return ProbeResult(ok=False, error=sanitize_error(str(exc)) or "探测异常")

    def check(self, body: CheckRequest | None = Body(default=None)) -> dict:
        if not self.lock.acquire(blocking=False):
            raise HTTPException(409, "播放源健康检测进行中")
        try:
            # 1. 短事务读取待检测目标，不在网络探测期间持有数据库锁。
            with self.catalog.transaction() as db:
                _ensure_tables(db)
                draft = self.catalog.read(db)
                manual_flags = {
                    line_id: bool(flag)
                    for line_id, flag in db.execute(
                        "SELECT line_id, family_only FROM health_lines"
                    )
                }
            target_channel_id = body.channelId if body else None
            targets = []
            for channel in draft.channels:
                if target_channel_id and channel.id != target_channel_id:
                    continue
                for line_id, url, _ in line_entries(channel):
                    targets.append(
                        (
                            channel,
                            line_id,
                            url,
                            manual_flags.get(line_id, False),
                        )
                    )
            if target_channel_id and not targets:
                raise HTTPException(404, "找不到指定的频道")

            # 2. 逐条独立探测，单线路超时或异常不影响其他线路。
            outcomes = []
            for channel, line_id, url, manual_flag in targets:
                result = self._run_probe(url)
                checked_at = int(time.time())
                outcomes.append((channel, line_id, url, manual_flag, result, checked_at))

            # 3. 写回最新状态与历史记录。
            with self.catalog.transaction() as db:
                _ensure_tables(db)
                current_draft = self.catalog.read(db)
                current_channels = {c.id: c for c in current_draft.channels}
                for channel, line_id, url, manual_flag, result, checked_at in outcomes:
                    latest_channel = current_channels.get(channel.id, channel)
                    row = db.execute(
                        "SELECT consecutive_failures, family_only FROM health_lines WHERE line_id=?",
                        (line_id,),
                    ).fetchone()
                    prev_failures = row[0] if row else 0
                    stored_manual = bool(row[1]) if row else manual_flag
                    family_only = is_family_only_line(latest_channel, url, stored_manual)
                    if result.ok:
                        status = "ok"
                        failures = 0
                        degraded = 0
                        error = ""
                    else:
                        status = "failed"
                        failures = prev_failures + 1
                        degraded = (
                            0
                            if family_only
                            else int(failures >= self.degrade_threshold)
                        )
                        error = sanitize_error(result.error or "探测失败")

                    db.execute(
                        """INSERT INTO health_lines(
                               line_id, channel_id, url, status, latency_ms, resolution,
                               consecutive_failures, degraded, family_only, checked_at, error
                           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                           ON CONFLICT(line_id) DO UPDATE SET
                               channel_id=excluded.channel_id,
                               url=excluded.url,
                               status=excluded.status,
                               latency_ms=excluded.latency_ms,
                               resolution=excluded.resolution,
                               consecutive_failures=excluded.consecutive_failures,
                               degraded=excluded.degraded,
                               checked_at=excluded.checked_at,
                               error=excluded.error""",
                        (
                            line_id,
                            channel.id,
                            url,
                            status,
                            result.latency_ms,
                            result.resolution,
                            failures,
                            degraded,
                            int(stored_manual),
                            checked_at,
                            error,
                        ),
                    )
                    db.execute(
                        """INSERT INTO health_history(
                               line_id, channel_id, status, latency_ms, resolution,
                               error, checked_at, probe_source
                           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                        (
                            line_id,
                            channel.id,
                            status,
                            result.latency_ms,
                            result.resolution,
                            error,
                            checked_at,
                            PROBE_SOURCE,
                        ),
                    )
                db.execute(
                    """DELETE FROM health_history
                       WHERE id NOT IN (
                           SELECT id FROM health_history ORDER BY id DESC LIMIT ?
                       )""",
                    (self.history_limit,),
                )
            return self.status()
        finally:
            self.lock.release()

    @asynccontextmanager
    async def lifespan(self, app):
        if not self.enabled or self.interval <= 0:
            yield
            return

        async def schedule():
            while True:
                await asyncio.sleep(self.interval)
                try:
                    await asyncio.to_thread(self.check, None)
                except (HTTPException, sqlite3.Error):
                    continue

        task = asyncio.create_task(schedule())
        try:
            yield
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)
