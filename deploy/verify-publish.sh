#!/usr/bin/env bash
# 为每次验证创建独立项目。只回收当前进程创建的测试卷。
set -euo pipefail
cd "$(dirname "$0")/.."
export CHROME_PATH="${CHROME_PATH:-/Applications/Google Chrome.app/Contents/MacOS/Google Chrome}"
[[ -x "$CHROME_PATH" ]] || { echo "请设置 CHROME_PATH"; exit 1; }
export ADMIN_PASSWORD="$(openssl rand -hex 32)"
export PUBLIC_ORIGINS=https://tv.example.org
export HOMETV_PORT=0
project="hometv-check-$(openssl rand -hex 10)"
compose() { docker compose --env-file /dev/null -p "$project" -f deploy/compose.yaml "$@"; }
trap 'compose down --volumes --remove-orphans' EXIT
compose up -d --build
check_api() {
  # Docker 可能在每次重启后重新分配宿主机端口。
  HOMETV_PORT="$(compose port web 80 | cut -d: -f2)"
  [[ "$HOMETV_PORT" =~ ^[1-9][0-9]+$ ]]
  python3 - "$1" <<'PY'
import json, os, sys, time
from urllib.request import urlopen, Request
from urllib.error import HTTPError, URLError
root = 'http://127.0.0.1:' + os.environ['HOMETV_PORT']
def get(path, **kw):
    with urlopen(Request(root + path, **kw), timeout=3) as r:
        return json.load(r)
mode = sys.argv[1]
for attempt in range(30):
    try:
        get('/v1/admin/channels')
    except HTTPError as e:
        if e.code == (502 if mode == 'offline' else 401):
            break
    except URLError:
        pass
    time.sleep(1)
else:
    raise SystemExit('管理服务状态与预期不符')
if mode == 'restart':
    auth = get('/v1/admin/login', data=json.dumps({'password':os.environ['ADMIN_PASSWORD']}).encode(),
               headers={'Content-Type':'application/json'})
    draft = get('/v1/admin/channels', headers={'Authorization':'Bearer '+auth['token']})
    policy = get('/v1/admin/devices', headers={'Authorization':'Bearer '+auth['token']})
    assert policy['limit'] == 1 and policy['graceDays'] == 2
    assert len(policy['devices']) == 1 and policy['devices'][0]['enabled']
    print('重启后设备登记与授权策略保留')
    published = get('/config.json')
    assert len(draft['channels']) == 1 and draft['channels'][0]['name'] == '测试频道375'
    assert published['revision'] == 4 and len(published['channels']) == 2
    assert len(draft['guide']) == 1 and len(published['guide']) == 2
    assert draft['playback']['firstFrameMs'] == 4500
    print('重启后草稿与已发布版本分别保留')
PY
}
check_api online
export TEST_APK="$(python3 - <<'PYTHON'
import base64, io, zipfile
data = io.BytesIO()
with zipfile.ZipFile(data, 'w') as archive:
    archive.writestr('AndroidManifest.xml', b'test')
    archive.writestr('classes.dex', b'test')
print(base64.b64encode(data.getvalue()).decode())
PYTHON
)"
(cd admin && node smoke.mjs && node device-smoke.mjs)
compose restart
check_api restart
compose stop api
compose restart web
check_api offline

(cd android && unset ADMIN_PASSWORD && HOMETV_SMOKE_PORT="$HOMETV_PORT" ./gradlew :app:testDebugUnitTest --tests '*PublishedConfigTest' --rerun --max-workers=2)
python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET
report, = Path('android/app/build/test-results/testDebugUnitTest').glob('TEST-*.PublishedConfigTest.xml')
t = ET.parse(report).getroot()
assert int(t.get('tests')) > 0 and not any(int(t.get(k)) for k in ('failures','errors','skipped'))
print('静态配置读取通过，Android 测试未跳过')
PY
