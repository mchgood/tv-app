import copy
import hashlib
import secrets
import time
import json
import re
import sqlite3
from urllib.parse import urlsplit
from uuid import UUID, uuid4

from fastapi import HTTPException
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

ALLOWED_STREAM_SCHEMES = {"http", "https", "rtsp", "udp", "rtp"}
DEFAULT_FEATURES = {
    "elder": False,
    "favoritesOnly": False,
    "movies": True,
    "series": True,
    "search": True,
}
DEFAULT_FAMILY = {
    "blockedChannels": [],
    "blockedCategories": [],
    "blockedKeywords": [],
    "pinRequired": False,
}


class GroupInput(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)


def _validate_stream_url(value: str) -> str:
    if not value or any(ch.isspace() or ord(ch) < 32 for ch in value):
        raise ValueError("播放地址不能包含空白或控制字符")
    parsed = urlsplit(value)
    if parsed.scheme.lower() not in ALLOWED_STREAM_SCHEMES or not parsed.netloc:
        raise ValueError("仅支持合法的 HTTP/HTTPS/RTSP/UDP/RTP 播放地址")
    return value


def _validate_logo_url(value: str | None) -> str | None:
    if value is None:
        return None
    if not value or any(ch.isspace() or ord(ch) < 32 for ch in value):
        raise ValueError("台标地址不能包含空白或控制字符")
    if "://" in value:
        parsed = urlsplit(value)
        if parsed.scheme.lower() not in {"http", "https"} or not parsed.netloc:
            raise ValueError("台标仅支持 HTTP/HTTPS 或相对路径")
    return value


class GroupChannel(GroupInput):
    id: str = Field(min_length=1, max_length=64, pattern=r"^[A-Za-z0-9._-]+$")
    name: str = Field(min_length=1, max_length=64)
    url: str = Field(min_length=1, max_length=2048)
    group: str = Field(default="直播", min_length=1, max_length=64)
    number: int | None = Field(default=None, ge=1, le=9999)
    logo: str | None = Field(default=None, max_length=2048)
    backups: list[str] = Field(default_factory=list, max_length=20)
    headers: dict[str, str] = Field(default_factory=dict)

    @field_validator("url")
    @classmethod
    def check_url(cls, value: str) -> str:
        return _validate_stream_url(value)

    @field_validator("logo")
    @classmethod
    def check_logo(cls, value: str | None) -> str | None:
        return _validate_logo_url(value)

    @field_validator("backups")
    @classmethod
    def check_backups(cls, value: list[str]) -> list[str]:
        return [_validate_stream_url(item) for item in value]

    @field_validator("headers")
    @classmethod
    def check_headers(cls, value: dict[str, str]) -> dict[str, str]:
        if len(value) > 16:
            raise ValueError("请求头数量过多")
        for key, item in value.items():
            if not key or any(ch in "\r\n" for ch in key + item):
                raise ValueError("请求头格式无效")
        return value

    @model_validator(mode="after")
    def check_unique_lines(self):
        lines = [self.url, *self.backups]
        if len(set(lines)) != len(lines):
            raise ValueError("频道线路不能重复")
        return self


class FeatureOverrides(GroupInput):
    elder: bool | None = None
    favoritesOnly: bool | None = None
    movies: bool | None = None
    series: bool | None = None
    search: bool | None = None


class FamilyOverrides(GroupInput):
    blockedChannels: list[str] | None = Field(default=None, max_length=500)
    blockedCategories: list[str] | None = Field(default=None, max_length=200)
    blockedKeywords: list[str] | None = Field(default=None, max_length=200)
    pinRequired: bool | None = None
    newPin: str | None = Field(default=None, pattern=r"^[0-9]{4,8}$", exclude=True, repr=False)

    @field_validator("blockedChannels", "blockedCategories", "blockedKeywords")
    @classmethod
    def validate_terms(cls, terms):
        if terms and any(not term or len(term) > 128 for term in terms):
            raise ValueError("限制项不能为空或超过 128 字")
        return terms


class GroupOverrides(GroupInput):
    defaultChannelId: str | None = Field(default=None, min_length=1, max_length=64)
    channels: list[GroupChannel] | None = Field(
        default=None, min_length=1, max_length=9999
    )
    features: FeatureOverrides | None = None
    family: FamilyOverrides | None = None

    @model_validator(mode="after")
    def check_channels(self):
        if self.channels is None:
            return self
        ids = [c.id for c in self.channels]
        if len(set(ids)) != len(ids):
            raise ValueError("分组频道编号不能重复")
        numbers = [c.number for c in self.channels if c.number is not None]
        if len(set(numbers)) != len(numbers):
            raise ValueError("分组频道号不能重复")
        if self.defaultChannelId is not None and self.defaultChannelId not in ids:
            raise ValueError("默认频道必须存在于分组覆盖频道列表中")
        return self


class PinInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    currentPin: str | None = Field(default=None, pattern=r"^[0-9]{4,8}$", repr=False)


def pin_digest(pin, salt):
    return hashlib.pbkdf2_hmac("sha256", pin.encode(), salt, 600000).hex()


def require_pin(db, group_id, pin):
    if not group_id:
        return
    row = db.execute("SELECT overrides FROM groups WHERE groupId=?", (group_id,)).fetchone()
    if not row:
        raise HTTPException(404, "找不到设备分组")
    family = json.loads(row[0]).get("family", {})
    if not family.get("pinRequired"):
        return
    now = int(time.time())
    attempts = db.execute("SELECT count(*) FROM pin_failures WHERE groupId=? AND at>?", (group_id, now-300)).fetchone()[0]
    if attempts >= 5:
        raise HTTPException(429, "请五分钟后再试")
    salt, _, expected = family.get("pinHash", "").partition(":")
    if not pin or not re.fullmatch('[0-9a-f]{32}', salt) or not secrets.compare_digest(pin_digest(pin, bytes.fromhex(salt)), expected):
        # 校验位于任何业务写入之前，单独提交失败计数。
        db.execute("DELETE FROM pin_failures WHERE at<=?", (now-300,))
        db.execute("INSERT INTO pin_failures VALUES (?,?)", (group_id, now))
        db.commit()
        raise HTTPException(403, "家庭 PIN 校验失败")
    db.execute("DELETE FROM pin_failures WHERE groupId=?", (group_id,))


class GroupPayload(GroupInput):
    currentPin: str | None = Field(default=None, pattern=r"^[0-9]{4,8}$", repr=False)
    name: str = Field(min_length=1, max_length=64)
    overrides: GroupOverrides = Field(default_factory=GroupOverrides)


def ensure_groups_schema(db: sqlite3.Connection) -> None:
    db.execute("CREATE TABLE IF NOT EXISTS pin_failures(groupId TEXT, at INTEGER)")
    """初始化设备分组表，并为旧版 devices 表平滑补齐 groupId 列。"""
    db.execute(
        """CREATE TABLE IF NOT EXISTS groups (
            groupId TEXT PRIMARY KEY,
            name TEXT NOT NULL UNIQUE,
            overrides TEXT NOT NULL DEFAULT '{}'
        )"""
    )
    columns = {row[1] for row in db.execute("PRAGMA table_info(devices)")}
    if "groupId" not in columns:
        db.execute("ALTER TABLE devices ADD COLUMN groupId TEXT")


def _clean_stored_overrides(
    overrides: GroupOverrides, previous_raw: dict | None = None
) -> dict:
    data: dict = {}
    if overrides.defaultChannelId is not None:
        data["defaultChannelId"] = overrides.defaultChannelId
    if overrides.channels is not None:
        data["channels"] = [
            ch.model_dump(exclude_defaults=True) for ch in overrides.channels
        ]
        # 显式保留必填字段 id/name/url，便于后续反序列化
        for raw, ch in zip(data["channels"], overrides.channels):
            raw["id"] = ch.id
            raw["name"] = ch.name
            raw["url"] = ch.url
            if ch.group != "直播":
                raw["group"] = ch.group
    if overrides.features is not None:
        features = overrides.features.model_dump(exclude_none=True)
        if features:
            data["features"] = features
    old = (previous_raw or {}).get("family", {})
    if overrides.family is None:
        if old:
            data["family"] = old
    else:
        family = {**old, **overrides.family.model_dump(exclude_none=True)}
        if overrides.family.newPin:
            salt = secrets.token_bytes(16)
            family["pinHash"] = salt.hex() + ":" + pin_digest(overrides.family.newPin, salt)
            family["pinRequired"] = True
        elif not family.get("pinRequired"):
            family.pop("pinHash", None)
        elif not family.get("pinHash"):
            raise HTTPException(422, "请先设置家庭 PIN")
        if family:
            data["family"] = family
    return data


def _sanitize_admin_overrides(raw_overrides: dict) -> dict:
    """管理端展示分组覆盖时隐藏 pinHash 原文，仅以 hasPin 标识是否已设置。"""
    cleaned = copy.deepcopy(raw_overrides)
    family = cleaned.get("family")
    if isinstance(family, dict) and "pinHash" in family:
        has_pin = bool(family.pop("pinHash"))
        family["hasPin"] = has_pin
    return cleaned


def _arrange_group_channels(raw_channels: list[dict]) -> list[dict]:
    channels = [GroupChannel.model_validate(item) for item in raw_channels]
    reserved = {c.number for c in channels if c.number is not None}
    free = (i for i in range(1, 10000) if i not in reserved)
    result = []
    for c in channels:
        primary_line: dict = {"id": c.id + "-1", "url": c.url, "priority": 1}
        if c.headers:
            primary_line["headers"] = dict(c.headers)
        lines = [primary_line]
        for pos, url in enumerate(c.backups, 2):
            key = hashlib.sha256(url.encode()).hexdigest()[:16]
            backup_line: dict = {"id": c.id + "-" + key, "url": url, "priority": pos}
            if c.headers:
                backup_line["headers"] = dict(c.headers)
            lines.append(backup_line)
        item: dict = {
            "id": c.id,
            "name": c.name,
            "number": c.number or next(free),
            "group": c.group,
            "lines": lines,
        }
        if c.logo:
            item["logo"] = c.logo
        result.append(item)
    return result


def validate_overrides_against_global(
    overrides: GroupOverrides, global_config: dict | None
) -> None:
    """校验分组默认频道必须存在于最终有效频道列表中。"""
    if overrides.channels is not None:
        effective_ids = {c.id for c in overrides.channels}
        if overrides.defaultChannelId is None:
            global_default = (global_config or {}).get("defaultChannelId")
            if global_default not in effective_ids:
                raise HTTPException(
                    422, "覆盖频道列表后须指定存在于新列表中的默认频道"
                )
        return

    if overrides.defaultChannelId is not None:
        global_channels = (global_config or {}).get("channels") or []
        global_ids = {c.get("id") for c in global_channels if isinstance(c, dict)}
        if overrides.defaultChannelId not in global_ids:
            raise HTTPException(422, "默认频道必须存在于最终有效频道列表中")


def merge_group_config(global_config: dict, raw_overrides: dict | None) -> dict:
    """实时合并全局已发布配置与分组覆盖配置，绝不修改公开静态文件。"""
    merged = copy.deepcopy(global_config) if global_config else {}
    if not raw_overrides:
        return merged

    if not merged:
        # 全局尚未发布时，仅当分组本身提供了完整频道表和默认频道才构造独立有效配置
        if not raw_overrides.get("channels") or not raw_overrides.get(
            "defaultChannelId"
        ):
            return {}
        merged = {"schemaVersion": 1, "revision": 1}

    global_default = merged.get("defaultChannelId")

    if raw_overrides.get("channels"):
        arranged = _arrange_group_channels(raw_overrides["channels"])
        merged["channels"] = arranged
        valid_ids = {c["id"] for c in arranged}
        if isinstance(merged.get("guide"), list):
            filtered_guide = [
                row for row in merged["guide"] if row.get("channelId") in valid_ids
            ]
            if filtered_guide:
                merged["guide"] = filtered_guide
            else:
                merged.pop("guide", None)

    if raw_overrides.get("defaultChannelId"):
        merged["defaultChannelId"] = raw_overrides["defaultChannelId"]

    # 安全兜底：确保下发给电视的 defaultChannelId 一定存在于最终频道列表中
    final_channels = merged.get("channels") or []
    final_ids = [c["id"] for c in final_channels if isinstance(c, dict) and c.get("id")]
    if final_ids and merged.get("defaultChannelId") not in final_ids:
        merged["defaultChannelId"] = (
            global_default if global_default in final_ids else final_ids[0]
        )

    feature_overrides = raw_overrides.get("features")
    if isinstance(feature_overrides, dict) and feature_overrides:
        base_features = dict(DEFAULT_FEATURES)
        if isinstance(merged.get("features"), dict):
            base_features.update(merged["features"])
        for key, value in feature_overrides.items():
            if key in DEFAULT_FEATURES and value is not None:
                base_features[key] = value
        merged["features"] = base_features

    family_overrides = raw_overrides.get("family")
    if isinstance(family_overrides, dict) and family_overrides:
        base_family = copy.deepcopy(DEFAULT_FAMILY)
        if isinstance(merged.get("family"), dict):
            for key in DEFAULT_FAMILY:
                if key in merged["family"]:
                    base_family[key] = copy.deepcopy(merged["family"][key])
        for key in DEFAULT_FAMILY:
            if key in family_overrides and family_overrides[key] is not None:
                base_family[key] = copy.deepcopy(family_overrides[key])
        # pinHash 绝不随设备配置或公开配置下发
        merged["family"] = base_family

    return merged


def mount_groups(admin, transaction, read_global_config):
    def serialize_group(row, device_count: int) -> dict:
        raw = json.loads(row["overrides"]) if row["overrides"] else {}
        return {
            "groupId": row["groupId"],
            "name": row["name"],
            "overrides": _sanitize_admin_overrides(raw),
            "deviceCount": device_count,
        }

    @admin.get("/groups")
    def list_groups():
        with transaction() as db:
            counts = {
                row["groupId"]: row["cnt"]
                for row in db.execute(
                    "SELECT groupId, count(*) AS cnt FROM devices WHERE groupId IS NOT NULL GROUP BY groupId"
                )
            }
            rows = db.execute(
                "SELECT groupId, name, overrides FROM groups ORDER BY rowid"
            ).fetchall()
            return {
                "groups": [
                    serialize_group(row, counts.get(row["groupId"], 0)) for row in rows
                ]
            }

    @admin.post("/groups", status_code=201)
    def create_group(body: GroupPayload):
        validate_overrides_against_global(body.overrides, read_global_config())
        stored = _clean_stored_overrides(body.overrides)
        group_id = str(uuid4())
        with transaction() as db:
            try:
                db.execute(
                    "INSERT INTO groups(groupId, name, overrides) VALUES(?,?,?)",
                    (group_id, body.name, json.dumps(stored, ensure_ascii=False)),
                )
            except sqlite3.IntegrityError:
                raise HTTPException(409, "分组名称已存在")
            row = db.execute(
                "SELECT groupId, name, overrides FROM groups WHERE groupId=?",
                (group_id,),
            ).fetchone()
            return serialize_group(row, 0)

    @admin.put("/groups/{group_id}")
    def update_group(group_id: UUID, body: GroupPayload):
        validate_overrides_against_global(body.overrides, read_global_config())
        target_id = str(group_id)
        with transaction() as db:
            existing = db.execute(
                "SELECT groupId, name, overrides FROM groups WHERE groupId=?",
                (target_id,),
            ).fetchone()
            if not existing:
                raise HTTPException(404, "找不到设备分组")
            previous_raw = (
                json.loads(existing["overrides"]) if existing["overrides"] else {}
            )
            require_pin(db, target_id, body.currentPin)
            stored = _clean_stored_overrides(body.overrides, previous_raw)
            try:
                db.execute(
                    "UPDATE groups SET name=?, overrides=? WHERE groupId=?",
                    (body.name, json.dumps(stored, ensure_ascii=False), target_id),
                )
            except sqlite3.IntegrityError:
                raise HTTPException(409, "分组名称已存在")
            count = db.execute(
                "SELECT count(*) FROM devices WHERE groupId=?", (target_id,)
            ).fetchone()[0]
            row = db.execute(
                "SELECT groupId, name, overrides FROM groups WHERE groupId=?",
                (target_id,),
            ).fetchone()
            return serialize_group(row, count)

    @admin.delete("/groups/{group_id}", status_code=204)
    def delete_group(group_id: UUID, body: PinInput | None = None):
        target_id = str(group_id)
        with transaction() as db:
            exists = db.execute(
                "SELECT 1 FROM groups WHERE groupId=?", (target_id,)
            ).fetchone()
            if not exists:
                raise HTTPException(404, "找不到设备分组")
            require_pin(db, target_id, body.currentPin if body else None)
            # 删除分组时，组内设备自动回到全局默认组
            db.execute("UPDATE devices SET groupId=NULL WHERE groupId=?", (target_id,))
            db.execute("DELETE FROM groups WHERE groupId=?", (target_id,))
