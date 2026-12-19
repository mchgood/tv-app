import json
import time

import pytest
from fastapi.testclient import TestClient

from main import create_app
from test_admin import channel, channels, login, releases, root

health_api = root + "/health"
origin = "https://tv.example.org"


def _setup_env(tmp_path, monkeypatch):
    monkeypatch.setenv("HOMETV_DATA", str(tmp_path))
    monkeypatch.setenv("ADMIN_PASSWORD", "test-admin-password-16bytes")
    monkeypatch.setenv("PUBLIC_ORIGINS", origin)


def test_health_auth_and_probe_records_latency_and_resolution(tmp_path, monkeypatch):
    _setup_env(tmp_path, monkeypatch)

    def fake_probe(url):
        if url.endswith("/hd.m3u8"):
            return {
                "ok": True,
                "latencyMs": 85,
                "resolution": "1920x1080",
            }
        return {
            "ok": True,
            "latencyMs": 210,
            "resolution": None,
        }

    client = TestClient(create_app(probe=fake_probe))
    assert client.get(health_api).status_code == 401
    assert client.post(health_api + "/check").status_code == 401

    login(client)
    ch = dict(
        channel("综合台"),
        url=origin + "/hd.m3u8",
        backups=[origin + "/sd.ts"],
    )
    assert (
        client.put(
            channels,
            json={"version": 0, "channels": [ch], "defaultChannelId": ch["id"]},
        ).status_code
        == 200
    )

    before = client.get(health_api).json()
    assert before["probeSource"] == "server"
    assert before["summary"]["totalChannels"] == 1
    assert before["summary"]["totalLines"] == 2
    assert before["summary"]["unknownLines"] == 2
    assert [l["status"] for l in before["channels"][0]["lines"]] == [
        "unknown",
        "unknown",
    ]

    checked = client.post(health_api + "/check")
    assert checked.status_code == 200
    data = checked.json()
    assert data["probeSource"] == "server"
    assert data["summary"]["okLines"] == 2
    assert data["summary"]["failedLines"] == 0
    assert data["summary"]["degradedLines"] == 0
    assert data["lastCheckedAt"] is not None

    lines = data["channels"][0]["lines"]
    assert lines[0]["status"] == "ok"
    assert lines[0]["latencyMs"] == 85
    assert lines[0]["resolution"] == "1920x1080"
    assert lines[0]["probeSource"] == "server"
    assert lines[0]["checkedAt"] is not None
    assert lines[1]["status"] == "ok"
    assert lines[1]["latencyMs"] == 210
    assert lines[1]["resolution"] is None
    assert len(data["history"]) == 2


def test_public_line_degrades_after_threshold_and_recovers_on_publish(
    tmp_path, monkeypatch
):
    _setup_env(tmp_path, monkeypatch)
    states = {
        origin + "/primary.m3u8": {"ok": True, "latencyMs": 40, "resolution": "1920x1080"},
        origin + "/backup.m3u8": {"ok": True, "latencyMs": 90, "resolution": "1280x720"},
    }
    client = login(TestClient(create_app(probe=lambda url: states[url], degrade_threshold=2)))
    ch = dict(
        channel("新闻"),
        url=origin + "/primary.m3u8",
        backups=[origin + "/backup.m3u8"],
    )
    assert (
        client.put(
            channels,
            json={"version": 0, "channels": [ch], "defaultChannelId": ch["id"]},
        ).status_code
        == 200
    )

    # 初始检测正常，发布后主线路 priority=1，备用线路 priority=2。
    client.post(health_api + "/check")
    assert client.post(releases, json={"version": 1, "revision": 0}).status_code == 200
    config_file = tmp_path / "public/config.json"
    published = json.loads(config_file.read_bytes())["channels"][0]["lines"]
    assert [l["url"] for l in published] == [
        origin + "/primary.m3u8",
        origin + "/backup.m3u8",
    ]
    assert [l["priority"] for l in published] == [1, 2]

    # 连续失败 1 次未达阈值 2，不降级。
    states[origin + "/primary.m3u8"] = {"ok": False, "error": "连接超时"}
    first_fail = client.post(health_api + "/check").json()
    primary = first_fail["channels"][0]["lines"][0]
    assert primary["status"] == "failed"
    assert primary["consecutiveFailures"] == 1
    assert primary["degraded"] is False
    assert primary["effectivePriority"] == 1

    # 连续失败 2 次达到阈值，自动标记降级并下调发布优先级（保留原线路不删除）。
    second_fail = client.post(health_api + "/check").json()
    primary, backup = second_fail["channels"][0]["lines"]
    assert primary["consecutiveFailures"] == 2
    assert primary["degraded"] is True
    assert primary["effectivePriority"] == 2
    assert backup["effectivePriority"] == 1
    assert second_fail["summary"]["degradedLines"] == 1

    assert client.post(releases, json={"version": 1, "revision": 1}).status_code == 200
    published = json.loads(config_file.read_bytes())["channels"][0]["lines"]
    assert [l["url"] for l in published] == [
        origin + "/backup.m3u8",
        origin + "/primary.m3u8",
    ]
    assert [l["priority"] for l in published] == [1, 2]
    assert published[1]["id"] == ch["id"] + "-1"

    # 主线路探测恢复后自动清除降级标记，再次发布恢复原有优先级。
    states[origin + "/primary.m3u8"] = {
        "ok": True,
        "latencyMs": 35,
        "resolution": "1920x1080",
    }
    recovered = client.post(health_api + "/check").json()
    primary, backup = recovered["channels"][0]["lines"]
    assert primary["status"] == "ok"
    assert primary["consecutiveFailures"] == 0
    assert primary["degraded"] is False
    assert primary["effectivePriority"] == 1
    assert backup["effectivePriority"] == 2
    assert recovered["summary"]["degradedLines"] == 0

    assert client.post(releases, json={"version": 1, "revision": 2}).status_code == 200
    published = json.loads(config_file.read_bytes())["channels"][0]["lines"]
    assert [l["url"] for l in published] == [
        origin + "/primary.m3u8",
        origin + "/backup.m3u8",
    ]
    assert [l["priority"] for l in published] == [1, 2]


def test_family_only_lines_never_degraded_or_removed_when_server_unreachable(
    tmp_path, monkeypatch
):
    _setup_env(tmp_path, monkeypatch)
    monkeypatch.setenv("HEALTH_FAMILY_ONLY_ORIGINS", "https://lan.example.org")
    monkeypatch.setenv("PUBLIC_ORIGINS", f"{origin},https://lan.example.org")

    def unreachable_probe(url):
        if "public-ok" in url:
            return {"ok": True, "latencyMs": 55, "resolution": "1280x720"}
        return {"ok": False, "error": "连接超时"}

    client = login(TestClient(create_app(probe=unreachable_probe, degrade_threshold=2)))
    # 1. 频道级 familyOnly=True
    ch_family = dict(
        channel("家庭内网台"),
        url=origin + "/iptv-home.m3u8",
        backups=[origin + "/public-ok-1.m3u8"],
        familyOnly=True,
    )
    # 2. 线路级 familyOnlyUrls 与环境变量声明的家庭专属源
    ch_mixed = dict(
        channel("混合线路台"),
        url=origin + "/home-only-line.m3u8",
        backups=["https://lan.example.org/multicast.m3u8", origin + "/public-ok-2.m3u8"],
        familyOnlyUrls=[origin + "/home-only-line.m3u8"],
    )
    # 3. 通过健康面板接口手动切换家庭专属标记
    ch_manual = dict(
        channel("手动保护台"),
        url=origin + "/manual-home.m3u8",
        backups=[origin + "/public-ok-3.m3u8"],
    )

    assert (
        client.put(
            channels,
            json={
                "version": 0,
                "channels": [ch_family, ch_mixed, ch_manual],
                "defaultChannelId": ch_family["id"],
            },
        ).status_code
        == 200
    )

    # 先探测 3 次（超过降级阈值 2）
    for _ in range(3):
        result = client.post(health_api + "/check").json()

    # ch_family 主线不可达但不降级，提示服务端不可达（以电视端为准）
    fam_line = result["channels"][0]["lines"][0]
    assert fam_line["familyOnly"] is True
    assert fam_line["skipGlobalDisable"] is True
    assert fam_line["status"] == "failed"
    assert fam_line["degraded"] is False
    assert fam_line["effectivePriority"] == 1
    assert "服务端不可达" in fam_line["note"]
    assert "电视端" in fam_line["note"]

    # ch_mixed 两条家庭专属线路均不降级，优先级维持原序 1、2
    mix_lines = result["channels"][1]["lines"]
    assert mix_lines[0]["familyOnly"] is True
    assert mix_lines[0]["degraded"] is False
    assert mix_lines[0]["effectivePriority"] == 1
    assert mix_lines[1]["familyOnly"] is True
    assert mix_lines[1]["degraded"] is False
    assert mix_lines[1]["effectivePriority"] == 2

    # ch_manual 未标记时已被降级，通过接口标记为 familyOnly 后立即恢复不降级
    man_line_id = ch_manual["id"] + "-1"
    assert result["channels"][2]["lines"][0]["degraded"] is True
    updated = client.put(
        f"{health_api}/lines/{man_line_id}", json={"familyOnly": True}
    )
    assert updated.status_code == 200
    man_line = updated.json()["channels"][2]["lines"][0]
    assert man_line["familyOnly"] is True
    assert man_line["degraded"] is False
    assert man_line["effectivePriority"] == 1
    assert "服务端不可达" in man_line["note"]

    # 发布公开配置：所有家庭专属线路均保留且排在原优先级，未被停用或删出配置
    assert client.post(releases, json={"version": 1, "revision": 0}).status_code == 200
    published_channels = json.loads((tmp_path / "public/config.json").read_bytes())[
        "channels"
    ]
    assert len(published_channels) == 3
    assert published_channels[0]["lines"][0]["url"] == origin + "/iptv-home.m3u8"
    assert published_channels[0]["lines"][0]["priority"] == 1
    assert [l["url"] for l in published_channels[1]["lines"][:2]] == [
        origin + "/home-only-line.m3u8",
        "https://lan.example.org/multicast.m3u8",
    ]
    assert published_channels[2]["lines"][0]["url"] == origin + "/manual-home.m3u8"
    assert published_channels[2]["lines"][0]["priority"] == 1


def test_probe_isolation_sanitization_and_real_hls_resolution(tmp_path, monkeypatch):
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    from threading import Thread

    from catalog import Catalog
    from health import health_summary, probe_url

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/master.m3u8":
                body = (
                    "#EXTM3U\n"
                    "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720\n"
                    "720p.m3u8\n"
                    "#EXT-X-STREAM-INF:BANDWIDTH=4800000,RESOLUTION=1920x1080\n"
                    "1080p.m3u8\n"
                ).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.apple.mpegurl")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            elif self.path == "/redirect.m3u8":
                self.send_response(302)
                self.send_header("Location", "/master.m3u8")
                self.end_headers()
            else:
                self.send_response(503)
                self.end_headers()

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    port = server.server_address[1]
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    local_origin = f"http://127.0.0.1:{port}"
    try:
        monkeypatch.setenv("HOMETV_DATA", str(tmp_path))
        monkeypatch.setenv("ADMIN_PASSWORD", "test-admin-password-16bytes")
        monkeypatch.setenv("PUBLIC_ORIGINS", local_origin)

        # 默认 probe_url 真实解析回环 HLS master playlist 分辨率并拒绝未获准来源和跳转
        ok_res = probe_url(local_origin + "/master.m3u8")
        assert ok_res.ok is True
        assert ok_res.resolution == "1920x1080"
        assert ok_res.latency_ms is not None and ok_res.latency_ms >= 0

        redir_res = probe_url(local_origin + "/redirect.m3u8")
        assert redir_res.ok is False
        assert "跳转" in redir_res.error

        denied_res = probe_url("https://unapproved.invalid/live.m3u8")
        assert denied_res.ok is False
        assert "未获准" in denied_res.error

        # 故障隔离 + 错误脱敏：第一条抛异常含凭据与地址，不影响第二条正常探测
        def flaky_probe(url):
            if url.endswith("/bad.m3u8"):
                raise RuntimeError(
                    "failed https://secret.invalid/x?token=abc123456 on 10.0.0.8"
                )
            if url.endswith("/timeout.m3u8"):
                raise TimeoutError("timed out")
            return probe_url(url)

        client = login(TestClient(create_app(probe=flaky_probe)))
        ch = dict(
            channel("测试台"),
            url=local_origin + "/bad.m3u8",
            backups=[local_origin + "/timeout.m3u8", local_origin + "/master.m3u8"],
        )
        assert (
            client.put(
                channels,
                json={"version": 0, "channels": [ch], "defaultChannelId": ch["id"]},
            ).status_code
            == 200
        )
        checked = client.post(health_api + "/check").json()
        lines = checked["channels"][0]["lines"]
        assert lines[0]["status"] == "failed"
        assert "secret.invalid" not in lines[0]["error"]
        assert "abc123456" not in lines[0]["error"]
        assert "10.0.0.8" not in lines[0]["error"]
        assert lines[1]["status"] == "failed"
        assert "超时" in lines[1]["error"]
        assert lines[2]["status"] == "ok"
        assert lines[2]["resolution"] == "1920x1080"

        # 供 #17 家庭概览复用的 health_summary
        summary = health_summary(Catalog(tmp_path))
        assert summary["probeSource"] == "server"
        assert summary["totalChannels"] == 1
        assert summary["totalLines"] == 3
        assert summary["okLines"] == 1
        assert summary["failedLines"] == 2
        assert summary["lastCheckedAt"] is not None
    finally:
        server.shutdown()
        server.server_close()


def test_scheduled_background_health_check_does_not_block_live_config(
    tmp_path, monkeypatch
):
    _setup_env(tmp_path, monkeypatch)
    calls = []

    def controlled_probe(url):
        calls.append(url)
        return {"ok": True, "latencyMs": 42, "resolution": "1280x720"}

    app = create_app(
        probe=controlled_probe,
        health_enabled=True,
        health_interval=0.05,
    )
    with TestClient(app) as client:
        login(client)
        ch = dict(channel("定时台"), url=origin + "/auto.m3u8")
        assert (
            client.put(
                channels,
                json={"version": 0, "channels": [ch], "defaultChannelId": ch["id"]},
            ).status_code
            == 200
        )
        assert (
            client.post(releases, json={"version": 1, "revision": 0}).status_code == 200
        )
        for _ in range(100):
            data = client.get(health_api).json()
            if data["summary"]["okLines"] == 1 and len(calls) >= 2:
                break
            time.sleep(0.02)
        else:
            pytest.fail("定时后台健康检测未按预期执行")

        assert data["scheduledEnabled"] is True
        assert data["channels"][0]["lines"][0]["resolution"] == "1280x720"
        # 已发布静态配置仍正常可读
        published = json.loads((tmp_path / "public/config.json").read_bytes())
        assert published["channels"][0]["lines"][0]["url"] == origin + "/auto.m3u8"


def test_single_channel_check_validation_and_non_blocking_concurrency(
    tmp_path, monkeypatch
):
    from threading import Event, Thread

    _setup_env(tmp_path, monkeypatch)
    entered = Event()
    release = Event()

    def slow_probe(url):
        if url.endswith("/slow.m3u8"):
            entered.set()
            release.wait(timeout=3)
        return {"ok": True, "latencyMs": 60, "resolution": "1920x1080"}

    app = create_app(probe=slow_probe)
    client = login(TestClient(app))
    ch_a = dict(channel("甲台"), url=origin + "/slow.m3u8", skipGlobalDisable=True)
    ch_b = dict(channel("乙台"), url=origin + "/fast.m3u8")

    # 非法 familyOnlyUrls（不属于当前频道）应返回 422
    bad = dict(ch_b, familyOnlyUrls=[origin + "/other.m3u8"])
    assert (
        client.put(
            channels,
            json={"version": 0, "channels": [bad], "defaultChannelId": bad["id"]},
        ).status_code
        == 422
    )

    assert (
        client.put(
            channels,
            json={
                "version": 0,
                "channels": [ch_a, ch_b],
                "defaultChannelId": ch_a["id"],
            },
        ).status_code
        == 200
    )

    # 未知频道/线路 404
    assert (
        client.post(health_api + "/check", json={"channelId": "0" * 32}).status_code
        == 404
    )
    assert (
        client.put(
            f"{health_api}/lines/{'0' * 32}-1", json={"familyOnly": True}
        ).status_code
        == 404
    )

    # 仅检测乙台，甲台保持 unknown
    only_b = client.post(health_api + "/check", json={"channelId": ch_b["id"]}).json()
    assert only_b["channels"][0]["lines"][0]["status"] == "unknown"
    assert only_b["channels"][0]["lines"][0]["skipGlobalDisable"] is True
    assert only_b["channels"][1]["lines"][0]["status"] == "ok"

    # 慢探测进行中：并发再次检测返回 409，但配置发布完全不被阻塞
    worker_status = []

    def run_slow():
        res = client.post(health_api + "/check", json={"channelId": ch_a["id"]})
        worker_status.append(res.status_code)

    t = Thread(target=run_slow)
    t.start()
    assert entered.wait(timeout=2)
    try:
        assert client.post(health_api + "/check").status_code == 409
        assert (
            client.post(releases, json={"version": 1, "revision": 0}).status_code == 200
        )
    finally:
        release.set()
        t.join(timeout=3)
    assert worker_status == [200]


