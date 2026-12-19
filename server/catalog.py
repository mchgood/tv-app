import json
import hashlib
import os
import re
import sqlite3
from contextlib import closing, contextmanager
from pathlib import Path
from tempfile import NamedTemporaryFile
from typing import Literal

from fastapi import HTTPException
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)


class Channel(Input):
    id: str = Field(pattern=r"^[a-f0-9]{32}$")
    name: str = Field(min_length=1, max_length=64)
    url: str
    public: Literal[True]
    group: str = Field(default="直播", min_length=1, max_length=64)
    number: int | None = Field(default=None, ge=1, le=9999)
    logo: str | None = None
    backups: list[str] = Field(default_factory=list, max_length=20)
    familyOnly: bool = False
    skipGlobalDisable: bool = False
    familyOnlyUrls: list[str] = Field(default_factory=list, max_length=21)

    @model_validator(mode="after")
    def validate_assets(self):
        for url in self.backups + ([self.logo] if self.logo else []):
            self.public_url(url)
        all_urls = [self.url, *self.backups]
        if len(set(all_urls)) != len(all_urls):
            raise ValueError("线路不能重复")
        if any(url not in all_urls for url in self.familyOnlyUrls) or len(
            set(self.familyOnlyUrls)
        ) != len(self.familyOnlyUrls):
            raise ValueError("家庭专属线路必须属于当前频道且不能重复")
        return self

    @field_validator("url")
    @classmethod
    def public_url(cls, value):
        match = re.fullmatch(
            r"(https?://[a-z0-9.-]+(?::[0-9]{1,5})?)(/[a-zA-Z0-9._~/-]+)", value
        )
        if not match or any(part in (".", "..") for part in match[2].split("/")):
            raise ValueError("只接受已批准的公开地址")
        return value


class Programme(Input):
    channelId: str
    title: str = Field(min_length=1, max_length=96)
    start: int = Field(ge=0, le=253402300799)
    end: int = Field(ge=1, le=253402300799)
    replayUrl: str | None = None


class Playback(Input):
    firstFrameMs: int = Field(ge=1000, le=60000)
    stallMs: int = Field(ge=1000, le=60000)
    retryMs: int = Field(ge=3000, le=300000)


class Draft(Input):
    playback: Playback | None = None
    guide: list[Programme] = Field(default_factory=list, max_length=5000)
    version: int = Field(ge=0)
    defaultChannelId: str | None
    channels: list[Channel]

    @model_validator(mode="after")
    def valid(self):
        numbers = [c.number for c in self.channels if c.number is not None]
        if len(set(numbers)) != len(numbers) or len(self.channels) > 9999:
            raise ValueError("频道号无效或重复")
        ids = {c.id for c in self.channels}
        if len(ids) != len(self.channels) or (
            self.defaultChannelId not in ids
            if ids
            else self.defaultChannelId is not None
        ):
            raise ValueError("请检查默认频道和频道编号")
        ends = {}
        for row in sorted(self.guide, key=lambda r: r.start):
            if (
                row.channelId not in ids
                or row.end <= row.start
                or row.start < ends.get(row.channelId, 0)
            ):
                raise ValueError("请检查节目时段和频道")
            ends[row.channelId] = row.end
            if row.replayUrl is not None:
                Channel.public_url(row.replayUrl)
        return self


class Release(Input):
    revision: int = Field(ge=0)
    version: int = Field(ge=0)


def line_entries(channel: Channel) -> list[tuple[str, str, int]]:
    """按草稿原始顺序生成频道的稳定线路编号、地址与原始优先级。"""
    entries = [(channel.id + "-1", channel.url, 1)]
    for pos, url in enumerate(channel.backups, 2):
        key = hashlib.sha256(url.encode()).hexdigest()[:16]
        entries.append((channel.id + "-" + key, url, pos))
    return entries


class Catalog:
    def __init__(self, path):
        path.mkdir(exist_ok=True, parents=True)
        self.file = path / "public/config.json"
        self.file.parent.mkdir(exist_ok=True)
        self.db = path / "channels.db"
        with self.transaction() as db:
            db.execute(
                "CREATE TABLE IF NOT EXISTS releases (revision INTEGER PRIMARY KEY, draft TEXT, config TEXT)"
            )
            db.execute(
                "CREATE TABLE IF NOT EXISTS draft (id INTEGER PRIMARY KEY, body TEXT NOT NULL)"
            )
            db.execute(
                "INSERT OR IGNORE INTO draft VALUES (1,?)",
                (
                    Draft(
                        version=0, channels=[], defaultChannelId=None
                    ).model_dump_json(),
                ),
            )

    @contextmanager
    def transaction(self):
        with closing(sqlite3.connect(self.db)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            yield db

    def read(self, db):
        return Draft.model_validate_json(
            db.execute("SELECT body FROM draft WHERE id=1").fetchone()[0]
        )

    def state(self, draft):
        return dict(draft.model_dump(exclude_defaults=True), revision=self.revision())

    def check_origins(self, draft, previous=None):
        approved = os.environ["PUBLIC_ORIGINS"].split(",")
        for row in draft.guide:
            if (
                row.replayUrl
                and "/".join(row.replayUrl.split("/", 3)[:3]) not in approved
            ):
                raise HTTPException(422, "回看来源未获准公开")
        for channel in draft.channels:
            for url in [channel.url, *channel.backups, channel.logo]:
                if url and "/".join(url.split("/", 3)[:3]) not in approved:
                    raise HTTPException(
                        422, "播放来源未获准公开，请检查频道 " + channel.name
                    )

    def arranged(self, draft, degraded_ids=None):
        degraded = degraded_ids or set()
        reserved = {c.number for c in draft.channels}
        free = (i for i in range(1, 10000) if i not in reserved)
        for c in draft.channels:
            entries = line_entries(c)
            ordered = sorted(entries, key=lambda item: (item[0] in degraded, item[2]))
            lines = [
                dict(id=line_id, url=url, priority=pos)
                for pos, (line_id, url, _) in enumerate(ordered, 1)
            ]
            item = dict(
                id=c.id,
                name=c.name,
                number=c.number or next(free),
                group=c.group,
                lines=lines,
            )
            if c.logo:
                item["logo"] = c.logo
            yield item

    def history(self):
        with self.transaction() as db:
            return [
                dict(revision=r, count=len(json.loads(body)["channels"]))
                for r, body in db.execute(
                    "SELECT revision,config FROM releases ORDER BY revision DESC"
                )
            ]

    def save(self, draft):
        with self.transaction() as db:
            previous = self.read(db)
            if previous.version != draft.version:
                raise HTTPException(409, "草稿已变化，请刷新后重试")
            # 老版本编辑器未发送的扩展字段继续沿用，显式空数组才清空节目单。
            if "playback" not in draft.model_fields_set:
                draft.playback = previous.playback
            if "guide" not in draft.model_fields_set:
                ids = {c.id for c in draft.channels}
                draft.guide = [row for row in previous.guide if row.channelId in ids]
            self.check_origins(draft, previous)
            draft.version += 1
            db.execute("UPDATE draft SET body=? WHERE id=1", (draft.model_dump_json(),))
            return self.state(draft)

    def revision(self):
        try:
            return json.loads(self.file.read_bytes())["revision"]
        except FileNotFoundError:
            return 0

    def publish(self, request, restore=None):
        from health import degraded_line_ids
        from movies import published_sources
        with self.transaction() as db:
            draft = self.read(db)
            if request.version != draft.version or request.revision != self.revision():
                raise HTTPException(409, "草稿或发布版本已变化，请刷新后重试")
            if restore is not None:
                row = db.execute(
                    "SELECT draft,config FROM releases WHERE revision=?", (restore,)
                ).fetchone()
                if not row:
                    raise HTTPException(404, "找不到历史版本")
                version = draft.version
                draft = Draft.model_validate_json(row[0])
                draft.version = version + 1
                db.execute(
                    "UPDATE draft SET body=? WHERE id=1", (draft.model_dump_json(),)
                )
            if not draft.channels:
                raise HTTPException(422, "请先添加频道")
            self.check_origins(draft)
            degraded = degraded_line_ids(db, draft)
            config = dict(
                schemaVersion=1,
                revision=request.revision + 1,
                defaultChannelId=draft.defaultChannelId,
                channels=list(self.arranged(draft, degraded)),
            )
            if draft.guide:
                config["guide"] = [
                    row.model_dump(exclude_none=True) for row in draft.guide
                ]
            sources = published_sources(db, config["revision"], restore)
            if sources:
                config["catalogs"] = sources
            if draft.playback:
                config["playback"] = draft.playback.model_dump()
            db.execute(
                "INSERT INTO releases VALUES (?,?,?)",
                (
                    config["revision"],
                    draft.model_dump_json(),
                    json.dumps(config, ensure_ascii=False),
                ),
            )
            # 同卷原子替换，静态文件本身是发布版本的唯一依据。
            temporary = None
            try:
                with NamedTemporaryFile(dir=self.file.parent, delete=False) as f:
                    temporary = f.name
                    f.write(json.dumps(config, ensure_ascii=False).encode())
                    f.flush()
                    os.fsync(f.fileno())
                    os.fchmod(f.fileno(), 0o644)
                os.replace(temporary, self.file)
            except OSError:
                if temporary:
                    Path(temporary).unlink(missing_ok=True)
                raise HTTPException(503, "发布失败，请检查存储")
            return self.state(draft)
