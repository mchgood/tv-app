"""订阅只写入频道草稿，沿用维护者确认发布的流程。"""

import asyncio
import hashlib
import http.client
import ipaddress
import json
import os
import re
import socket
import sqlite3
import ssl
import unicodedata
from contextlib import asynccontextmanager, closing
from threading import Lock
from typing import Literal
from urllib.parse import urlsplit

from catalog import Channel, Draft, Input
from fastapi import APIRouter, HTTPException
from pydantic import Field


class Preview(Input):
    version: int = Field(ge=0)
    text: str | None = Field(default=None, min_length=1, max_length=900000)
    source: str | None = Field(default=None, min_length=1, max_length=64)


class Apply(Preview):
    digest: str
    public: Literal[True]


def records(text):
    text = text.lstrip("\ufeff").strip()
    if text.startswith(("[", "{")):
        data = json.loads(text)
        for row in data["channels"] if isinstance(data, dict) else data:
            urls = row["urls"] if "urls" in row else [row["url"]]
            if not isinstance(urls, list) or not urls:
                raise ValueError
            for url in urls:
                yield row["name"], url, row.get("group", "直播"), row.get("logo")
        return

    group = "直播"
    pending = None
    for line in map(str.strip, text.splitlines()):
        if line.startswith("#EXTINF:"):
            if pending:
                raise ValueError
            attrs, name = line.rsplit(",", 1)
            tags = dict(re.findall(r'([\w-]+)="([^"]*)"', attrs))
            pending = (
                name,
                tags.get("group-title") or "直播",
                tags.get("tvg-logo") or None,
            )
        elif not line or line.startswith("#"):
            continue
        elif pending:
            name, category, logo = pending
            yield name, line, category, logo
            pending = None
        else:
            name, value = line.split(",", 1)
            if value.strip() == "#genre#":
                group = name.strip()
            else:
                for url in value.split("#"):
                    yield name, url, group, None
    if pending:
        raise ValueError


def key(name):
    return re.sub(r"[\s_-]+", "", unicodedata.normalize("NFKC", name).casefold())


def merge(catalog, draft, text, previous):
    by_name = {key(c.name): c for c in draft.channels}
    by_id = {c.id: c for c in draft.channels}
    snapshot = previous.copy()
    rows = {}
    duplicates = 0
    try:
        for name, url, group, logo in records(text):
            label = key(name)
            if not label:
                raise ValueError
            incoming = Channel(
                id=hashlib.sha256(label.encode()).hexdigest()[:32],
                name=name,
                url=url,
                group=group,
                logo=logo,
                public=True,
            )
            catalog.check_origins(
                Draft(channels=[incoming], version=0, defaultChannelId=incoming.id)
            )
            if label in rows:
                duplicates += 1
                row = rows[label]
                if incoming.url not in [row.url, *row.backups]:
                    if len(row.backups) >= 20:
                        raise ValueError
                    row.backups.append(incoming.url)
                row.logo = row.logo or incoming.logo
            else:
                rows[label] = incoming
        if not rows:
            raise ValueError
        affected = []
        for label, row in rows.items():
            old = previous.get(label)
            current = by_id.get(old["id"]) if old else by_name.get(label)
            if old and not current:
                # 已手工删除的频道不随定时刷新复活。
                continue
            urls = [row.url, *row.backups]
            if current:
                duplicates += 1
                lines = [current.url, *current.backups]
                if old:
                    # 上次同步后人工改过的线路和台标优先。
                    if lines == old["urls"] and old["owned"]:
                        current.url, current.backups = row.url, row.backups
                    elif not old["owned"]:
                        current.backups.extend(
                            u for u in urls if u not in lines and u not in old["urls"]
                        )
                    if current.logo == old["logo"]:
                        current.logo = row.logo
                else:
                    current.backups.extend(u for u in urls if u not in lines)
                    current.logo = current.logo or row.logo
            else:
                current = row
                draft.channels.append(current)
                draft.defaultChannelId = draft.defaultChannelId or current.id
            snapshot[label] = dict(
                id=current.id,
                urls=urls,
                logo=row.logo,
                owned=old["owned"] if old else current is row,
            )
            affected.append(current)
        draft = Draft.model_validate(draft.model_dump())
    except (ValueError, TypeError, KeyError, AttributeError, RecursionError):
        raise HTTPException(422, "订阅格式或公开地址错误，请检查频道与线路") from None
    catalog.check_origins(draft)
    return (
        draft,
        snapshot,
        dict(
            channels=affected,
            duplicates=duplicates,
            digest=hashlib.sha256(text.encode()).hexdigest(),
        ),
    )


def feeds():
    try:
        data = json.loads(os.getenv("SUBSCRIPTION_FEEDS") or "{}")
        return data if isinstance(data, dict) else {}
    except ValueError:
        return {}


def download(host, path, ip):
    # 固定部署时批准的公网 IPv4，TLS 仍验证原域名。不使用代理或跟随跳转。
    context = ssl.create_default_context()
    with closing(http.client.HTTPSConnection(host, timeout=6, context=context)) as conn:
        with socket.create_connection((ip, 443), timeout=6) as raw:
            conn.sock = context.wrap_socket(raw, server_hostname=host)
            conn.request("GET", path)
            with conn.getresponse() as response:
                if response.status != 200:
                    raise HTTPException(502, "订阅响应异常或发生跳转")
                if response.length is not None and response.length > 900000:
                    raise HTTPException(422, "订阅过大")
                data = (
                    response.read()
                    if response.length is not None
                    else response.read(900001)
                )
                if len(data) > 900000:
                    raise HTTPException(422, "订阅过大")
                return data.decode("utf-8-sig")


def fetch(source, transport):
    try:
        entry = feeds()[source]
        url = entry["url"]
        ip = ipaddress.IPv4Address(entry["ip"])
        if (
            not ip.is_global
            or ip.is_multicast
            or ip.is_reserved
            or not re.fullmatch(r"https://[a-z0-9.-]+/[a-zA-Z0-9._~/-]+", url)
            or any(part in (".", "..") for part in url.split("/"))
        ):
            raise ValueError
        target = urlsplit(url)
    except (KeyError, TypeError, ValueError):
        raise HTTPException(422, "未批准的订阅来源") from None
    try:
        return transport(target.hostname, target.path, str(ip))
    except TimeoutError:
        raise HTTPException(504, "订阅请求超时") from None
    except (OSError, http.client.HTTPException, ValueError):
        raise HTTPException(502, "订阅连接失败或编码错误") from None


class Subscriptions:
    def __init__(self, catalog, transport=download, interval=3600):
        self.catalog = catalog
        self.transport = transport
        self.interval = interval
        self.lock = Lock()
        with catalog.transaction() as db:
            db.execute("""CREATE TABLE IF NOT EXISTS subscriptions (
                source TEXT PRIMARY KEY, snapshot TEXT NOT NULL,
                runs INTEGER DEFAULT 0, error TEXT DEFAULT '')""")
        self.router = APIRouter(prefix="/subscriptions")
        self.router.get("")(self.status)
        self.router.post("/preview")(self.preview)
        self.router.post("/apply")(self.apply)
        self.router.post("/refresh")(self.refresh)

    def status(self):
        with self.catalog.transaction() as db:
            states = {
                name: (runs, error)
                for name, runs, error in db.execute(
                    "SELECT source,runs,error FROM subscriptions"
                )
            }
        return [
            dict(
                source=name,
                active=name in states,
                runs=states.get(name, (0, ""))[0],
                error=states.get(name, (0, ""))[1],
            )
            for name in feeds()
        ]

    def process(self, source, text, body=None):
        # 拉取结束才进入写事务，刷新期间维护者仍可编辑和发布。
        with self.catalog.transaction() as db:
            draft = self.catalog.read(db)
            if body and body.version != draft.version:
                raise HTTPException(409, "草稿已变化，请重新预览")
            previous = db.execute(
                "SELECT snapshot FROM subscriptions WHERE source=?", (source,)
            ).fetchone()
            before = draft.model_dump_json()
            draft, snapshot, result = merge(
                self.catalog, draft, text, json.loads(previous[0]) if previous else {}
            )
            if body and not isinstance(body, Apply):
                return result
            if body and result["digest"] != body.digest:
                raise HTTPException(409, "订阅已变化，请重新预览")
            if draft.model_dump_json() != before:
                draft.version += 1
                db.execute(
                    "UPDATE draft SET body=? WHERE id=1", (draft.model_dump_json(),)
                )
            if source:
                db.execute(
                    """INSERT INTO subscriptions(source,snapshot) VALUES (?,?)
                    ON CONFLICT(source) DO UPDATE SET snapshot=excluded.snapshot,error='',runs=runs+1""",
                    (source, json.dumps(snapshot)),
                )
            return self.catalog.state(draft)

    def prepare(self, body):
        if bool(body.text) == bool(body.source):
            raise HTTPException(422, "请选择一个来源或粘贴订阅内容")
        return self.process(
            body.source, body.text or fetch(body.source, self.transport), body
        )

    def preview(self, body: Preview):
        return self.prepare(body)

    def apply(self, body: Apply):
        return self.prepare(body)

    def refresh(self):
        if not self.lock.acquire(blocking=False):
            raise HTTPException(409, "订阅刷新中")
        try:
            for state in self.status():
                if not state["active"]:
                    continue
                name = state["source"]
                try:
                    self.process(name, fetch(name, self.transport))
                except HTTPException as exc:
                    with self.catalog.transaction() as db:
                        db.execute(
                            "UPDATE subscriptions SET error=?,runs=runs+1 WHERE source=?",
                            (exc.detail, name),
                        )
            return self.status()
        finally:
            self.lock.release()

    @asynccontextmanager
    async def lifespan(self, app):
        async def schedule():
            while True:
                await asyncio.sleep(self.interval)
                try:
                    await asyncio.to_thread(self.refresh)
                except (HTTPException, sqlite3.Error):
                    continue

        task = asyncio.create_task(schedule())
        try:
            yield
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)
