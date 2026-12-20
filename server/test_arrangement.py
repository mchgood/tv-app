import json
from test_admin import client, login, channel, channels, releases


def test_arrange_and_rollback(client, tmp_path):
    login(client)
    a = dict(
        channel(),
        group="纪录",
        number=23,
        logo="https://tv.example.org/a.png",
        backups=["https://tv.example.org/b.ts"],
    )
    draft = dict(
        version=0,
        defaultChannelId=a["id"],
        channels=[a, channel("新闻")],
        playback=dict(firstFrameMs=4000, stallMs=9000, retryMs=6000),
    )
    assert client.put(channels, json=draft).status_code == 200
    path = tmp_path / "public/config.json"
    assert client.post(releases, json=dict(version=1, revision=0)).status_code == 200
    first = json.loads(path.read_bytes())
    c = first["channels"][0]
    assert (c["number"], c["group"], c["logo"]) == (23, "纪录", a["logo"])
    assert first["playback"] == draft["playback"]
    assert [l["priority"] for l in c["lines"]] == [1, 2]
    assert c["lines"][1]["url"] == a["backups"][0]
    draft["channels"].reverse()
    assert client.put(channels, json=dict(draft, version=1)).status_code == 200
    assert client.post(releases, json=dict(version=2, revision=1)).status_code == 200
    assert json.loads(path.read_bytes())["channels"][1]["number"] == 23
    assert [x["revision"] for x in client.get(releases).json()] == [2, 1]
    url = releases + "/1/rollback"
    assert client.post(url, json=dict(version=2, revision=1)).status_code == 409
    assert client.post(url, json=dict(version=2, revision=2)).status_code == 200
    assert json.loads(path.read_bytes()) == dict(first, revision=3)
    assert client.get(channels).json()["channels"][0]["id"] == a["id"]


def test_invalid_arrangements(client):
    login(client)
    a = channel()
    for changes in (
        dict(backups=["https://unknown.invalid/a"]),
        dict(logo="https://tv.example.org/a?secret"),
        dict(backups=[a["url"]]),
        dict(number=9),
    ):
        body = dict(
            version=0,
            defaultChannelId=a["id"],
            channels=[dict(a, **changes), dict(channel(), number=9)],
        )
        assert client.put(channels, json=body).status_code == 422
    assert (
        client.put(
            channels,
            json=dict(
                version=0,
                defaultChannelId=a["id"],
                channels=[a],
                playback={"firstFrameMs": 1},
            ),
        ).status_code
        == 422
    )
