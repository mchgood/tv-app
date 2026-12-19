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
    const overview = page.locator("#section-overview");
    const nav = page.getByRole("navigation", { name: "后台导航" });
    const inView = async (id) => {
      await page.waitForFunction((target) => {
        const rect = document.getElementById(target)?.getBoundingClientRect();
        return rect && rect.height > 0 && rect.top >= -1 && rect.top < innerHeight;
      }, id);
    };
    await overview.getByText("已禁用 0 台", { exact: true }).waitFor();
    await overview.getByRole("button", { name: /播放源可用/ }).click();
    await inView("section-health");
    await nav.getByText("诊断中心").click();
    await page.getByRole("heading", { name: "诊断中心" }).waitFor();
    await nav.getByText("家庭分组").click();
    await inView("section-groups");
    await nav.getByText("家庭概览").click();
    await inView("section-overview");
    await overview.getByRole("button", { name: /家庭设备/ }).click();
    await inView("section-devices");
    await page.getByLabel("接入上限").fill("1");
    await page.getByLabel("离线宽限期（天）").fill("2");
    await click("保存设备策略");
    await page.getByText("设备策略已保存").waitFor();
    await click("禁用");
    await page.locator("#section-devices").getByText("启用", { exact: true }).waitFor();
    await overview.getByText("已禁用 1 台", { exact: true }).waitFor();
    assert.equal((await fetch(url + "/v1/config", { headers })).status, 403);
    await click("启用");
    await page.locator("#section-devices").getByText("禁用", { exact: true }).waitFor();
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
} finally {
  await browser.close();
}
