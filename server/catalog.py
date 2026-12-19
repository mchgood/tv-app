import json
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


class Draft(Input):
    guide: list[Programme] = Field(default_factory=list, max_length=5000)
    version: int = Field(ge=0)
    defaultChannelId: str | None
    channels: list[Channel]

    @model_validator(mode="after")
    def valid(self):
        ids = {c.id for c in self.channels}
        if len(ids) != len(self.channels) or (
            self.defaultChannelId not in ids
            if ids
            else self.defaultChannelId is not None
        ):
            raise ValueError("请检查默认频道和频道编号")
        ends = {}
        for row in sorted(self.guide, key=lambda r: r.start):
            if row.channelId not in ids or row.end <= row.start or row.start < ends.get(row.channelId, 0):
                raise ValueError("请检查节目时段和频道")
            ends[row.channelId] = row.end
            if row.replayUrl is not None:
                Channel.public_url(row.replayUrl)
        return self


class Release(Input):
    revision: int = Field(ge=0)
    version: int = Field(ge=0)


class Catalog:
    def __init__(self, path):
        path.mkdir(exist_ok=True, parents=True)
        self.file = path / "public/config.json"
        self.file.parent.mkdir(exist_ok=True)
        self.db = path / "channels.db"
        with self.transaction() as db:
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
        state = draft.model_dump()
        if not draft.guide:
            state.pop("guide")
        return dict(state, revision=self.revision())

    def check_origins(self, draft, previous=None):
        approved = os.environ["PUBLIC_ORIGINS"].split(",")
        for row in draft.guide:
            if row.replayUrl:
                if "/".join(row.replayUrl.split("/", 3)[:3]) not in approved:
                    raise HTTPException(422, "回看来源未获准公开")
        unchanged = {c.id: c.url for c in previous.channels} if previous else {}
        for channel in draft.channels:
            if unchanged.get(channel.id) == channel.url:
                continue
            if "/".join(channel.url.split("/", 3)[:3]) not in approved:
                raise HTTPException(
                    422, "播放来源未获准公开，请检查频道 " + channel.name
                )

    def save(self, draft):
        with self.transaction() as db:
            previous = self.read(db)
            if previous.version != draft.version:
                raise HTTPException(409, "草稿已变化，请刷新后重试")
            self.check_origins(draft, previous)
            draft.version += 1
            db.execute("UPDATE draft SET body=? WHERE id=1", (draft.model_dump_json(),))
            return self.state(draft)

    def revision(self):
        try:
            return json.loads(self.file.read_bytes())["revision"]
        except FileNotFoundError:
            return 0

    def publish(self, request):
        with self.transaction() as db:
            draft = self.read(db)
            if request.version != draft.version or request.revision != self.revision():
                raise HTTPException(409, "草稿或发布版本已变化，请刷新后重试")
            if not draft.channels:
                raise HTTPException(422, "请先添加频道")
            self.check_origins(draft)
            config = dict(
                schemaVersion=1,
                revision=request.revision + 1,
                defaultChannelId=draft.defaultChannelId,
                channels=[
                    dict(
                        id=c.id,
                        name=c.name,
                        number=i,
                        group="直播",
                        lines=[dict(id=c.id + "-1", url=c.url, priority=1)],
                    )
                    for i, c in enumerate(draft.channels, 1)
                ],
            )
            if draft.guide:
                config["guide"] = [row.model_dump(exclude_none=True) for row in draft.guide]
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
