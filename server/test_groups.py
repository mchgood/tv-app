import json
import secrets
import uuid

from fastapi.testclient import TestClient

from main import create_app
from test_admin import channel, channels, client, login, releases
from test_devices import devices, install

groups = "/v1/admin/groups"


def publish_global(admin, items, default_id, playback=None):
    state = admin.get(channels).json()
    payload = {
        "version": state["version"],
        "channels": items,
        "defaultChannelId": default_id,
    }
    if playback is not None:
        payload["playback"] = playback
    saved = admin.put(channels, json=payload)
    assert saved.status_code == 200
    published = admin.post(
        releases,
        json={"version": saved.json()["version"], "revision": state["revision"]},
    )
    assert published.status_code == 200
    return published.json()


def register_device():
    tv = TestClient(create_app())
    body = install(tv)
    resp = tv.post("/v1/devices", json=body)
    assert resp.status_code == 200
    return tv, resp.json()["deviceId"]


def test_new_device_inherits_global_and_group_crud(client, tmp_path):
    admin = login(TestClient(create_app()))
    ch1 = channel("央视综合")
    ch2 = channel("少儿频道")
    publish_global(admin, [ch1, ch2], ch1["id"])

    tv, device_id = register_device()
    # 新登记设备默认未分组，完整继承全局已发布配置
    listing = admin.get(devices).json()["devices"]
    assert listing == [{"deviceId": device_id, "enabled": True, "groupId": None}]
    cfg = tv.get("/v1/config").json()["config"]
    assert cfg["defaultChannelId"] == ch1["id"]
    assert [c["id"] for c in cfg["channels"]] == [ch1["id"], ch2["id"]]

    # 未登录不能操作分组接口
    anon = TestClient(create_app())
    assert anon.get(groups).status_code == 401
    assert anon.post(groups, json={"name": "父母家"}).status_code == 401

    # 新建分组
    created = admin.post(groups, json={"name": "父母家"})
    assert created.status_code == 201
    group = created.json()
    group_id = group["groupId"]
    assert group["name"] == "父母家"
    assert group["overrides"] == {}

    # 同名分组冲突返回 409
    assert admin.post(groups, json={"name": "父母家"}).status_code == 409

    # 重命名分组
    renamed = admin.put(f"{groups}/{group_id}", json={"name": "父母家客厅"})
    assert renamed.status_code == 200
    assert renamed.json()["name"] == "父母家客厅"

    # 将设备移入分组
    moved = admin.put(f"{devices}/{device_id}", json={"groupId": group_id})
    assert moved.status_code == 200
    assert moved.json()["groupId"] == group_id
    assert moved.json()["enabled"] is True

    # 重启服务后分组与归属保持持久化
    restarted_admin = login(TestClient(create_app()))
    group_list = restarted_admin.get(groups).json()["groups"]
    assert len(group_list) == 1
    assert group_list[0]["groupId"] == group_id
    assert group_list[0]["name"] == "父母家客厅"
    assert group_list[0]["deviceCount"] == 1
    assert restarted_admin.get(devices).json()["devices"][0]["groupId"] == group_id

    # 移入不存在分组返回 404
    assert (
        restarted_admin.put(
            f"{devices}/{device_id}", json={"groupId": str(uuid.uuid4())}
        ).status_code
        == 404
    )

    # 删除分组后，组内设备自动回到全局默认组
    deleted = restarted_admin.delete(f"{groups}/{group_id}")
    assert deleted.status_code == 204
    assert restarted_admin.get(groups).json()["groups"] == []
    assert restarted_admin.get(devices).json()["devices"][0]["groupId"] is None
    assert restarted_admin.delete(f"{groups}/{group_id}").status_code == 404


def test_two_groups_overrides_inheritance_move_and_public_isolation(client, tmp_path):
    admin = login(TestClient(create_app()))
    ch_global_1 = channel("央视综合")
    ch_global_2 = channel("戏曲频道")
    ch_global_3 = channel("纪录频道")
    playback = {"firstFrameMs": 4200, "stallMs": 7500, "retryMs": 20000}
    publish_global(admin, [ch_global_1, ch_global_2, ch_global_3], ch_global_1["id"], playback=playback)
    public_before = (tmp_path / "public/config.json").read_text()

    # 组 1（父母家）：继承全局频道列表，只覆盖默认台与部分功能开关（elder=True, movies=False）
    g1_resp = admin.post(
        groups,
        json={
            "name": "父母家",
            "overrides": {
                "defaultChannelId": ch_global_2["id"],
                "features": {"elder": True, "movies": False},
            },
        },
    )
    assert g1_resp.status_code == 201
    g1_id = g1_resp.json()["groupId"]

    # 组 2（客厅）：覆盖频道表（含家庭受限/内网线路与备用线路）、默认台、不同功能开关与预留 family 字段
    private_url = "http://192.168.50.2:8080/iptv/ch1.m3u8?token=home-only"
    backup_url = "rtsp://192.168.50.2:554/ch1"
    pin_hash = str(10000000 + secrets.randbelow(90000000))
    g2_resp = admin.post(
        groups,
        json={
            "name": "客厅家庭",
            "overrides": {
                "defaultChannelId": "home-hd-1",
                "channels": [
                    {
                        "id": "home-hd-1",
                        "name": "本地高清台",
                        "url": private_url,
                        "group": "高清",
                        "number": 8,
                        "backups": [backup_url],
                        "headers": {"User-Agent": "HomeTV/1.0"},
                    },
                    {
                        "id": "home-kids-2",
                        "name": "少儿专线",
                        "url": "https://tv.example.org/kids.m3u8",
                        "group": "少儿",
                    },
                ],
                "features": {"favoritesOnly": True, "search": False},
                "family": {
                    "blockedChannels": ["adult-1"],
                    "blockedCategories": ["成人"],
                    "blockedKeywords": ["深夜"],
                    "pinRequired": True,
                    "newPin": pin_hash,
                },
            },
        },
    )
    assert g2_resp.status_code == 201
    g2_id = g2_resp.json()["groupId"]
    # 管理端返回不应回传 pinHash 原文
    assert pin_hash not in g2_resp.text
    assert g2_resp.json()["overrides"]["family"]["hasPin"] is True

    # 登记两台设备并分别放入组 1 与组 2
    tv_a, dev_a = register_device()
    tv_b, dev_b = register_device()
    assert admin.put(f"{devices}/{dev_a}", json={"groupId": g1_id}).status_code == 200
    assert admin.put(f"{devices}/{dev_b}", json={"groupId": g2_id}).status_code == 200

    # 验证组 1 设备：覆盖默认台、elder/movies；未覆盖频道表、playback 及其他开关继承全局
    cfg_a = tv_a.get("/v1/config").json()["config"]
    assert cfg_a["defaultChannelId"] == ch_global_2["id"]
    assert [c["id"] for c in cfg_a["channels"]] == [
        ch_global_1["id"],
        ch_global_2["id"],
        ch_global_3["id"],
    ]
    assert cfg_a["playback"] == playback
    assert cfg_a["features"] == {
        "elder": True,
        "favoritesOnly": False,
        "movies": False,
        "series": True,
        "search": True,
    }

    # 验证组 2 设备：整表替换频道与受限线路、继承全局 playback、覆盖对应开关与 family（不下发 pinHash）
    cfg_b_resp = tv_b.get("/v1/config")
    cfg_b = cfg_b_resp.json()["config"]
    assert cfg_b["defaultChannelId"] == "home-hd-1"
    assert [c["id"] for c in cfg_b["channels"]] == ["home-hd-1", "home-kids-2"]
    assert cfg_b["channels"][0]["number"] == 8
    assert cfg_b["channels"][0]["lines"][0]["url"] == private_url
    assert cfg_b["channels"][0]["lines"][0]["headers"] == {"User-Agent": "HomeTV/1.0"}
    assert cfg_b["channels"][0]["lines"][1]["url"] == backup_url
    assert cfg_b["channels"][1]["number"] == 1
    assert cfg_b["playback"] == playback
    assert cfg_b["features"] == {
        "elder": False,
        "favoritesOnly": True,
        "movies": True,
        "series": True,
        "search": False,
    }
    assert cfg_b["family"] == {
        "blockedChannels": ["adult-1"],
        "blockedCategories": ["成人"],
        "blockedKeywords": ["深夜"],
        "pinRequired": True,
    }
    assert pin_hash not in cfg_b_resp.text

    # 公开 /config.json 必须完全隔离，不受任何分组配置或受限源污染
    public_after = (tmp_path / "public/config.json").read_text()
    assert public_after == public_before
    assert private_url not in public_after
    assert backup_url not in public_after
    assert pin_hash not in public_after
    assert "blockedCategories" not in public_after

    endpoint = "/v1/devices/settings"
    assert tv_b.post(endpoint, json={"currentPin": "0000"}).status_code == 403
    assert tv_b.post(endpoint, json={"currentPin": pin_hash}).json() == {"allowed": True}
    assert admin.put(f"{groups}/{g2_id}", json={"name": "改名"}).status_code == 403
    assert tv_b.get("/v1/config").json()["config"] == cfg_b
    assert admin.put(f"{devices}/{dev_b}", json={"enabled": False}).is_success
    assert tv_b.post(endpoint, json={"currentPin": pin_hash}).status_code == 403
    assert admin.put(f"{devices}/{dev_b}", json={"enabled": True}).is_success
    # 移组生效：将设备 A 从组 1 移到组 2，仅设备 A 变化，设备 B 不受影响
    assert admin.put(f"{devices}/{dev_a}", json={"groupId": g2_id}).status_code == 200
    assert tv_a.get("/v1/config").json()["config"]["defaultChannelId"] == "home-hd-1"
    assert tv_b.get("/v1/config").json()["config"]["defaultChannelId"] == "home-hd-1"

    # 将设备 B 移回全局默认组（groupId: None），仅设备 B 回到全局配置
    assert admin.put(f"{devices}/{dev_b}", json={"groupId": None}).status_code == 403
    assert admin.put(f"{devices}/{dev_b}", json={"groupId": None, "currentPin": pin_hash}).status_code == 200
    cfg_b_global = tv_b.get("/v1/config").json()["config"]
    assert cfg_b_global["defaultChannelId"] == ch_global_1["id"]
    assert [c["id"] for c in cfg_b_global["channels"]] == [
        ch_global_1["id"],
        ch_global_2["id"],
        ch_global_3["id"],
    ]
    assert tv_a.get("/v1/config").json()["config"]["defaultChannelId"] == "home-hd-1"

    # 删除组 2：仍在组 2 的设备 A 自动回到全局默认组
    assert admin.delete(f"{groups}/{g2_id}").status_code == 403
    assert admin.request("DELETE", f"{groups}/{g2_id}", json={"currentPin": pin_hash}).status_code == 204
    cfg_a_after_delete = tv_a.get("/v1/config").json()["config"]
    assert cfg_a_after_delete["defaultChannelId"] == ch_global_1["id"]
    assert [c["id"] for c in cfg_a_after_delete["channels"]] == [
        ch_global_1["id"],
        ch_global_2["id"],
        ch_global_3["id"],
    ]


def test_group_validation_and_global_republish_fallback(client):
    admin = login(TestClient(create_app()))
    ch1 = channel("央视综合")
    ch2 = channel("新闻频道")
    publish_global(admin, [ch1, ch2], ch1["id"])

    # 默认频道不存在于全局频道列表 -> 422
    bad_default = admin.post(
        groups,
        json={"name": "无效默认台", "overrides": {"defaultChannelId": "missing-id"}},
    )
    assert bad_default.status_code == 422

    # 覆盖频道列表但未覆盖 defaultChannelId 且全局默认台不在新列表中 -> 422
    bad_channels_no_default = admin.post(
        groups,
        json={
            "name": "缺少默认台",
            "overrides": {
                "channels": [
                    {
                        "id": "only-1",
                        "name": "专属台",
                        "url": "https://tv.example.org/only.m3u8",
                    }
                ]
            },
        },
    )
    assert bad_channels_no_default.status_code == 422

    # 非法协议 / 重复线路 / 重复频道 ID -> 422
    assert (
        admin.post(
            groups,
            json={
                "name": "非法协议",
                "overrides": {
                    "defaultChannelId": "x1",
                    "channels": [
                        {"id": "x1", "name": "非法", "url": "javascript://evil/1"}
                    ],
                },
            },
        ).status_code
        == 422
    )
    assert (
        admin.post(
            groups,
            json={
                "name": "重复线路",
                "overrides": {
                    "defaultChannelId": "x1",
                    "channels": [
                        {
                            "id": "x1",
                            "name": "重线",
                            "url": "https://tv.example.org/a.m3u8",
                            "backups": ["https://tv.example.org/a.m3u8"],
                        }
                    ],
                },
            },
        ).status_code
        == 422
    )

    # 合法创建分组，指定默认台为全局 ch2
    g = admin.post(
        groups,
        json={"name": "老人房", "overrides": {"defaultChannelId": ch2["id"]}},
    )
    assert g.status_code == 201
    gid = g.json()["groupId"]

    tv, dev_id = register_device()
    assert admin.put(f"{devices}/{dev_id}", json={"groupId": gid}).status_code == 200
    assert tv.get("/v1/config").json()["config"]["defaultChannelId"] == ch2["id"]

    # 管理员后来在全局删除了 ch2 并重新发布只剩 ch1：GET /v1/config 须安全兜底到有效默认台
    publish_global(admin, [ch1], ch1["id"])
    merged = tv.get("/v1/config").json()["config"]
    assert merged["defaultChannelId"] == ch1["id"]
    assert [c["id"] for c in merged["channels"]] == [ch1["id"]]


def test_legacy_devices_db_migrates_group_column(tmp_path, monkeypatch):
    import sqlite3

    monkeypatch.setenv("HOMETV_DATA", str(tmp_path))
    monkeypatch.setenv("ADMIN_PASSWORD", secrets.token_hex())
    monkeypatch.setenv("PUBLIC_ORIGINS", "https://tv.example.org")

    # 模拟 #15 旧版 devices.db（不含 groupId 列和 groups 表）
    with sqlite3.connect(tmp_path / "devices.db") as db:
        db.execute(
            """CREATE TABLE devices (
                deviceId TEXT PRIMARY KEY, installation TEXT UNIQUE,
                digest BLOB UNIQUE, enabled INTEGER DEFAULT 1)"""
        )
        db.execute("CREATE TABLE policy (id INTEGER PRIMARY KEY, capacity INTEGER, days INTEGER)")
        db.execute("INSERT INTO policy VALUES (1, NULL, 30)")
        db.execute(
            "INSERT INTO devices VALUES (?, ?, ?, 1)",
            (str(uuid.uuid4()), str(uuid.uuid4()), b"legacy-digest"),
        )

    admin = login(TestClient(create_app()))
    resp = admin.get(devices)
    assert resp.status_code == 200
    assert len(resp.json()["devices"]) == 1
    assert resp.json()["devices"][0]["groupId"] is None
    assert admin.get(groups).json() == {"groups": []}
