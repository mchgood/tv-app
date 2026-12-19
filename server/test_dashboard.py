import io
import json
import secrets
import sqlite3
import zipfile
from uuid import uuid4

from fastapi import HTTPException
from fastapi.testclient import TestClient

from main import create_app
from test_admin import channel, channels, login, releases, root

overview_api = root + "/overview"
health_api = root + "/health"
devices_api = root + "/devices"
catalogs_api = root + "/catalogs"
subscriptions_api = root + "/subscriptions"
updates_api = root + "/updates"
origin = "https://tv.example.org"


def _setup_env(tmp_path, monkeypatch, *, feeds=None):
    monkeypatch.setenv("HOMETV_DATA", str(tmp_path))
    monkeypatch.setenv("ADMIN_PASSWORD", "test-admin-password-16bytes")
    monkeypatch.setenv("PUBLIC_ORIGINS", origin)
    if feeds is not None:
        monkeypatch.setenv("SUBSCRIPTION_FEEDS", json.dumps(feeds))
    else:
        monkeypatch.delenv("SUBSCRIPTION_FEEDS", raising=False)


def _apk_bytes() -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as archive:
        archive.writestr("AndroidManifest.xml", b"manifest")
        archive.writestr("classes.dex", b"dex")
    return buf.getvalue()


def _register_device(client: TestClient) -> tuple[str, str, str]:
    installation_id = str(uuid4())
    token = secrets.token_urlsafe(32)
    resp = client.post(
        "/v1/devices",
        json={"installationId": installation_id},
        headers={"Authorization": f"Bearer {token}"},
    )
    assert resp.status_code == 200
    return resp.json()["deviceId"], installation_id, token


def test_overview_requires_auth_and_returns_safe_empty_state(tmp_path, monkeypatch):
    _setup_env(tmp_path, monkeypatch)
    client = TestClient(create_app())

    assert client.get(overview_api).status_code == 401

    login(client)
    resp = client.get(overview_api)
    assert resp.status_code == 200
    data = resp.json()

    assert isinstance(data["generatedAt"], int)
    assert data["degradedModules"] == []

    assert data["devices"] == {
        "total": 0,
        "enabled": 0,
        "disabled": 0,
        "limit": None,
        "graceDays": 30,
        "nearLimit": False,
        "atLimit": False,
        "capacityStatus": "unlimited",
    }
    assert data["sources"] == {
        "probeSource": "server",
        "probeNotice": "检测结果仅代表服务器所在网络，家庭专属线路以电视端实际播放为准。",
        "totalChannels": 0,
        "totalLines": 0,
        "okLines": 0,
        "failedLines": 0,
        "unknownLines": 0,
        "degradedLines": 0,
        "familyOnlyLines": 0,
        "lastCheckedAt": None,
        "recentFailures": [],
    }
    assert data["subscriptions"] == {
        "configured": 0,
        "active": 0,
        "failed": 0,
        "failedItems": [],
    }
    assert data["catalogs"] == {
        "configured": 0,
        "enabled": 0,
        "disabled": 0,
    }
    assert data["release"] == {
        "revision": 0,
        "draftVersion": 0,
        "draftChannelCount": 0,
        "publishedChannelCount": 0,
        "hasUnpublishedChanges": False,
        "appUpdate": None,
    }


def test_overview_tracks_channels_publish_and_health_degradation(tmp_path, monkeypatch):
    _setup_env(tmp_path, monkeypatch)
    probe_state = {
        origin + "/primary.m3u8": {"ok": True, "latencyMs": 50, "resolution": "1920x1080"},
        origin + "/backup.m3u8": {"ok": True, "latencyMs": 90, "resolution": "1280x720"},
        origin + "/family.m3u8": {
            "ok": False,
            "error": "连接 https://secret.example.org/live?token=abc123 192.168.1.9 失败",
        },
    }
    client = login(
        TestClient(
            create_app(probe=lambda url: probe_state[url], degrade_threshold=2)
        )
    )

    ch1 = dict(
        channel("综合台"),
        url=origin + "/primary.m3u8",
        backups=[origin + "/backup.m3u8"],
    )
    ch2 = dict(
        channel("家庭内网台"),
        url=origin + "/family.m3u8",
        familyOnly=True,
    )
    assert (
        client.put(
            channels,
            json={"version": 0, "channels": [ch1, ch2], "defaultChannelId": ch1["id"]},
        ).status_code
        == 200
    )

    # 新增频道但未检测、未发布：未检测线路只计入 unknownLines，绝不计入 okLines。
    before = client.get(overview_api).json()
    assert before["sources"]["probeSource"] == "server"
    assert before["sources"]["totalChannels"] == 2
    assert before["sources"]["totalLines"] == 3
    assert before["sources"]["okLines"] == 0
    assert before["sources"]["failedLines"] == 0
    assert before["sources"]["unknownLines"] == 3
    assert before["sources"]["degradedLines"] == 0
    assert before["sources"]["familyOnlyLines"] == 1
    assert before["sources"]["lastCheckedAt"] is None
    assert before["release"]["revision"] == 0
    assert before["release"]["draftVersion"] == 1
    assert before["release"]["draftChannelCount"] == 2
    assert before["release"]["publishedChannelCount"] == 0
    assert before["release"]["hasUnpublishedChanges"] is True

    # 发布后 hasUnpublishedChanges 变为 False。
    assert client.post(releases, json={"version": 1, "revision": 0}).status_code == 200
    published = client.get(overview_api).json()
    assert published["release"]["revision"] == 1
    assert published["release"]["publishedChannelCount"] == 2
    assert published["release"]["hasUnpublishedChanges"] is False

    # 公网主线路连续失败两次触发自动降级；家庭专属线路不可达但不降级。
    probe_state[origin + "/primary.m3u8"] = {
        "ok": False,
        "error": "超时 https://tv.example.org/primary.m3u8?token=leak999",
    }
    assert client.post(health_api + "/check").status_code == 200
    assert client.post(health_api + "/check").status_code == 200

    after_health = client.get(overview_api).json()
    src = after_health["sources"]
    assert src["probeSource"] == "server"
    assert src["totalLines"] == 3
    assert src["okLines"] == 1
    assert src["failedLines"] == 2
    assert src["unknownLines"] == 0
    assert src["degradedLines"] == 1
    assert src["familyOnlyLines"] == 1
    assert src["lastCheckedAt"] is not None
    assert len(src["recentFailures"]) == 2

    # 校验异常摘要已脱敏且不暴露播放地址或凭据参数。
    raw_json = json.dumps(after_health, ensure_ascii=False)
    assert "primary.m3u8" not in raw_json
    assert "family.m3u8" not in raw_json
    assert "leak999" not in raw_json
    assert "abc123" not in raw_json
    assert "192.168.1.9" not in raw_json
    for item in src["recentFailures"]:
        assert "url" not in item

    family_failure = next(
        item for item in src["recentFailures"] if item["channelName"] == "家庭内网台"
    )
    assert family_failure["familyOnly"] is True
    assert family_failure["degraded"] is False
    assert "以电视端为准" in family_failure["note"]

    # 公网线路降级改变了公开配置线路顺位，提示存在未发布修改；重新发布后同步。
    assert after_health["release"]["hasUnpublishedChanges"] is True
    assert client.post(releases, json={"version": 1, "revision": 1}).status_code == 200
    republished = client.get(overview_api).json()
    assert republished["release"]["revision"] == 2
    assert republished["release"]["hasUnpublishedChanges"] is False

    # 修改草稿并发布后执行回滚：回滚生成新 revision 且已同步发布。
    ch3 = dict(channel("新闻台"), url=origin + "/backup.m3u8")
    assert (
        client.put(
            channels,
            json={"version": 1, "channels": [ch3], "defaultChannelId": ch3["id"]},
        ).status_code
        == 200
    )
    edited = client.get(overview_api).json()
    assert edited["release"]["draftVersion"] == 2
    assert edited["release"]["draftChannelCount"] == 1
    assert edited["release"]["hasUnpublishedChanges"] is True

    rollback = client.post(
        releases + "/2/rollback", json={"version": 2, "revision": 2}
    )
    assert rollback.status_code == 200
    after_rollback = client.get(overview_api).json()
    assert after_rollback["release"]["revision"] == 3
    assert after_rollback["release"]["draftVersion"] == 3
    assert after_rollback["release"]["draftChannelCount"] == 2
    assert after_rollback["release"]["publishedChannelCount"] == 2
    assert after_rollback["release"]["hasUnpublishedChanges"] is False


def test_overview_tracks_devices_capacity_disable_and_omits_secrets(tmp_path, monkeypatch):
    _setup_env(tmp_path, monkeypatch)
    client = TestClient(create_app())

    device_ids = []
    secret_materials = ["test-admin-password-16bytes"]
    for _ in range(4):
        dev_id, install_id, token = _register_device(client)
        device_ids.append(dev_id)
        secret_materials.extend([install_id, token])

    login(client)
    # 初始不限上限
    ov0 = client.get(overview_api).json()
    assert ov0["devices"] == {
        "total": 4,
        "enabled": 4,
        "disabled": 0,
        "limit": None,
        "graceDays": 30,
        "nearLimit": False,
        "atLimit": False,
        "capacityStatus": "unlimited",
    }

    # 设置上限为 5，已登记 4 台（80%）进入 near_limit
    assert client.put(devices_api, json={"limit": 5, "graceDays": 14}).status_code == 200
    ov1 = client.get(overview_api).json()
    assert ov1["devices"]["limit"] == 5
    assert ov1["devices"]["graceDays"] == 14
    assert ov1["devices"]["nearLimit"] is True
    assert ov1["devices"]["atLimit"] is False
    assert ov1["devices"]["capacityStatus"] == "near_limit"

    # 设置上限为 4 并禁用 1 台设备：禁用保留名额，因此仍处于 at_limit
    assert client.put(devices_api, json={"limit": 4, "graceDays": 14}).status_code == 200
    assert (
        client.put(f"{devices_api}/{device_ids[0]}", json={"enabled": False}).status_code
        == 200
    )
    ov2 = client.get(overview_api).json()
    assert ov2["devices"] == {
        "total": 4,
        "enabled": 3,
        "disabled": 1,
        "limit": 4,
        "graceDays": 14,
        "nearLimit": False,
        "atLimit": True,
        "capacityStatus": "at_limit",
    }

    # 确认响应绝不泄露管理员密码、设备凭据、安装编号或 token
    serialized = json.dumps(ov2, ensure_ascii=False)
    for secret in secret_materials:
        assert secret not in serialized

    # 上限设为 0 表示暂停新接入，即使当前未登记设备也标记为 at_limit
    assert client.put(devices_api, json={"limit": 0, "graceDays": 7}).status_code == 200
    ov3 = client.get(overview_api).json()
    assert ov3["devices"]["limit"] == 0
    assert ov3["devices"]["graceDays"] == 7
    assert ov3["devices"]["atLimit"] is True
    assert ov3["devices"]["capacityStatus"] == "at_limit"


def test_overview_tracks_subscriptions_catalogs_and_app_updates(tmp_path, monkeypatch):
    feed_cfg = {
        "main-feed": {"url": "https://feeds.example.org/list.m3u", "ip": "93.184.216.34"},
        "standby-feed": {"url": "https://feeds.example.org/alt.m3u", "ip": "93.184.216.34"},
    }
    _setup_env(tmp_path, monkeypatch, feeds=feed_cfg)
    should_fail = {"flag": False}

    def fake_transport(host, path, ip):
        if should_fail["flag"]:
            raise HTTPException(
                502, "拉取 https://feeds.example.org/list.m3u?token=subsecret 失败"
            )
        return f"#EXTINF:-1,央视一套\n{origin}/cctv1.m3u8\n"

    client = login(TestClient(create_app(transport=fake_transport)))

    # 预览并导入 main-feed
    preview = client.post(
        subscriptions_api + "/preview", json={"version": 0, "source": "main-feed"}
    )
    assert preview.status_code == 200
    digest = preview.json()["digest"]
    applied = client.post(
        subscriptions_api + "/apply",
        json={"version": 0, "source": "main-feed", "digest": digest, "public": True},
    )
    assert applied.status_code == 200
    draft_version = applied.json()["version"]

    # 模拟订阅刷新失败
    should_fail["flag"] = True
    refreshed = client.post(subscriptions_api + "/refresh")
    assert refreshed.status_code == 200

    # 保存 2 个点播片库（1 启用、1 停用）
    movies_payload = {
        "version": draft_version,
        "catalogs": [
            {
                "id": "a" * 32,
                "name": "家庭主片库",
                "public": True,
                "url": origin + "/vod/cms.json",
                "kind": "cms",
                "enabled": True,
            },
            {
                "id": "b" * 32,
                "name": "备用片库",
                "public": True,
                "url": origin + "/vod/json.json",
                "kind": "json",
                "enabled": False,
            },
        ],
    }
    assert client.put(catalogs_api, json=movies_payload).status_code == 200

    # 发布一个 APK 更新
    apk_resp = client.post(
        updates_api,
        data={
            "versionCode": "102",
            "versionName": "1.0.2",
            "notes": "修复播放切换体验",
            "mode": "recommended",
        },
        files={"apk": ("hometv.apk", _apk_bytes(), "application/vnd.android.package-archive")},
    )
    assert apk_resp.status_code == 200

    ov = client.get(overview_api).json()
    assert ov["subscriptions"]["configured"] == 2
    assert ov["subscriptions"]["active"] == 1
    assert ov["subscriptions"]["failed"] == 1
    assert len(ov["subscriptions"]["failedItems"]) == 1
    failed_sub = ov["subscriptions"]["failedItems"][0]
    assert failed_sub["source"] == "main-feed"
    assert "subsecret" not in failed_sub["error"]
    assert "feeds.example.org" not in failed_sub["error"]

    assert ov["catalogs"] == {
        "configured": 2,
        "enabled": 1,
        "disabled": 1,
    }
    assert ov["release"]["appUpdate"] == {
        "versionCode": 102,
        "versionName": "1.0.2",
        "mode": "recommended",
        "size": len(_apk_bytes()),
    }
    raw_json = json.dumps(ov, ensure_ascii=False)
    assert "vod/cms.json" not in raw_json
    assert "feeds.example.org" not in raw_json
    assert "93.184.216.34" not in raw_json


def test_overview_degrades_safely_when_single_module_fails(tmp_path, monkeypatch):
    _setup_env(tmp_path, monkeypatch)
    client = login(TestClient(create_app()))

    # 破坏 devices.db 与 updates 元数据，模拟单模块读取异常
    (tmp_path / "devices.db").write_bytes(b"corrupted-sqlite-file")
    bad_update_dir = tmp_path / "updates" / "9"
    bad_update_dir.mkdir(parents=True, exist_ok=True)
    (bad_update_dir / "release.json").write_text("{broken json")

    resp = client.get(overview_api)
    assert resp.status_code == 200
    data = resp.json()

    assert "devices" in data["degradedModules"]
    assert data["devices"]["total"] == 0
    assert data["devices"]["enabled"] == 0
    assert data["devices"]["disabled"] == 0
    assert data["release"]["appUpdate"] is None
    # 未受影响的模块继续正常返回
    assert data["sources"]["probeSource"] == "server"
    assert data["catalogs"]["configured"] == 0
