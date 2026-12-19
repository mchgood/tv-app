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
