import secrets

import pytest
from fastapi.testclient import TestClient

from main import create_app
from test_admin import client, login
from test_devices import devices, install

diagnostics = "/v1/diagnostics"
admin_diagnostics = "/v1/admin/diagnostics"


def sample_report(**overrides):
    data = {
        "deviceModel": "MiTV-MSSP2",
        "androidVersion": "6.0.1",
        "appVersion": "0.1.0-p2",
        "configRevision": 3,
        "configRefreshedAtMs": 1700000000000,
        "failureReason": "FIRST_FRAME_TIMEOUT",
        "lineId": "cctv1-1",
        "decoderError": None,
        "firstFrameMs": 5000,
        "stallCount": 1,
        "occurredAtMs": 1700000010000,
    }
    data.update(overrides)
    return data


def register_device():
    tv = TestClient(create_app())
    body = install(tv)
    resp = tv.post("/v1/devices", json=body)
    assert resp.status_code == 200
    return tv, resp.json()["deviceId"], body["installationId"]


def test_diagnostics_requires_valid_enabled_device_and_rejects_spoofed_device_id(client):
    # 未携带设备凭据、凭据格式非法、未登记凭据均返回 401
    assert client.post(diagnostics, json=sample_report()).status_code == 401
    client.headers["Authorization"] = "Bearer invalid-short"
    assert client.post(diagnostics, json=sample_report()).status_code == 401
    client.headers["Authorization"] = "Bearer " + secrets.token_urlsafe(32)
    assert client.post(diagnostics, json=sample_report()).status_code == 401

    # 管理查询接口必须持有有效管理员会话
    assert client.get(admin_diagnostics).status_code == 401

    tv_a, device_a, _ = register_device()
    tv_b, device_b, _ = register_device()

    # 伪造其他设备的 deviceId 必须拒绝（403）
    spoofed = tv_a.post(diagnostics, json=sample_report(deviceId=device_b))
    assert spoofed.status_code == 403

    # 正常上报返回 202
    accepted = tv_a.post(diagnostics, json=sample_report(deviceId=device_a))
    assert accepted.status_code == 202
    assert accepted.json()["deviceId"] == device_a

    # 禁用设备后返回 403 DEVICE_DISABLED
    admin = login(TestClient(create_app()))
    assert admin.put(f"{devices}/{device_a}", json={"enabled": False}).status_code == 200
    disabled = tv_a.post(diagnostics, json=sample_report(deviceId=device_a))
    assert disabled.status_code == 403
    assert disabled.json()["code"] == "DEVICE_DISABLED"

    # 另一台仍启用的设备不受影响
    assert tv_b.post(diagnostics, json=sample_report()).status_code == 202


@pytest.mark.parametrize(
    "forbidden",
    [
        {"watchHistory": ["甄嬛传第1集"]},
        {"searchHistory": ["ZHZ", "新闻联播"]},
        {"url": "https://secret.example.org/live.m3u8?token=abc"},
        {"playUrl": "rtsp://192.168.1.2/live"},
        {"headers": {"Authorization": "Bearer secret-val"}},
        {"token": "top-secret-token"},
        {"pin": "1234"},
        {"channelName": "CCTV-1"},
        {"installationId": "00000000-0000-0000-0000-000000000000"},
    ],
)
def test_diagnostics_whitelist_rejects_extra_fields_without_echoing(client, forbidden):
    tv, device_id, _ = register_device()
    payload = sample_report(deviceId=device_id, **forbidden)
    resp = tv.post(diagnostics, json=payload)
    assert resp.status_code == 422
    assert "白名单" in resp.json()["message"]
    for key, val in forbidden.items():
        assert key not in resp.text
        assert str(val) not in resp.text


def test_diagnostics_sanitizes_urls_and_credentials_in_strings(client):
    tv, device_id, installation_id = register_device()
    bearer_token = tv.headers["Authorization"].split()[1]
    dirty = sample_report(
        deviceId=device_id,
        deviceModel="MiTV https://internal.local/info?pin=9999",
        lineId="line-1 rtsp://user:pass@10.0.0.5/stream?token=xyz",
        decoderError=(
            "ERROR_CODE_DECODER_INIT_FAILED "
            "http://192.168.1.9:8080/live.ts?access_token=secret123 "
            "udp://239.0.0.1:5000 Authorization: Bearer abcdef123456 "
            "password=mysecret"
        ),
    )
    resp = tv.post(diagnostics, json=dirty)
    assert resp.status_code == 202

    admin = login(TestClient(create_app()))
    listing = admin.get(admin_diagnostics)
    assert listing.status_code == 200
    body_text = listing.text
    for forbidden_fragment in (
        "https://",
        "http://",
        "rtsp://",
        "udp://",
        "internal.local",
        "192.168.1.9",
        "239.0.0.1",
        "user:pass",
        "access_token",
        "secret123",
        "abcdef123456",
        "mysecret",
        "9999",
        "token=xyz",
        bearer_token,
        installation_id,
    ):
        assert forbidden_fragment not in body_text

    event = listing.json()["events"][0]
    assert event["deviceId"] == device_id
    assert "ERROR_CODE_DECODER_INIT_FAILED" in event["decoderError"]
    assert "MiTV" in event["deviceModel"]
    assert "line-1" in event["lineId"]


def test_admin_diagnostics_filter_ordering_persistence_and_retention(
    client, tmp_path, monkeypatch
):
    monkeypatch.setenv("HOMETV_DIAGNOSTICS_MAX_EVENTS", "3")
    tv_a, device_a, _ = register_device()
    tv_b, device_b, _ = register_device()

    # 上报 4 条事件，触发保留上限 3（最早一条被裁剪）
    assert tv_a.post(
        diagnostics,
        json=sample_report(
            deviceId=device_a,
            failureReason="FIRST_FRAME_TIMEOUT",
            lineId="a-1",
            occurredAtMs=1000,
        ),
    ).status_code == 202
    assert tv_b.post(
        diagnostics,
        json=sample_report(
            deviceId=device_b,
            failureReason="STALL_SWITCH",
            lineId="b-1",
            stallCount=2,
            occurredAtMs=2000,
        ),
    ).status_code == 202
    assert tv_a.post(
        diagnostics,
        json=sample_report(
            deviceId=device_a,
            failureReason="DECODER_ERROR",
            lineId="a-2",
            decoderError="ERROR_CODE_DECODING_FAILED",
            occurredAtMs=3000,
        ),
    ).status_code == 202
    assert tv_b.post(
        diagnostics,
        json=sample_report(
            deviceId=device_b,
            failureReason="ALL_LINES_FAILED",
            lineId="b-2",
            occurredAtMs=4000,
        ),
    ).status_code == 202

    # 模拟服务重启，确认数据持久化在非公开目录
    assert not (tmp_path / "public" / "diagnostics.db").exists()
    assert (tmp_path / "diagnostics.db").exists()

    restarted_admin = login(TestClient(create_app()))
    all_resp = restarted_admin.get(admin_diagnostics)
    assert all_resp.status_code == 200
    events = all_resp.json()["events"]
    assert len(events) == 3
    assert [e["occurredAtMs"] for e in events] == [4000, 3000, 2000]

    # 按匿名 deviceId 过滤
    only_a = restarted_admin.get(admin_diagnostics, params={"deviceId": device_a})
    assert only_a.status_code == 200
    assert [e["lineId"] for e in only_a.json()["events"]] == ["a-2"]

    only_b = restarted_admin.get(admin_diagnostics, params={"deviceId": device_b})
    assert only_b.status_code == 200
    assert [e["lineId"] for e in only_b.json()["events"]] == ["b-2", "b-1"]

    # 单次返回条数限制生效与越界拒绝
    limited = restarted_admin.get(admin_diagnostics, params={"limit": 1})
    assert limited.status_code == 200
    assert len(limited.json()["events"]) == 1
    assert limited.json()["events"][0]["occurredAtMs"] == 4000
    assert restarted_admin.get(admin_diagnostics, params={"limit": 0}).status_code == 422
    assert restarted_admin.get(admin_diagnostics, params={"limit": 500}).status_code == 422
