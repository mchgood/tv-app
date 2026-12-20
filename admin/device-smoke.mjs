// 仅在独立空白测试环境运行。
import { chromium } from "playwright-core";
import { randomBytes, randomUUID } from "node:crypto";
import assert from "node:assert/strict";
const { ADMIN_PASSWORD, HOMETV_PORT, CHROME_PATH } = process.env;
const url = "http://127.0.0.1:" + HOMETV_PORT;
const headers = {
  Authorization: "Bearer " + randomBytes(32).toString("base64url"),
  "Content-Type": "application/json",
};
const response = await fetch(url + "/v1/devices", {
  method: "POST",
  headers,
  body: JSON.stringify({ installationId: randomUUID() }),
});
assert.equal(response.status, 200);
const browser = await chromium.launch({ executablePath: CHROME_PATH });
try {
  for (const width of [375, 1280]) {
    const page = await browser.newPage({ viewport: { width, height: 800 } });
    page.setDefaultTimeout(5000);
    await page.goto(url);
    await page.getByPlaceholder("维护密码").fill(ADMIN_PASSWORD);
    const click = (name) =>
      page.getByRole("button", { name, exact: true }).click();
    const goMenu = async (label) => {
      if (width < 960) {
        await page.getByRole("button", { name: "打开导航" }).click();
      }
      await page
        .getByRole("navigation", { name: "后台导航" })
        .getByRole("button", { name: new RegExp("^" + label) })
        .click();
    };
    await click("登录");
    const overview = page.locator("#section-overview");
    await overview.getByText("已禁用 0 台", { exact: true }).waitFor();
    await overview.getByRole("button", { name: /播放源可用/ }).click();
    await page.locator("#section-health").waitFor();
    assert.equal(await page.locator("#section-overview").count(), 0);
    await goMenu("诊断中心");
    await page.getByRole("heading", { name: "诊断中心" }).waitFor();
    await goMenu("家庭分组");
    await page.locator("#section-groups").waitFor();
    await goMenu("家庭概览");
    await overview.waitFor();
    await overview.getByRole("button", { name: /家庭设备/ }).click();
    await page.locator("#section-devices").waitFor();
    await page.getByLabel("接入上限").fill("1");
    await page.getByLabel("离线宽限期（天）").fill("2");
    await click("保存设备策略");
    await page.getByText("设备策略已保存").waitFor();
    await click("禁用");
    await page
      .locator("#section-devices")
      .getByRole("button", { name: "启用", exact: true })
      .waitFor();
    await goMenu("家庭概览");
    await overview.getByText("已禁用 1 台", { exact: true }).waitFor();
    assert.equal((await fetch(url + "/v1/config", { headers })).status, 403);
    await goMenu("设备管理");
    await click("启用");
    await page
      .locator("#section-devices")
      .getByRole("button", { name: "禁用", exact: true })
      .waitFor();
    await goMenu("家庭概览");
    await overview.getByText("已禁用 0 台", { exact: true }).waitFor();
    assert.equal(
      (await (await fetch(url + "/v1/config", { headers })).json()).graceDays,
      2,
    );
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    );
    await page.close();
    console.log(width, "通过");
  }

  // 只在独立测试卷中创建受保护分组，不输出凭据、PIN 或响应正文。
  const login = await fetch(url + "/v1/admin/login", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ password: ADMIN_PASSWORD }),
  });
  assert.equal(login.status, 200);
  const adminHeaders = {
    ...headers,
    Authorization: "Bearer " + (await login.json()).token,
  };
  const admin = async (path, method, data, expected = 200) => {
    const result = await fetch(url + "/v1/admin/" + path, {
      method,
      headers: adminHeaders,
      body: JSON.stringify(data),
    });
    assert.equal(result.status, expected);
    return result;
  };
  const pin = String(randomBytes(4).readUInt32BE() % 100000000).padStart(
    8,
    "0",
  );
  const group = await admin(
    "groups",
    "POST",
    {
      name: "家庭限制联调",
      overrides: { family: { newPin: pin, blockedKeywords: ["测试限制词"] } },
    },
    201,
  );
  const { groupId } = await group.json();
  const { devices } = await (await admin("devices", "GET")).json();
  assert.equal(devices.length, 1);
  const device = "devices/" + devices[0].deviceId;
  const verifySettings = async (currentPin, expected) => {
    const result = await fetch(url + "/v1/devices/settings", {
      method: "POST",
      headers,
      body: JSON.stringify({ currentPin }),
    });
    assert.equal(result.status, expected);
    if (expected === 200)
      assert.deepEqual(await result.json(), { allowed: true });
  };
  await admin(device, "PUT", { groupId });
  const config = await (await fetch(url + "/v1/config", { headers })).json();
  assert.equal(config.config.family.pinRequired, true);
  assert.deepEqual(config.config.family.blockedKeywords, ["测试限制词"]);
  assert(!JSON.stringify(config).includes(pin));
  assert(!("pinHash" in config.config.family));
  await verifySettings(pin.slice(0, 7), 403);
  await verifySettings(pin, 200);
  await admin(device, "PUT", { enabled: false });
  await verifySettings(pin, 403);
  await admin(device, "PUT", { enabled: true });
  await verifySettings(pin, 200);
  await admin("groups/" + groupId, "DELETE", { currentPin: pin }, 204);
  console.log("家庭分组、设置 PIN 与设备禁用联调通过");
} finally {
  await browser.close();
}
