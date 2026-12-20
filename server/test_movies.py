import json
from test_admin import channel, channels, client, login, releases, root

path = root + "/catalogs"


def test_movie_publish(client, tmp_path):
    assert client.get(path).status_code == 401
    login(client)
    live = channel()
    client.put(
        channels, json=dict(version=0, channels=[live], defaultChannelId=live["id"])
    )
    rows = [
        dict(channel(kind), kind=kind, enabled=kind == "json")
        for kind in ["json", "cms"]
    ]
    assert client.put(path, json=dict(version=1, catalogs=rows)).status_code == 200
    assert client.get(path).json()["catalogs"] == rows
    assert client.post(releases, json=dict(version=1, revision=0)).status_code == 409
    client.post(releases, json=dict(version=2, revision=0)).raise_for_status()
    published = json.loads((tmp_path / "public/config.json").read_bytes())
    assert published["catalogs"] == [
        dict(id=rows[0]["id"], name="json", endpoint=rows[0]["url"], type="json")
    ]
    assert client.put(path, json=dict(version=2, catalogs=[])).status_code == 200
    assert client.get(path).json()["catalogs"] == []
    client.post(
        releases + "/1/rollback", json=dict(version=3, revision=1)
    ).raise_for_status()
    assert client.get(path).json()["catalogs"] == rows


def test_probe(client, monkeypatch):
    import threading
    from http.server import BaseHTTPRequestHandler, HTTPServer

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.end_headers()
            if self.path == "/cms?ac=detail":
                self.wfile.write(b'{"list":[]}')
            else:
                self.wfile.write(b"<script>")

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            origin = f"http://127.0.0.1:{server.server_port}"
            monkeypatch.setenv("PUBLIC_ORIGINS", origin)
            login(client)
            row = dict(channel(), kind="cms", enabled=True, url=origin + "/cms")

            def probe(url):
                return client.post(path + "/check", json=dict(row, url=url)).status_code

            assert probe(row["url"]) == 200
            assert probe(origin + "/bad") == 502
            assert probe(origin + "/cms?token=x") == 422
            assert probe("https://other.invalid/cms") == 422
        finally:
            server.shutdown()


def test_libretv_preview(client, tmp_path):
    origin = "https://tv.example.org"
    body = dict(version=0, text=json.dumps(dict(
        sources=[
            dict(url=origin + "/a", detail=origin, name="甲"),
            dict(url=origin + "/a/"),
            dict(url=origin + "/adult", isAdult=True),
            dict(url=origin + "/bad?token=private"),
            dict(url="https://other.invalid/vod"),
        ],
        sites=[
            dict(api=origin + "/api.php/provide/vod"),
            dict(api=origin + "/b", type=1, searchable=0),
            dict(api=origin + "/c", type=3),
        ],
        liveSources=[dict(url=origin + "/live.m3u")],
    )))
    preview = path + "/preview"
    assert client.post(preview, json=body).status_code == 401
    login(client)
    result = client.post(preview, json=body)
    assert result.status_code == 200
    assert "private" not in result.text
    assert result.json()["skipped"] == dict(
        duplicate=1, unsupported=3, blocked=1, unapproved=1, live=1
    )
    entries = result.json()["items"]
    assert [item["name"] for item in entries] == ["甲", "tv.example.org"]
    assert client.get(path).json() == dict(version=0, catalogs=[])
    row = channel() | entries[0] | dict(kind="cms", enabled=False)
    client.put(path, json=dict(version=0, catalogs=[row])).raise_for_status()
    assert client.post(preview, json=body).status_code == 409
    result = client.post(preview, json=dict(body, version=1)).json()
    assert result["items"] == entries[1:]
    assert result["skipped"]["duplicate"] == 2
    assert not (tmp_path / "public/config.json").exists()


def test_catalog_feed_preview(client, monkeypatch):
    import subscriptions

    login(client)
    preview = path + "/preview"
    for text in ("{}", "null", "bad", '{"sources":42}'):
        assert client.post(preview, json=dict(text=text, version=0)).status_code == 422
    body = dict(version=0, source="测试订阅")
    assert client.post(preview, json=body).status_code == 422
    monkeypatch.setenv("SUBSCRIPTION_FEEDS", json.dumps({
        "测试订阅": dict(url="https://feed.example.org/list", ip="1.1.1.1")
    }))
    monkeypatch.setattr(subscriptions, "download", lambda *args: '[{"url":"https://tv.example.org/test"}]')
    assert len(client.post(preview, json=body).json()["items"]) == 1
    assert client.post(preview, json=dict(body, text="[]")).status_code == 422
