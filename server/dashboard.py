"""管理后台家庭概览：实时聚合设备、播放源健康、订阅、片库与发布状态。"""

import json
import sqlite3
import time
from contextlib import closing
from pathlib import Path

import health
from movies import read_sources

DEFAULT_GRACE_DAYS = 30
NEAR_LIMIT_RATIO = 0.8
MAX_RECENT_FAILURES = 10


def _default_devices() -> dict:
    return {
        "total": 0,
        "enabled": 0,
        "disabled": 0,
        "limit": None,
        "graceDays": DEFAULT_GRACE_DAYS,
        "nearLimit": False,
        "atLimit": False,
        "capacityStatus": "unlimited",
    }


def _default_sources() -> dict:
    return {
        "probeSource": health.PROBE_SOURCE,
        "probeNotice": health.PROBE_NOTICE,
        "totalChannels": 0,
        "totalLines": 0,
        "okLines": 0,
        "failedLines": 0,
        "unknownLines": 0,
        "degradedLines": 0,
        "familyOnlyLines": 0,
        "lastCheckedAt": None,
        "recentFailures": [],
    }


def _default_subscriptions() -> dict:
    return {
        "configured": 0,
        "active": 0,
        "failed": 0,
        "failedItems": [],
    }


def _default_catalogs() -> dict:
    return {
        "configured": 0,
        "enabled": 0,
        "disabled": 0,
    }


def _default_release() -> dict:
    return {
        "revision": 0,
        "draftVersion": 0,
        "draftChannelCount": 0,
        "publishedChannelCount": 0,
        "hasUnpublishedChanges": False,
        "appUpdate": None,
    }


def _capacity_state(total: int, limit: int | None) -> tuple[bool, bool, str]:
    if limit is None:
        return False, False, "unlimited"
    if limit == 0 or total >= limit:
        return False, True, "at_limit"
    if total >= limit * NEAR_LIMIT_RATIO:
        return True, False, "near_limit"
    return False, False, "normal"


def _collect_devices(data_dir: Path) -> dict:
    db_path = data_dir / "devices.db"
    if not db_path.exists():
        return _default_devices()
    with closing(sqlite3.connect(db_path)) as db:
        db.row_factory = sqlite3.Row
        row = db.execute("SELECT capacity, days FROM policy WHERE id=1").fetchone()
        limit = row["capacity"] if row else None
        grace_days = row["days"] if row and row["days"] is not None else DEFAULT_GRACE_DAYS
        counts = db.execute(
            """SELECT
                   COUNT(*) AS total,
                   COALESCE(SUM(CASE WHEN enabled != 0 THEN 1 ELSE 0 END), 0) AS enabled,
                   COALESCE(SUM(CASE WHEN enabled = 0 THEN 1 ELSE 0 END), 0) AS disabled
               FROM devices"""
        ).fetchone()
        total = int(counts["total"]) if counts else 0
        enabled = int(counts["enabled"]) if counts else 0
        disabled = int(counts["disabled"]) if counts else 0
    near_limit, at_limit, capacity_status = _capacity_state(total, limit)
    return {
        "total": total,
        "enabled": enabled,
        "disabled": disabled,
        "limit": limit,
        "graceDays": int(grace_days),
        "nearLimit": near_limit,
        "atLimit": at_limit,
        "capacityStatus": capacity_status,
    }


def _collect_sources(catalog, monitor) -> dict:
    recent_failures: list[dict] = []
    if monitor is not None:
        snapshot = monitor.status()
        summary = snapshot.get("summary") or {}
        for ch in snapshot.get("channels", []):
            for line in ch.get("lines", []):
                if line.get("status") == "failed" or line.get("degraded"):
                    recent_failures.append(
                        {
                            "channelId": ch["channelId"],
                            "channelName": ch["name"],
                            "lineId": line["lineId"],
                            "status": line["status"],
                            "degraded": bool(line.get("degraded")),
                            "familyOnly": bool(line.get("familyOnly")),
                            "error": health.sanitize_error(line.get("error") or ""),
                            "note": line.get("note") or "",
                            "checkedAt": line.get("checkedAt"),
                        }
                    )
        recent_failures.sort(
            key=lambda item: (item["checkedAt"] is not None, item["checkedAt"] or 0),
            reverse=True,
        )
    else:
        summary = health.health_summary(catalog)
    return {
        "probeSource": summary.get("probeSource", health.PROBE_SOURCE),
        "probeNotice": health.PROBE_NOTICE,
        "totalChannels": int(summary.get("totalChannels", 0)),
        "totalLines": int(summary.get("totalLines", 0)),
        "okLines": int(summary.get("okLines", 0)),
        "failedLines": int(summary.get("failedLines", 0)),
        "unknownLines": int(summary.get("unknownLines", 0)),
        "degradedLines": int(summary.get("degradedLines", 0)),
        "familyOnlyLines": int(summary.get("familyOnlyLines", 0)),
        "lastCheckedAt": summary.get("lastCheckedAt"),
        "recentFailures": recent_failures[:MAX_RECENT_FAILURES],
    }


def _collect_subscriptions(feeds) -> dict:
    rows = feeds.status()
    configured = len(rows)
    active = sum(1 for item in rows if item.get("active"))
    failed_items = [
        {
            "source": str(item.get("source", "")),
            "runs": int(item.get("runs", 0)),
            "error": health.sanitize_error(str(item.get("error", ""))),
        }
        for item in rows
        if item.get("error")
    ]
    return {
        "configured": configured,
        "active": active,
        "failed": len(failed_items),
        "failedItems": failed_items,
    }


def _collect_catalogs(catalog) -> dict:
    with catalog.transaction() as db:
        sources = read_sources(db)
    configured = len(sources)
    enabled = sum(1 for item in sources if item.enabled)
    return {
        "configured": configured,
        "enabled": enabled,
        "disabled": configured - enabled,
    }


def _collect_app_update(updates_dir: Path) -> dict | None:
    if not updates_dir.is_dir():
        return None
    latest_version = max(
        (int(p.name) for p in updates_dir.iterdir() if p.is_dir() and p.name.isdecimal()),
        default=0,
    )
    if not latest_version:
        return None
    release_file = updates_dir / str(latest_version) / "release.json"
    if not release_file.is_file():
        return None
    payload = json.loads(release_file.read_text())
    return {
        "versionCode": int(payload["versionCode"]),
        "versionName": str(payload["versionName"]),
        "mode": str(payload.get("mode", "recommended")),
        "size": int(payload.get("size", 0)),
    }


def _collect_release(catalog, data_dir: Path) -> dict:
    with catalog.transaction() as db:
        draft = catalog.read(db)
        revision = catalog.revision()
        draft_channel_count = len(draft.channels)
        published_channel_count = 0
        has_unpublished = False

        if revision == 0:
            movies_count = len(read_sources(db))
            has_unpublished = draft.version > 0 or draft_channel_count > 0 or movies_count > 0
        else:
            row = db.execute(
                "SELECT draft, config FROM releases WHERE revision=?",
                (revision,),
            ).fetchone()
            if row:
                released_draft = json.loads(row[0])
                released_config = json.loads(row[1])
                published_channel_count = len(released_config.get("channels", []))
                if released_draft.get("version") != draft.version:
                    has_unpublished = True
                else:
                    degraded = health.degraded_line_ids(db, draft)
                    current_channels = list(catalog.arranged(draft, degraded))
                    has_unpublished = current_channels != released_config.get("channels", [])
            elif catalog.file.is_file():
                published_config = json.loads(catalog.file.read_bytes())
                published_channel_count = len(published_config.get("channels", []))
                degraded = health.degraded_line_ids(db, draft)
                current_channels = list(catalog.arranged(draft, degraded))
                has_unpublished = current_channels != published_config.get("channels", [])

    try:
        app_update = _collect_app_update(data_dir / "updates")
    except Exception:
        app_update = None

    return {
        "revision": int(revision),
        "draftVersion": int(draft.version),
        "draftChannelCount": draft_channel_count,
        "publishedChannelCount": published_channel_count,
        "hasUnpublishedChanges": bool(has_unpublished),
        "appUpdate": app_update,
    }


def register_dashboard(protected, catalog, feeds, monitor, data_dir: Path):
    """注册管理后台家庭概览聚合接口。"""

    @protected.get("/overview")
    def overview():
        degraded_modules: list[str] = []

        try:
            devices_data = _collect_devices(data_dir)
        except Exception:
            devices_data = _default_devices()
            degraded_modules.append("devices")

        try:
            sources_data = _collect_sources(catalog, monitor)
        except Exception:
            sources_data = _default_sources()
            degraded_modules.append("sources")

        try:
            subscriptions_data = _collect_subscriptions(feeds)
        except Exception:
            subscriptions_data = _default_subscriptions()
            degraded_modules.append("subscriptions")

        try:
            catalogs_data = _collect_catalogs(catalog)
        except Exception:
            catalogs_data = _default_catalogs()
            degraded_modules.append("catalogs")

        try:
            release_data = _collect_release(catalog, data_dir)
        except Exception:
            release_data = _default_release()
            degraded_modules.append("release")

        return {
            "generatedAt": int(time.time()),
            "degradedModules": degraded_modules,
            "devices": devices_data,
            "sources": sources_data,
            "subscriptions": subscriptions_data,
            "catalogs": catalogs_data,
            "release": release_data,
        }
