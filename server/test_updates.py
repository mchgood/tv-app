import hashlib
import io
import zipfile

from fastapi.testclient import TestClient

from main import create_app
from test_admin import client, login


def test_publish_update(client):
    endpoint = "/v1/admin/updates"
    latest = "/v1/updates/latest"
    package = io.BytesIO()
    with zipfile.ZipFile(package, "w") as archive:
        archive.writestr("AndroidManifest.xml", b"test")
        archive.writestr("classes.dex", b"test")
    apk = package.getvalue()
    files = {"apk": ("test.apk", apk)}
    data = {"versionCode": 2, "versionName": "1.2", "notes": "改善换台"}
    assert client.get(latest).status_code == 404
    assert client.post(endpoint, data=data, files=files).status_code == 401
    result = login(client).post(endpoint, data=data, files=files)
    assert result.status_code == 200
    public = TestClient(create_app())
    assert public.get(latest).json() == result.json() == {
        **data, "mode": "recommended", "sha256": hashlib.sha256(apk).hexdigest(),
        "size": len(apk),
    }
    assert public.get("/v1/updates/2.apk").content == apk
    data.update(versionCode=3, mode="required")
    assert client.post(endpoint, data=data, files=files).status_code == 422
    data["critical"] = "true"
    assert client.post(endpoint, data=data, files={"apk": ("bad.apk", b"bad")}).status_code == 422
    assert public.get(latest).json()["versionCode"] == 2
    assert client.post(endpoint, data=data, files=files).json()["mode"] == "required"
    assert client.post(endpoint, data=data, files=files).status_code == 409
    data.update(versionCode=4, mode="silent")
    assert client.post(endpoint, data=data, files=files).json()["mode"] == "silent"


def test_update_validation_message(client):
    response = login(client).post("/v1/admin/updates", data={"versionCode": -1})
    assert response.status_code == 422
    assert "应用" in response.json()["message"]
