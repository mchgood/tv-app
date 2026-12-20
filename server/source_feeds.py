"""维护者登记的片源入口。采集与发布隔离，网络操作不占用草稿写锁。"""
import asyncio
import base64
import http.client
import ipaddress
import json
import os
import re
import socket
import ssl
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager, closing
from threading import Lock
from urllib.parse import urljoin, urlsplit

from fastapi import HTTPException
from pydantic import Field, field_validator

from catalog import Input


def canonical(url):
    if not isinstance(url, str) or len(url) > 1024 or any(c in url for c in "?#@\\"):
        raise ValueError
    parts = urlsplit(url.strip())
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise ValueError
    host = parts.hostname.encode("idna").decode("ascii")
    if not re.fullmatch(r"[a-z0-9.-]+", host) or "." not in host:
        raise ValueError
    if parts.port not in (None, 80, 443, 88):
        raise ValueError
    path = parts.path or "/"
    if not re.fullmatch(r"/[a-zA-Z0-9._~/-]*", path) or any(x in (".", "..") for x in path.split("/")):
        raise ValueError
    return parts._replace(netloc=host + (f":{parts.port}" if parts.port else ""), path=path).geturl()


class Entry(Input):
    name: str = Field(min_length=1, max_length=64)
    url: str

    @field_validator("url")
    @classmethod
    def validate(cls, url):
        return canonical(url)


def download(url, probe=False, redirects=3):
    # 固定本次解析得到的公网地址，避免连接时二次解析。仅配置文件允许有限跳转，每跳重新校验。
    parts = urlsplit(canonical(url))
    tls = parts.scheme == "https"
    port = parts.port or (443 if tls else 80)
    host = parts.hostname
    ip = ipaddress.IPv4Address(socket.gethostbyname(host))
    if not ip.is_global or ip.is_multicast or ip.is_reserved:
        raise ValueError
    with closing(http.client.HTTPConnection(host, port, timeout=5)) as conn:
        with socket.create_connection((str(ip), port), timeout=5) as raw:
            conn.sock = ssl.create_default_context().wrap_socket(raw, server_hostname=host) if tls else raw
            conn.request("GET", parts.path + ("?ac=detail" if probe else ""),
                         headers={"User-Agent": "okhttp/4.12.0", "Host": parts.netloc})
            with conn.getresponse() as response:
                if not probe and redirects and response.status in (301, 302, 303, 307, 308):
                    target = canonical(urljoin(url, response.getheader("Location") or ""))
                    if target == url or (tls and not target.startswith("https://")):
                        raise ValueError
                    return download(target, redirects=redirects - 1)
                if response.status != 200:
                    raise ValueError
                data = response.read(2097153)
                if len(data) > 2097152:
                    raise ValueError
                return data


def decode(data):
    if not data.lstrip().startswith((b"{", b"[", b"\xef\xbb\xbf")) and b"**" in data:
        data = base64.b64decode(data.split(b"**", 1)[1])
    text = data.decode("utf-8-sig").strip()
    try:
        value, _ = json.JSONDecoder().raw_decode(text)
    except ValueError:
        # 跳过字符串内的斜杠，只去掉 JSON 外层注释和尾逗号。
        text = re.sub(r'"(?:[^"\\]++|\\.)*+"|//[^\n]*|/\*.*?\*/', lambda m: m[0] if m[0][0] == '"' else "", text, flags=re.S)
        text = re.sub(r'"(?:[^"\\]++|\\.)*+"|,\s*(?=[}\]])', lambda m: m[0] if m[0][0] == '"' else "", text)
        value, _ = json.JSONDecoder(strict=False).raw_decode(text.strip())
    if isinstance(value, list):
        value = {"sources": value}
    if not isinstance(value, dict) or not any(isinstance(value.get(k), list) for k in ("urls","sites","sources","lives","liveSources")):
        raise ValueError
    return value


def extract(data, base):
    entries = {}
    for group in ("urls", "sites", "sources", "lives", "liveSources"):
        rows = data.get(group)
        if not isinstance(rows, list):
            continue
        for row in rows[:500]:
            if not isinstance(row, dict) or row.get("isAdult") or row.get("enabled") is False:
                continue
            name = str(row.get("name") or "")[:64]
            if re.search(r"成人|色情|情色|18\+|adult|porn|福利|伦理", name, re.I):
                continue
            raw = row.get("api" if group == "sites" else "url")
            if not isinstance(raw, str) or not raw.strip() or raw.startswith(("csp_", "proxy:")):
                continue
            try:
                url = canonical(urljoin(base, raw.strip()))
            except (ValueError, UnicodeError):
                continue
            if url.lower().endswith((".jar", ".js", ".py", ".xml", "/at/xml")):
                continue
            if group == "sites":
                kind = str(row.get("type", 0))
                if row.get("searchable") in (False, "0") or not (
                    kind == "1" or (kind == "0" and "/api.php/provide/vod" in url)
                ):
                    continue
            category = "child" if group == "urls" else "live" if group in ("lives", "liveSources") else "cms"
            if category == "cms" and url.endswith(".json"):
                continue
            entries[(category, url.rstrip("/"))] = dict(kind=category, name=name or urlsplit(url).hostname, url=url)
    return entries


class SourceFeeds:
    def __init__(self, catalog, fetch=download):
        self.catalog, self.fetch = catalog, fetch
        self.guard = Lock()
        with catalog.transaction() as db:
            db.execute("""CREATE TABLE IF NOT EXISTS source_feeds (
                url TEXT PRIMARY KEY,name TEXT UNIQUE,checked INTEGER DEFAULT 0,
                error TEXT DEFAULT '',snapshot TEXT DEFAULT '{}')""")

    def status(self):
        with self.catalog.transaction() as db:
            rows = db.execute("SELECT name,url,checked,error,snapshot FROM source_feeds ORDER BY rowid").fetchall()
        return dict(refreshing=self.guard.locked(), feeds=[
            dict(name=name, url=url, checked=checked, error=error, **json.loads(snapshot))
            for name, url, checked, error, snapshot in rows
        ])

    def add(self, entries: list[Entry]):
        with self.catalog.transaction() as db:
            for item in entries:
                other = db.execute("SELECT name,url FROM source_feeds WHERE name=? OR url=?",
                                   (item.name, item.url)).fetchone()
                if other and other != (item.name, item.url):
                    raise HTTPException(409, "订阅名称或地址已占用")
                db.execute("INSERT OR IGNORE INTO source_feeds(name,url) VALUES (?,?)", (item.name, item.url))
            if db.execute("SELECT count(*) FROM source_feeds").fetchone()[0] > 40:
                raise HTTPException(422, "最多登记 40 个订阅")
        return self.status()

    def remove(self, entry: Entry):
        with self.catalog.transaction() as db:
            db.execute("DELETE FROM source_feeds WHERE name=? AND url=?", (entry.name, entry.url))
        return self.status()

    def start(self):
        if not self.guard.acquire(False):
            raise HTTPException(409, "正在刷新订阅")
        self.task = asyncio.create_task(asyncio.to_thread(self.refresh))
        return {"refreshing": True}

    def refresh(self):
        try:
            self.collect()
        finally:
            self.guard.release()

    def collect(self):
        feeds = self.status()["feeds"]
        origins = set(os.environ["PUBLIC_ORIGINS"].split(","))
        def read(url):
            try:
                return extract(decode(self.fetch(url)), url)
            except Exception:
                return None

        def check(pair):
            kind, url = pair
            start = time.monotonic()
            try:
                data = self.fetch(url, kind == "cms")
                if kind == "cms":
                    rows = json.loads(data)["list"]
                    if not isinstance(rows, list) or not rows:
                        raise ValueError
                elif b"#EXTINF" not in data and b",http" not in data:
                    raise ValueError
                return round((time.monotonic()-start)*1000)
            except Exception:
                return -1

        with ThreadPoolExecutor(5) as pool:
            roots = [f["url"] for f in feeds]
            docs = dict(zip(roots, pool.map(read, roots)))
            children = list(dict.fromkeys(
                item["url"] for doc in docs.values() for item in (doc or {}).values()
                if item["kind"] == "child" and item["url"] not in docs
            ))[:128]
            docs.update(zip(children, pool.map(read, children)))
            candidates = {}
            for url in roots:
                doc = docs[url]
                if doc is None:
                    continue
                refs = [x["url"] for x in doc.values() if x["kind"] == "child"]
                merged = dict(doc)
                for ref in refs:
                    merged.update(docs.get(ref) or {})
                items = [x for x in merged.values() if x["kind"] != "child"][:300]
                candidates[url] = dict(children=len(refs), resolved=sum(docs.get(x) is not None for x in refs), items=items)
            probes = list(dict.fromkeys((x["kind"], x["url"]) for result in candidates.values()
                                       for x in result["items"]))[:160]
            latency = dict(zip(probes, pool.map(check, probes)))
        with self.catalog.transaction() as db:
            for url in roots:
                now = int(time.time())
                if url not in candidates:
                    db.execute("UPDATE source_feeds SET checked=?,error=? WHERE url=?", (now,"下载或解析失败",url))
                    continue
                result = candidates[url]
                if result["children"] and not result["resolved"] and not result["items"]:
                    db.execute("UPDATE source_feeds SET checked=?,error=? WHERE url=?", (now,"子仓均未解析成功",url))
                    continue
                for x in result["items"]:
                    x["ms"] = latency.get((x["kind"], x["url"]))
                    x["approved"] = "/".join(x["url"].split("/")[:3]) in origins
                db.execute("UPDATE source_feeds SET checked=?,error='',snapshot=? WHERE url=?",
                           (now, json.dumps(result, ensure_ascii=False), url))

    @asynccontextmanager
    async def lifespan(self):
        async def schedule():
            while True:
                await asyncio.sleep(6*3600)
                if not self.guard.locked():
                    self.start()
        task = asyncio.create_task(schedule())
        try:
            yield
        finally:
            task.cancel()

    def register(self, router):
        router.get("/source-feeds")(self.status)
        router.post("/source-feeds")(self.add)
        router.post("/source-feeds/remove")(self.remove)

        @router.post("/source-feeds/refresh")
        async def refresh():
            return self.start()
