import base64
import json

import pytest
from test_admin import client, login, root
from source_feeds import SourceFeeds, canonical, decode, download
from catalog import Catalog

path = root + "/source-feeds"


def test_registration(client):
    row = dict(name="仓库", url="https://test.example.org/config")
    assert client.get(path).status_code == 401
    login(client)
    data = client.post(path, json=[row, row]).json()
    assert len(data["feeds"]) == 1
    assert client.get(path).json() == data
    assert client.post(path + "/remove", json=row).json()["feeds"] == []


def test_aggregate(tmp_path, monkeypatch):
    origin = "https://tv.example.org"
    monkeypatch.setenv("PUBLIC_ORIGINS", origin)
    docs = {
        origin + "/root": b'{"urls":[{"url":"/child"},{"url":"/failed"}]}',
        origin + "/child": b'PNG**' + base64.b64encode("""{
            // 测试注释
            "sites":[{"type":1,"api":"/cms"},{"type":1,"api":"/cms/"},
                     {"type":3,"api":"/plugin"},{"type":1,"api":"/blocked","isAdult":true},],
            "lives":[{"url":"/live"}]}""".encode()),
        origin + "/cms/": b'{"list":[{}]}',
        origin + "/live": b'#EXTM3U\n#EXTINF:1,test',
    }
    feeds = SourceFeeds(Catalog(tmp_path), lambda url, probe=False: docs[url])
    from source_feeds import Entry
    feeds.add([Entry(name="测试", url=origin + "/root")])
    feeds.collect()
    row = feeds.status()["feeds"][0]
    assert (row["children"], row["resolved"]) == (2, 1)
    assert [x["kind"] for x in row["items"]] == ["cms", "live"]
    assert all(x["ms"] >= 0 and x["approved"] for x in row["items"])
    docs.clear()
    feeds.collect()
    failed = feeds.status()["feeds"][0]
    assert failed["error"] and failed["items"] == row["items"]


def test_address_checks(monkeypatch):
    for url in ("http://example.org/?token=x", "file:///tmp/file", "https://user@example.org/", "https://example.org:8080/path"):
        with pytest.raises(ValueError):
            canonical(url)
    monkeypatch.setattr("socket.gethostbyname", lambda host: "127.0.0.1")
    with pytest.raises(ValueError):
        download("https://test.example.org/a")
    assert decode(b'{"sites":[]} trailing') == {"sites": []}
