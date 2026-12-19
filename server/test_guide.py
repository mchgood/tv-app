import json

from test_admin import channel, channels, client, login, releases


def test_publish_guide(client, tmp_path):
    c = channel()
    row = dict(
        channelId=c["id"],
        title="晨间",
        start=1800000000,
        end=1800003600,
        replayUrl="https://tv.example.org/archive.m3u8",
    )
    data = dict(version=0, channels=[c], defaultChannelId=c["id"], guide=[row])
    login(client)
    assert client.put(channels, json=data).status_code == 200
    assert client.get(channels).json()["guide"] == [row]
    assert client.post(releases, json=dict(version=1, revision=0)).status_code == 200
    assert json.loads((tmp_path / "public/config.json").read_bytes())["guide"] == [row]


def test_invalid_guide(client):
    login(client)
    c = channel()
    row = dict(channelId=c["id"], title="新闻", start=100, end=200)
    for rows in [
        [row, row],
        [dict(row, end=90)],
        [dict(row, channelId="missing")],
        [dict(row, replayUrl="https://other.invalid/a")],
        [dict(row, replayUrl="https://tv.example.org/a?q=1")],
    ]:
        data = dict(version=0, channels=[c], defaultChannelId=c["id"], guide=rows)
        assert client.put(channels, json=data).status_code == 422


def test_preserve_policy_and_guide_for_older_editors(client):
    login(client)
    c = channel()
    body = dict(channels=[c], defaultChannelId=c["id"])
    policy = dict(firstFrameMs=4500, stallMs=9000, retryMs=30000)
    rows = [dict(channelId=c["id"], title="新闻", start=100, end=200)]
    assert (
        client.put(channels, json=dict(body, version=0, playback=policy)).status_code
        == 200
    )
    result = client.put(channels, json=dict(body, version=1, guide=rows)).json()
    assert result["playback"] == policy
    assert client.put(channels, json=dict(body, version=2)).json()["guide"] == rows
    assert (
        "guide" not in client.put(channels, json=dict(body, version=3, guide=[])).json()
    )
