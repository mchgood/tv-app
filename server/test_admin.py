import json
import secrets

import pytest
from fastapi.testclient import TestClient

from main import create_app

root = "/v1/admin"
channels = root + "/channels"
releases = root + "/releases"


@pytest.fixture
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("HOMETV_DATA", str(tmp_path))
    monkeypatch.setenv("ADMIN_PASSWORD", secrets.token_hex())
    monkeypatch.setenv("PUBLIC_ORIGINS", "https://tv.example.org")
    return TestClient(create_app())


def login(client):
    import os

    response = client.post(
        root + "/login", json={"password": os.environ["ADMIN_PASSWORD"]}
    )
    assert response.status_code == 200
    client.headers["Authorization"] = "Bearer " + response.json()["token"]
    return client


def test_login(client):
    assert client.get(channels).status_code == 401
    assert client.post(root + "/login", json={"password": "错误"}).status_code == 401
    assert login(client).get(channels).json()["channels"] == []
    assert client.post(root + "/logout").status_code == 204
    assert client.get(channels).status_code == 401


def channel(name="自然"):
    return {
        "id": secrets.token_hex(16),
        "name": name,
        "url": "https://tv.example.org/live.m3u8",
        "public": True,
    }


def test_edit_and_restart(client):
    a, b = channel(), channel("新闻")
    login(client)
    data = {"version": 0, "channels": [a, b], "defaultChannelId": b["id"]}
    saved = client.put(channels, json=data)
    assert saved.status_code == 200
    assert client.put(channels, json=data).status_code == 409
    b["name"] = "晚间新闻"
    data.update(version=1, channels=[b])
    assert client.put(channels, json=data).status_code == 200
    state = login(TestClient(create_app())).get(channels).json()
    assert state == dict(data, version=2, revision=0)


def test_release(client, tmp_path):
    a, b = channel(), channel("新闻")
    data = {"version": 0, "channels": [a, b], "defaultChannelId": b["id"]}
    publish = {"version": 1, "revision": 0}
    assert client.put(channels, json=data).status_code == 401
    assert client.post(releases, json=publish).status_code == 401
    login(client)
    assert client.post(releases, json=dict(publish, version=0)).status_code == 422
    client.put(channels, json=data)
    file = tmp_path / "public/config.json"
    assert not file.exists()
    assert client.post(releases, json=publish).json()["revision"] == 1
    first = file.read_bytes()
    expected = [
        dict(
            id=c["id"],
            number=i,
            name=c["name"],
            group="直播",
            lines=[dict(id=c["id"] + "-1", priority=1, url=c["url"])],
        )
        for i, c in enumerate([a, b], 1)
    ]
    assert json.loads(first) == dict(
        schemaVersion=1, revision=1, defaultChannelId=b["id"], channels=expected
    )
    assert client.post(releases, json=publish).status_code == 409
    client.put(channels, json=dict(data, version=1, defaultChannelId=a["id"]))
    assert client.post(releases, json=dict(publish, revision=1)).status_code == 409
    assert file.read_bytes() == first
    assert (
        login(TestClient(create_app()))
        .post(releases, json={"version": 2, "revision": 1})
        .status_code
        == 200
    )
    assert json.loads(file.read_bytes())["defaultChannelId"] == a["id"]


@pytest.mark.parametrize(
    "change",
    [
        {"public": False},
        {"pin": "占位"},
        {"headers": {}},
        {"url": "http://127.0.0.1/x"},
        {"url": "https://tv.example.org@other.invalid/x"},
        {"url": "https://tv.example.org/x?private"},
        {"url": "https://tv.example.org/%2e%2e/x"},
        {"url": "https://tv.example.org/private/../x"},
        {"url": "https://tv.example.org.invalid/x"},
    ],
)
def test_private_input(client, change):
    c = dict(channel(), **change)
    response = login(client).put(
        channels, json={"channels": [c], "version": 0, "defaultChannelId": c["id"]}
    )
    assert response.status_code == 422
    assert c["url"] not in response.text


def test_removed_origin_can_be_edited_but_not_republished(client, monkeypatch):
    c = channel()
    draft = {"version": 0, "channels": [c], "defaultChannelId": c["id"]}
    assert login(client).put(channels, json=draft).status_code == 200
    monkeypatch.setenv("PUBLIC_ORIGINS", "https://new.example.org")
    client = login(TestClient(create_app()))
    assert client.get(channels).status_code == 200
    assert client.post(releases, json={"version": 1, "revision": 0}).status_code == 422
    c["url"] = "https://new.example.org/live"
    assert client.put(channels, json=dict(draft, version=1)).status_code == 200
