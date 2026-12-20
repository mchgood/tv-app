import os
import secrets
import time
from contextlib import AsyncExitStack, asynccontextmanager
from pathlib import Path

import health
import subscriptions
from fastapi import APIRouter, Depends, FastAPI, HTTPException
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, SecretStr

from catalog import Catalog, Draft, Release
from dashboard import register_dashboard
from devices import mount_devices
from diagnostics import mount_diagnostics
from movies import register_movies
from source_feeds import SourceFeeds
from updates import register_updates


class Login(BaseModel):
    password: SecretStr


def create_app(
    *,
    transport=subscriptions.download,
    interval=3600,
    probe=None,
    health_interval=None,
    health_enabled=None,
    degrade_threshold=None,
):
    password = os.environ["ADMIN_PASSWORD"].encode()
    if len(password) < 16:
        raise RuntimeError("请设置至少 16 字节的维护密码")
    catalog = Catalog(Path(os.environ["HOMETV_DATA"]))
    feeds = subscriptions.Subscriptions(catalog, transport, interval)
    sources = SourceFeeds(catalog)
    monitor = health.HealthMonitor(
        catalog,
        probe=probe,
        interval=health_interval,
        enabled=health_enabled,
        degrade_threshold=degrade_threshold,
    )

    @asynccontextmanager
    async def lifespan(app):
        async with AsyncExitStack() as stack:
            await stack.enter_async_context(feeds.lifespan(app))
            await stack.enter_async_context(sources.lifespan())
            await stack.enter_async_context(monitor.lifespan(app))
            yield

    app = FastAPI(
        lifespan=lifespan,
        title="家视维护后台",
        docs_url=None,
        redoc_url=None,
        openapi_url="/v1/openapi.json",
    )
    sessions = {}
    api = APIRouter(prefix="/v1/admin")

    @app.exception_handler(HTTPException)
    async def error(request, exc):
        return JSONResponse(
            {
                "code": str(exc.status_code),
                "message": exc.detail,
                "retryable": exc.status_code >= 500,
            },
            status_code=exc.status_code,
        )

    @app.exception_handler(RequestValidationError)
    async def invalid(request, exc):
        if request.url.path.startswith("/v1/admin/groups"):
            return await error(request, HTTPException(422, "请检查家庭分组名称及覆盖配置"))
        if request.url.path == "/v1/admin/updates":
            return await error(request, HTTPException(422, "请检查应用版本号、名称、更新说明和安装包"))
        if request.url.path.startswith(("/v1/devices", "/v1/admin/devices")):
            return await error(request, HTTPException(422, "请检查设备编号、上限及宽限期"))
        if request.url.path.startswith(("/v1/diagnostics", "/v1/admin/diagnostics")):
            return await error(request, HTTPException(422, "诊断字段不符合白名单规范"))
        if request.url.path.startswith("/v1/admin/health"):
            return await error(request, HTTPException(422, "请检查健康检测参数"))
        return await error(request, HTTPException(422, "请检查频道信息及公开播放地址"))

    def authenticate(
        auth: HTTPAuthorizationCredentials | None = Depends(
            HTTPBearer(auto_error=False)
        ),
    ):
        if not auth or sessions.get(auth.credentials, 0) <= time.monotonic():
            raise HTTPException(401, "请重新登录")
        return auth.credentials

    @api.post("/login")
    async def login(body: Login):
        if not secrets.compare_digest(
            body.password.get_secret_value().encode(), password
        ):
            raise HTTPException(401, "维护密码错误")
        token = secrets.token_urlsafe(32)
        if len(sessions) >= 32:
            sessions.pop(next(iter(sessions)))
        sessions[token] = time.monotonic() + 28800
        return {"token": token}

    @api.post("/logout", status_code=204)
    async def logout(token: str = Depends(authenticate)):
        sessions.pop(token, None)

    protected = APIRouter(dependencies=[Depends(authenticate)])

    @protected.get("/channels")
    def draft():
        with catalog.transaction() as db:
            return catalog.state(catalog.read(db))

    @protected.put("/channels")
    def save(body: Draft):
        return catalog.save(body)

    @protected.post("/releases")
    def publish(body: Release):
        return catalog.publish(body)

    register_movies(protected, catalog)
    sources.register(protected)

    @protected.get("/releases")
    def history():
        return catalog.history()

    @protected.post("/releases/{revision}/rollback")
    def rollback(revision: int, body: Release):
        return catalog.publish(body, restore=revision)

    data_dir = Path(os.environ["HOMETV_DATA"])
    register_updates(app, protected, data_dir / "updates")
    protected.include_router(feeds.router)
    protected.include_router(monitor.router)
    mount_devices(app, protected, data_dir)
    mount_diagnostics(app, protected, data_dir)
    register_dashboard(protected, catalog, feeds, monitor, data_dir)
    api.include_router(protected)
    app.include_router(api)
    return app
