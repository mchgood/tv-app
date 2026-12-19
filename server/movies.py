import os
import json
import httpx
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


def register_movies(router, catalog):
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
