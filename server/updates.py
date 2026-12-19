import hashlib
import json
import shutil
import tempfile
import zipfile
from threading import Lock
from pathlib import Path

from fastapi import Form, HTTPException, UploadFile
from fastapi.responses import FileResponse


def register_updates(app, protected, root: Path):
    lock = Lock()
    root.mkdir(exist_ok=True)

    def current():
        return max((int(p.name) for p in root.iterdir() if p.name.isdecimal()), default=0)

    @app.get("/v1/updates/latest")
    def latest():
        version = current()
        if not version:
            raise HTTPException(404, "尚未发布应用")
        return json.loads((root / str(version) / "release.json").read_text())

    @app.get("/v1/updates/{version}.apk")
    def download(version: int):
        path = root / str(version) / "app.apk"
        if not path.is_file():
            raise HTTPException(404, "版本不存在")
        return FileResponse(path, media_type="application/vnd.android.package-archive")

    @protected.post("/updates")
    def publish(
        apk: UploadFile,
        versionCode: int = Form(gt=0, le=2100000000),
        versionName: str = Form(max_length=64),
        notes: str = Form(max_length=1000),
        mode: str = Form("recommended"),
        critical: bool = Form(False),
    ):
        if mode not in ("silent", "recommended", "required") or (mode == "required" and not critical):
            raise HTTPException(422, "仅重大兼容或安全问题可强制更新")
        if not versionName.strip() or not notes.strip() or not 0 < apk.size <= 100 * 1024**2:
            raise HTTPException(422, "请填写版本、说明并上传不超过 100 MiB 的 APK")
        try:
            with zipfile.ZipFile(apk.file) as archive:
                archive.getinfo("AndroidManifest.xml")
                archive.getinfo("classes.dex")
        except (KeyError, zipfile.BadZipFile):
            raise HTTPException(422, "安装包格式错误")
        apk.file.seek(0)
        with tempfile.TemporaryDirectory(dir=root) as temp:
            package = Path(temp) / "app.apk"
            with package.open("wb") as output:
                shutil.copyfileobj(apk.file, output)
            with package.open("rb") as source:
                digest = hashlib.file_digest(source, "sha256").hexdigest()
            release = dict(versionCode=versionCode, versionName=versionName.strip(),
                           notes=notes.strip(), mode=mode, sha256=digest, size=package.stat().st_size)
            (Path(temp) / "release.json").write_text(json.dumps(release))
            # 同一文件系统内整体发布，读取端不会看到半个版本。
            with lock:
                if versionCode <= current():
                    raise HTTPException(409, "版本号必须高于已发布版本")
                Path(temp).rename(root / str(versionCode))
            return release
