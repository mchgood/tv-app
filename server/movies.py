import os
import json
import httpx
from urllib.parse import urlsplit
import subscriptions
from typing import Literal

from fastapi import HTTPException
from pydantic import Field, model_validator, field_validator

from catalog import Channel, Input


class MovieSource(Input):
    id: str = Field(pattern=r"^[a-f0-9]{32}$")
    name: str = Field(min_length=1, max_length=64)
    public: Literal[True]
    url: str

    @field_validator("url")
    @classmethod
    def validate_url(cls, value):
        return Channel.public_url(value)

    kind: Literal["cms", "json"]
    enabled: bool


class MovieDraft(Input):
    version: int = Field(ge=0)
    catalogs: list[MovieSource] = Field(max_length=16)

    @model_validator(mode="after")
    def unique(self):
        if len({row.id for row in self.catalogs}) != len(self.catalogs):
            raise ValueError("片库编号重复")
        return self


def read_sources(db):
    db.execute(
        "CREATE TABLE IF NOT EXISTS movies (id INTEGER PRIMARY KEY, body TEXT NOT NULL)"
    )
    row = db.execute("SELECT body FROM movies WHERE id=1").fetchone()
    return MovieDraft.model_validate_json(row[0]).catalogs if row else []


def published_sources(db, revision, restore):
    rows = read_sources(db)
    db.execute(
        "CREATE TABLE IF NOT EXISTS movie_releases (revision INTEGER PRIMARY KEY, body TEXT NOT NULL)"
    )
    if restore is not None:
        snapshot = db.execute(
            "SELECT body FROM movie_releases WHERE revision=?", (restore,)
        ).fetchone()
        # 片库功能上线前的版本没有片库。
        db.execute("DELETE FROM movies")
        if snapshot:
            db.execute("INSERT INTO movies VALUES (1,?)", (snapshot[0],))
        rows = read_sources(db)
    db.execute(
        "INSERT INTO movie_releases SELECT ?, body FROM movies WHERE id=1", (revision,)
    )
    for source in rows:
        if source.enabled:
            check_origin(source)
    return [
        dict(id=c.id, name=c.name, type=c.kind, endpoint=c.url)
        for c in rows
        if c.enabled
    ]


def source_preview(text, existing):
    """仅解析公开点播接口，预览不访问列表中的地址，也不修改草稿。"""
    try:
        data = json.loads(text.lstrip("\ufeff"))
    except (ValueError, RecursionError):
        raise HTTPException(422, "请提供有效的片源 JSON") from None
    if isinstance(data, list):
        data = {"sources": data}
    if not isinstance(data, dict) or not any(
        isinstance(data.get(k), list) for k in ("sources", "sites", "liveSources", "lives")
    ):
        raise HTTPException(422, "未找到 LibreTV 或 TVBox 源列表")
    if any(not isinstance(data.get(k, []), list) for k in ("sources", "sites", "liveSources", "lives")):
        raise HTTPException(422, "片源列表格式有误")
    seen = {row.url.rstrip("/") for row in existing}
    result = []
    skipped = dict(duplicate=0, unsupported=0, blocked=0, unapproved=0,
                   live=len(data.get("liveSources", [])) + len(data.get("lives", [])))
    origins = set(os.environ["PUBLIC_ORIGINS"].split(","))
    for kind in ("sources", "sites"):
        for item in data.get(kind, []):
            if not isinstance(item, dict):
                skipped["unsupported"] += 1
                continue
            url = item.get("url" if kind == "sources" else "api")
            if not isinstance(url, str) or len(url) > 2048:
                skipped["unsupported"] += 1
                continue
            url = url.strip()
            name = item.get("name") or ""
            if not isinstance(name, str) or len(name) > 64 or not name.isprintable():
                skipped["unsupported"] += 1
                continue
            if item.get("isAdult") or item.get("enabled") is False or any(
                term in name.lower() for term in ("成人", "色情", "情色", "18+", "adult", "porn")
            ):
                skipped["blocked"] += 1
                continue
            if kind == "sites":
                site_type = str(item.get("type", 0))
                if (item.get("searchable") in (False, "0")
                    or not (site_type == "1" or (site_type == "0" and "/api.php/provide/vod" in url))):
                    skipped["unsupported"] += 1
                    continue
            try:
                Channel.public_url(url)
                parsed = urlsplit(url)
                _ = parsed.port
                if not parsed.hostname or parsed.path.lower().endswith((".jar", ".js", ".py", ".xml", ".json")):
                    raise ValueError
            except ValueError:
                skipped["unsupported"] += 1
                continue
            if f"{parsed.scheme}://{parsed.netloc}" not in origins:
                skipped["unapproved"] += 1
                continue
            key = url.rstrip("/")
            if key in seen:
                skipped["duplicate"] += 1
                continue
            seen.add(key)
            result.append(dict(name=name.strip() or parsed.hostname[:64], url=url))
    return dict(items=result, skipped=skipped)


def register_movies(router, catalog):
    @router.post("/catalogs/preview")
    def preview(body: subscriptions.Preview):
        if bool(body.text) == bool(body.source):
            raise HTTPException(422, "请选择一个订阅或粘贴片源 JSON")
        text = body.text or subscriptions.fetch(body.source, subscriptions.download)
        with catalog.transaction() as db:
            if body.version != catalog.read(db).version:
                raise HTTPException(409, "草稿已变化，请刷新后重试")
            existing = read_sources(db)
        return source_preview(text, existing)

    @router.post("/catalogs/check")
    def check(source: MovieSource):
        check_origin(source)
        cms = source.kind == "cms"
        try:
            with httpx.stream(
                "GET",
                source.url + ("?ac=detail" if cms else ""),
                timeout=5,
                trust_env=False,
                follow_redirects=False,
                headers={"Accept-Encoding": "identity"},
            ) as response:
                response.raise_for_status()
                data = bytearray()
                for chunk in response.iter_raw():
                    data.extend(chunk)
                    if len(data) > 2_097_152:
                        raise ValueError
                rows = json.loads(data)["list" if cms else "movies"]
                if not isinstance(rows, list):
                    raise ValueError
                return {"count": len(rows)}
        except (httpx.HTTPError, ValueError, KeyError, TypeError, RecursionError):
            raise HTTPException(502, "片库不可用，请检查地址和接口格式") from None

    @router.get("/catalogs")
    def get_movies():
        with catalog.transaction() as db:
            return MovieDraft(
                version=catalog.read(db).version, catalogs=read_sources(db)
            )

    @router.put("/catalogs")
    def save_movies(body: MovieDraft):
        with catalog.transaction() as db:
            draft = catalog.read(db)
            if draft.version != body.version:
                raise HTTPException(409, "草稿已变化，请刷新后重试")
            read_sources(db)
            for source in body.catalogs:
                if source.enabled:
                    check_origin(source)
            db.execute(
                "INSERT OR REPLACE INTO movies VALUES (1,?)", (body.model_dump_json(),)
            )
            draft.version += 1
            db.execute("UPDATE draft SET body=? WHERE id=1", (draft.model_dump_json(),))
            return catalog.state(draft)


def check_origin(source):
    if "/".join(source.url.split("/", 3)[:3]) not in os.environ["PUBLIC_ORIGINS"].split(
        ","
    ):
        raise HTTPException(422, "片库来源未获准公开")
