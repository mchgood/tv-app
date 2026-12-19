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
    page.setDefaultTimeout(4000);
    await page.goto(url);
    await page.getByPlaceholder("维护密码").fill(ADMIN_PASSWORD);
    const click = (name) =>
      page.getByRole("button", { name, exact: true }).click();
    await click("登录");
    await page.getByLabel("接入上限").fill("1");
    await page.getByLabel("离线宽限期（天）").fill("2");
    await click("保存设备策略");
    await page.getByText("设备策略已保存").waitFor();
    await click("禁用");
    await page.getByText("启用", { exact: true }).waitFor();
    assert.equal((await fetch(url + "/v1/config", { headers })).status, 403);
    await click("启用");
    await page.getByText("禁用", { exact: true }).waitFor();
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
} finally {
  await browser.close();
}
