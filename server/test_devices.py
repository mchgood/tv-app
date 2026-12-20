import secrets
import uuid

from fastapi.testclient import TestClient
from main import create_app
from test_admin import client, login, channel, channels, releases

devices = "/v1/admin/devices"


def install(tv):
    tv.headers["Authorization"] = "Bearer " + secrets.token_urlsafe(32)
    return {"installationId": str(uuid.uuid4())}


def test_registration(client):
    body = install(client)
    first = client.post("/v1/devices", json=body)
    assert first.status_code == 200
    again = TestClient(create_app(), headers=client.headers)
    assert (
        again.post("/v1/devices", json=body).json()["deviceId"]
        == first.json()["deviceId"]
    )
    assert again.get("/v1/config").json()["graceDays"] == 30
    assert again.get(devices).status_code == 401
    install(again)
    assert again.post("/v1/devices", json=body).status_code == 401
    again.headers["Authorization"] = "Bearer " + body["installationId"]
    assert again.get("/v1/config").status_code == 401
    assert again.post("/v1/devices", json=body).status_code == 401


def test_policy(client, tmp_path, caplog):
    admin = login(TestClient(create_app()))
    assert admin.put(devices, json={"limit": 1, "graceDays": 2}).status_code == 200
    body = install(client)
    token = client.headers["Authorization"].split()[1]
    device = client.post("/v1/devices", json=body).json()["deviceId"]
    assert client.post("/v1/devices", json=body).status_code == 200
    other = TestClient(create_app())
    denied = other.post("/v1/devices", json=install(other))
    assert denied.status_code == 403 and denied.json()["code"] == "DEVICE_LIMIT"
    assert "上限" in denied.json()["message"]
    assert len(admin.get(devices).json()["devices"]) == 1
    item = channel()
    admin.put(
        channels,
        json={"version": 0, "channels": [item], "defaultChannelId": item["id"]},
    )
    state = admin.get(channels).json()
    admin.post(releases, json={"version": state["version"], "revision": 0})
    public = (tmp_path / "public/config.json").read_text()
    assert client.get("/v1/config").json()["graceDays"] == 2
    assert token not in public + caplog.text + admin.get(devices).text
    assert body["installationId"] not in public
    assert admin.put(devices + "/" + device, json={"enabled": False}).status_code == 200
    for response in (client.get("/v1/config"), client.post("/v1/devices", json=body)):
        assert (
            response.status_code == 403 and response.json()["code"] == "DEVICE_DISABLED"
        )
    assert (tmp_path / "public/config.json").read_text() == public
    admin.put(devices + "/" + device, json={"enabled": True})
    assert client.get("/v1/config").status_code == 200


def test_deadlines(client):
    import time
    admin = login(TestClient(create_app()))
    body = install(client)
    assert client.post("/v1/devices", json=body).status_code == 200
    for days in (30, 2, 1):
        if days != 30:
            admin.put(devices, json={"limit": None, "graceDays": days})
        before = int(time.time() * 1000)
        expires = client.get("/v1/config").json()["expiresAt"]
        assert before <= expires - days * 86400000 <= int(time.time() * 1000)
    invalid = admin.put(devices, json={"limit": -1, "graceDays": 0})
    assert invalid.status_code == 422 and "设备" in invalid.json()["message"]
