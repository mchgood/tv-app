import os
import re
import sqlite3
import time
from contextlib import closing, contextmanager

from fastapi import Depends, HTTPException, Query
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field

from devices import credential, verify_device

DEFAULT_MAX_EVENTS = 2000
DEFAULT_QUERY_LIMIT = 50
MAX_QUERY_LIMIT = 200

# 二次脱敏正则：剥离播放地址、查询参数、认证头及凭据/口令片段，防止任何敏感信息落盘或回传。
_URL_RE = re.compile(
    r"(?i)\b(?:https?|rtsp|rtmp|udp|rtp|mms|file)://[^\s\"'<>)\]}]+"
)
_AUTH_HEADER_RE = re.compile(
    r"(?i)\b(?:authorization\s*[:=]\s*)?(?:bearer|basic)\s+[A-Za-z0-9._~+/=-]+"
)
_USERINFO_RE = re.compile(
    r"(?i)\b[^\s:@/\"']+?:[^\s@/\"']+?@[^\s/\"']+"
)
_SENSITIVE_KV_RE = re.compile(
    r"(?i)(?:[?&]|\b)(?:token|access_token|refresh_token|auth|authorization|key|api_key|apikey|secret|password|passwd|pwd|pin|cookie|session|sig|signature|ticket|credential)\s*[:=]\s*[^\s&\"'<>)\]},;]+"
)
_QUERY_RE = re.compile(
    r"\?[A-Za-z0-9_.-]+=[^\s\"'<>)\]}]+"
)
_CONTROL_RE = re.compile(r"[\x00-\x1f\x7f]+")
_SPACE_RE = re.compile(r"\s+")


def sanitize_text(value: str | None, max_length: int) -> str | None:
    """对上报文本字段执行二次脱敏与长度收敛。"""
    if value is None:
        return None
    cleaned = _CONTROL_RE.sub(" ", value)
    cleaned = _URL_RE.sub("[REDACTED]", cleaned)
    cleaned = _AUTH_HEADER_RE.sub("[REDACTED]", cleaned)
    cleaned = _USERINFO_RE.sub("[REDACTED]", cleaned)
    cleaned = _SENSITIVE_KV_RE.sub("[REDACTED]", cleaned)
    cleaned = _QUERY_RE.sub("[REDACTED]", cleaned)
    cleaned = _SPACE_RE.sub(" ", cleaned).strip()
    if not cleaned:
        return None
    return cleaned[:max_length]


class DiagnosticReport(BaseModel):
    """严格白名单诊断上报体，禁止任何额外字段（如观看历史、搜索记录、播放地址或凭据）。"""

    model_config = ConfigDict(extra="forbid")

    deviceId: str | None = Field(default=None, max_length=64)
    deviceModel: str = Field(min_length=1, max_length=256)
    androidVersion: str = Field(min_length=1, max_length=128)
    appVersion: str = Field(min_length=1, max_length=128)
    configRevision: int | None = Field(default=None, ge=0, le=1_000_000_000, strict=True)
    configRefreshedAtMs: int | None = Field(default=None, ge=0, strict=True)
    failureReason: str = Field(min_length=1, max_length=128)
    lineId: str | None = Field(default=None, max_length=256)
    decoderError: str | None = Field(default=None, max_length=512)
    firstFrameMs: int | None = Field(default=None, ge=0, le=3_600_000, strict=True)
    stallCount: int = Field(default=0, ge=0, le=100_000, strict=True)
    occurredAtMs: int | None = Field(default=None, ge=0, strict=True)


def _resolve_max_events(max_events: int | None) -> int:
    if max_events is not None:
        return max(1, max_events)
    raw = os.environ.get("HOMETV_DIAGNOSTICS_MAX_EVENTS")
    if raw and raw.isdigit() and int(raw) >= 1:
        return int(raw)
    return DEFAULT_MAX_EVENTS


def mount_diagnostics(app, admin, directory, max_events: int | None = None):
    """挂载远程故障诊断接口（设备上报与管理员按匿名设备筛选查询）。"""
    retention_limit = _resolve_max_events(max_events)

    @contextmanager
    def transaction():
        with closing(sqlite3.connect(directory / "diagnostics.db")) as db, db:
            db.row_factory = sqlite3.Row
            db.execute("BEGIN IMMEDIATE")
            yield db

    with transaction() as db:
        db.execute(
            """CREATE TABLE IF NOT EXISTS diagnostic_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                deviceId TEXT NOT NULL,
                deviceModel TEXT NOT NULL,
                androidVersion TEXT NOT NULL,
                appVersion TEXT NOT NULL,
                configRevision INTEGER,
                configRefreshedAtMs INTEGER,
                failureReason TEXT NOT NULL,
                lineId TEXT,
                decoderError TEXT,
                firstFrameMs INTEGER,
                stallCount INTEGER NOT NULL DEFAULT 0,
                occurredAtMs INTEGER NOT NULL,
                receivedAtMs INTEGER NOT NULL
            )"""
        )
        db.execute(
            """CREATE INDEX IF NOT EXISTS idx_diag_device_time
               ON diagnostic_events (deviceId, occurredAtMs DESC, id DESC)"""
        )
        db.execute(
            """CREATE INDEX IF NOT EXISTS idx_diag_time
               ON diagnostic_events (occurredAtMs DESC, id DESC)"""
        )

    @app.post("/v1/diagnostics", status_code=202)
    def submit_diagnostic(body: DiagnosticReport, digest=Depends(credential)):
        verified = verify_device(directory, digest)
        if isinstance(verified, JSONResponse):
            return verified
        device_id = verified

        if body.deviceId is not None and body.deviceId.strip() != device_id:
            raise HTTPException(403, "设备编号与凭据不匹配")

        device_model = sanitize_text(body.deviceModel, 128)
        android_version = sanitize_text(body.androidVersion, 64)
        app_version = sanitize_text(body.appVersion, 64)
        failure_reason = sanitize_text(body.failureReason, 64)
        if not all((device_model, android_version, app_version, failure_reason)):
            raise HTTPException(422, "诊断字段不符合白名单规范")

        line_id = sanitize_text(body.lineId, 64)
        decoder_error = sanitize_text(body.decoderError, 128)
        now_ms = int(time.time() * 1000)
        occurred_at_ms = body.occurredAtMs if body.occurredAtMs is not None else now_ms

        with transaction() as db:
            db.execute(
                """INSERT INTO diagnostic_events (
                    deviceId, deviceModel, androidVersion, appVersion,
                    configRevision, configRefreshedAtMs, failureReason,
                    lineId, decoderError, firstFrameMs, stallCount,
                    occurredAtMs, receivedAtMs
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    device_id,
                    device_model,
                    android_version,
                    app_version,
                    body.configRevision,
                    body.configRefreshedAtMs,
                    failure_reason,
                    line_id,
                    decoder_error,
                    body.firstFrameMs,
                    body.stallCount,
                    occurred_at_ms,
                    now_ms,
                ),
            )
            db.execute(
                """DELETE FROM diagnostic_events
                   WHERE id NOT IN (
                       SELECT id FROM diagnostic_events
                       ORDER BY id DESC
                       LIMIT ?
                   )""",
                (retention_limit,),
            )

        return {"accepted": True, "deviceId": device_id}

    @admin.get("/diagnostics")
    def list_diagnostics(
        deviceId: str | None = Query(default=None, max_length=64),
        limit: int = Query(default=DEFAULT_QUERY_LIMIT, ge=1, le=MAX_QUERY_LIMIT),
    ):
        target_device = deviceId.strip() if deviceId else None
        with transaction() as db:
            if target_device:
                rows = db.execute(
                    """SELECT id, deviceId, deviceModel, androidVersion, appVersion,
                              configRevision, configRefreshedAtMs, failureReason,
                              lineId, decoderError, firstFrameMs, stallCount,
                              occurredAtMs, receivedAtMs
                       FROM diagnostic_events
                       WHERE deviceId = ?
                       ORDER BY occurredAtMs DESC, id DESC
                       LIMIT ?""",
                    (target_device, limit),
                ).fetchall()
            else:
                rows = db.execute(
                    """SELECT id, deviceId, deviceModel, androidVersion, appVersion,
                              configRevision, configRefreshedAtMs, failureReason,
                              lineId, decoderError, firstFrameMs, stallCount,
                              occurredAtMs, receivedAtMs
                       FROM diagnostic_events
                       ORDER BY occurredAtMs DESC, id DESC
                       LIMIT ?""",
                    (limit,),
                ).fetchall()

        return {
            "events": [dict(row) for row in rows],
            "limit": limit,
            "maxStored": retention_limit,
        }
