import hashlib
import json
import re
import sqlite3
import time
from contextlib import closing, contextmanager
from uuid import UUID, uuid4

from fastapi import Depends, HTTPException
from fastapi.responses import JSONResponse
from fastapi.security import HTTPBearer
from pydantic import BaseModel, Field


class Registration(BaseModel):
    installationId: UUID


class Policy(BaseModel):
    limit: int | None = Field(ge=0, le=1000000, strict=True)
    graceDays: int = Field(ge=1, le=3650, strict=True)


class Access(BaseModel):
    enabled: bool = Field(strict=True)


def denied(code, message):
    return JSONResponse(
        {"code": code, "message": message, "retryable": False}, status_code=403
    )


def credential(auth=Depends(HTTPBearer(auto_error=False))):
    if not auth or not re.fullmatch(r"[A-Za-z0-9_-]{43}", auth.credentials):
        raise HTTPException(401, "设备凭据无效")
    return hashlib.sha256(auth.credentials.encode()).digest()


def verify_device(directory, digest):
    """校验设备凭据对应的已登记启用设备，返回匿名设备编号或 403 响应。"""
    db_path = directory / "devices.db"
    if not db_path.exists():
        raise HTTPException(401, "设备凭据无效")
    with closing(sqlite3.connect(db_path)) as db:
        db.row_factory = sqlite3.Row
        row = db.execute(
            "SELECT deviceId, enabled FROM devices WHERE digest=?", (digest,)
        ).fetchone()
    if not row:
        raise HTTPException(401, "设备凭据无效")
    if not row["enabled"]:
        return denied("DEVICE_DISABLED", "设备已禁用，请联系维护者")
    return row["deviceId"]


def mount_devices(app, admin, directory):
    @contextmanager
    def transaction():
        with closing(sqlite3.connect(directory / "devices.db")) as db, db:
            db.row_factory = sqlite3.Row
            db.execute("BEGIN IMMEDIATE")
            yield db

    with transaction() as db:
        db.execute("""CREATE TABLE IF NOT EXISTS devices (
            deviceId TEXT PRIMARY KEY, installation TEXT UNIQUE,
            digest BLOB UNIQUE, enabled INTEGER DEFAULT 1)""")

        db.execute(
            "CREATE TABLE IF NOT EXISTS policy (id INTEGER PRIMARY KEY, capacity INTEGER, days INTEGER)"
        )
        db.execute("INSERT OR IGNORE INTO policy VALUES (1,NULL,30)")

    def policy(db):
        return db.execute("SELECT * FROM policy WHERE id=1").fetchone()

    @admin.get("/devices")
    def overview():
        with transaction() as db:
            settings = policy(db)
            return {
                "limit": settings["capacity"],
                "graceDays": settings["days"],
                "devices": [
                    {"deviceId": row[0], "enabled": bool(row[1])}
                    for row in db.execute(
                        "SELECT deviceId,enabled FROM devices ORDER BY rowid"
                    )
                ],
            }

    @admin.put("/devices")
    def update(body: Policy):
        with transaction() as db:
            db.execute(
                "UPDATE policy SET capacity=?, days=?", (body.limit, body.graceDays)
            )
            return body

    @admin.put("/devices/{device_id}")
    def toggle(device_id: UUID, body: Access):
        with transaction() as db:
            if not db.execute(
                "UPDATE devices SET enabled=? WHERE deviceId=?",
                (body.enabled, str(device_id)),
            ).rowcount:
                raise HTTPException(404, "找不到设备")
            return body

    def grant(db, digest):
        row = db.execute("SELECT * FROM devices WHERE digest=?", (digest,)).fetchone()
        if not row:
            raise HTTPException(401, "设备凭据无效")
        if not row["enabled"]:
            return denied("DEVICE_DISABLED", "设备已禁用，请联系维护者")
        days = policy(db)["days"]
        now = int(time.time() * 1000)
        return {
            "deviceId": row["deviceId"],
            "graceDays": days,
            "expiresAt": now + days * 86400000,
        }

    @app.post("/v1/devices")
    def register(body: Registration, digest=Depends(credential)):
        installation = str(body.installationId)
        with transaction() as db:
            existing = db.execute(
                "SELECT 1 FROM devices WHERE installation=?", (installation,)
            ).fetchone()
            capacity = policy(db)["capacity"]
            if (
                not existing
                and capacity is not None
                and db.execute("SELECT count(*) FROM devices").fetchone()[0] >= capacity
            ):
                return denied("DEVICE_LIMIT", "设备数量已达上限，请联系维护者")
            db.execute(
                "INSERT OR IGNORE INTO devices(deviceId,installation,digest) VALUES(?,?,?)",
                (str(uuid4()), installation, digest),
            )
            if not db.execute(
                "SELECT 1 FROM devices WHERE installation=? AND digest=?",
                (installation, digest),
            ).fetchone():
                raise HTTPException(401, "设备凭据无效")
            return grant(db, digest)

    @app.get("/v1/config")
    def config(digest=Depends(credential)):
        with transaction() as db:
            result = grant(db, digest)
            if isinstance(result, JSONResponse):
                return result
            path = directory / "public/config.json"
            result["config"] = json.loads(path.read_text()) if path.exists() else {}
            return result
