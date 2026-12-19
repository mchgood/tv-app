import json

import pytest
from test_admin import channels, client, login, releases, root

api = root + "/subscriptions"
origin = "https://tv.example.org"


@pytest.mark.parametrize(
    "text",
    [
        f'#EXTM3U\n#EXTINF:-1 tvg-logo="{origin}/logo",CCTV-1\n{origin}/a\n#EXTINF:-1,CCTV 1\n{origin}/b',
        f"综合,#genre#\nCCTV-1,{origin}/a\nCCTV 1,{origin}/b",
        json.dumps(
            {
                "channels": [
                    {
                        "name": "CCTV-1",
                        "logo": origin + "/logo",
                        "urls": [origin + "/a", origin + "/b"],
                    }
                ]
            }
        ),
    ],
)
def test_preview_and_publish(client, tmp_path, text):
    body = dict(text=text + "\n", version=0)
    assert client.post(api + "/preview", json=body).status_code == 401
    login(client)
    preview = client.post(api + "/preview", json=body).json()
    assert preview["duplicates"] == 1
    assert preview["channels"][0]["name"] == "CCTV-1"
    assert client.get(channels).json()["channels"] == []
    body.update(digest=preview["digest"], public=True)
    assert client.post(api + "/apply", json=body).status_code == 200
    assert client.post(api + "/apply", json=body).status_code == 409
    assert client.post(releases, json=dict(version=1, revision=0)).status_code == 200
    data = json.loads((tmp_path / "public/config.json").read_bytes())
    (item,) = data["channels"]
    assert item["id"] == data["defaultChannelId"]
    assert [line["url"] for line in item["lines"]] == [origin + "/a", origin + "/b"]
    if "logo" in text:
        assert item["logo"] == origin + "/logo"
    else:
        assert item["group"] == "综合"


def test_only_approved_feeds(client, monkeypatch):
    monkeypatch.setenv(
        "SUBSCRIPTION_FEEDS",
        json.dumps(
            {"测试": {"url": "https://feed.example.org/list", "ip": "127.0.0.1"}}
        ),
    )
    login(client)
    for source in ("https://unknown.invalid/feed", "测试"):
        response = client.post(api + "/preview", json=dict(version=0, source=source))
        assert response.status_code == 422
        assert "未批准" in response.json()["message"]
    assert (
        client.post(
            api + "/preview",
            json=dict(version=0, text="新闻,https://unknown.invalid/a"),
        ).status_code
        == 422
    )


def test_scheduled_refresh(client, tmp_path, monkeypatch):
    import time

    from fastapi.testclient import TestClient
    from main import create_app
    from test_admin import channel

    monkeypatch.setenv(
        "SUBSCRIPTION_FEEDS",
        json.dumps(
            {"综合": {"url": "https://feed.example.org/list", "ip": "93.184.216.34"}}
        ),
    )

    def transport(host, path, ip):
        assert (host, path, ip) == ("feed.example.org", "/list", "93.184.216.34")
        if isinstance(content, Exception):
            raise content
        return content

    content = f"新闻,{origin}/a\n体育,{origin}/b"
    body = dict(source="综合", version=0)
    first = login(TestClient(create_app(transport=transport)))
    result = first.post(api + "/preview", json=body).json()
    body.update(public=True, digest=result["digest"])
    original = content
    content = f"变更,{origin}/changed"
    assert first.post(api + "/apply", json=body).status_code == 409
    assert first.get(api).json()[0]["active"] is False
    content = original
    draft = first.post(api + "/apply", json=body).json()
    news, sports = draft["channels"]
    news["name"] = "早间"
    manual = channel()
    edited = dict(
        version=1, channels=[sports, manual, news], defaultChannelId=manual["id"]
    )
    assert first.put(channels, json=edited).status_code == 200
    assert first.post(releases, json=dict(version=2, revision=0)).status_code == 200
    file = tmp_path / "public/config.json"
    before = file.read_bytes()
    content = f"新闻,{origin}/new\n体育,{origin}/b"
    with TestClient(create_app(transport=transport, interval=0.05)) as running:
        login(running)

        def wait_for(predicate):
            for _ in range(100):
                status = running.get(api).json()[0]
                if predicate(status):
                    return
                time.sleep(0.02)
            pytest.fail("未收到预期刷新状态")

        wait_for(lambda s: s["runs"] >= 2)
        state = running.get(channels).json()
        news["url"] = origin + "/new"
        assert state == dict(edited, version=3, revision=1)
        for content, message in [(TimeoutError(), "超时"), ("无效", "格式")]:
            wait_for(lambda s, message=message: message in s["error"])
            assert running.get(channels).json() == state
            assert file.read_bytes() == before


def test_reject_hidden_unapproved_logo(client):
    login(client)
    text = json.dumps(
        [
            {"name": "新闻", "url": origin + "/a", "logo": origin + "/logo"},
            {
                "name": "新闻",
                "url": origin + "/b",
                "logo": "https://unknown.invalid/logo",
            },
        ]
    )
    assert (
        client.post(api + "/preview", json={"version": 0, "text": text}).status_code
        == 422
    )
