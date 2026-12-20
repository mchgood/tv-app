// 仅对空白临时环境运行，验证维护者从文件导入到导出片源的流程。
import { chromium } from "playwright-core";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
const { ADMIN_PASSWORD, HOMETV_PORT, CHROME_PATH } = process.env;
assert(ADMIN_PASSWORD && HOMETV_PORT && CHROME_PATH);
const browser = await chromium.launch({ executablePath: CHROME_PATH });
try {
  for (const width of [1280, 375]) {
    const page = await browser.newPage({ viewport: { width, height: 800 } });
    page.setDefaultTimeout(6000);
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
    await page.goto("http://127.0.0.1:" + HOMETV_PORT);
    await page.getByPlaceholder("维护密码").fill(ADMIN_PASSWORD);
    await click("登录");
    await goMenu("影视源管理");
    await page.locator("#section-catalogs").waitFor();
    assert.equal(await page.locator("#section-overview").count(), 0);
    await click("导入源列表");
    const sources = ["甲", "乙"].map((name, i) => ({
      name,
      url: "https://tv.example.org/" + width + "/" + i,
    }));
    await page.getByLabel("选择 JSON 文件").setInputFiles({
      name: "sources.json",
      mimeType: "application/json",
      buffer: Buffer.from(
        JSON.stringify({ version: 2, sources: [...sources, sources[0]] }),
      ),
    });
    await click("预览片源");
    await page.getByText("重复 1", { exact: true }).waitFor();
    await page.getByText("确认所选接口可公开").click();
    await click("添加到草稿");
    const rows = page.locator("#section-catalogs .source");
    await rows.last().getByText("上移").click();
    await rows.first().getByText("1. 乙").waitFor();
    const download = page.waitForEvent("download");
    await click("导出 LibreTV");
    assert.deepEqual(
      JSON.parse(await readFile(await (await download).path(), "utf8")).sources,
      sources.reverse(),
    );
    await page.route("**/catalogs/check", (route) =>
      route.fulfill({ json: { count: 3 } }),
    );
    await click("全部检测");
    await rows.last().getByText(/3 条/).waitFor();
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    );
    for (let n = 2; n > 0; n--) {
      await rows.first().getByText("删除片库").click();
      await click("确认删除");
      await rows.nth(n - 1).waitFor({ state: "detached" });
    }
    await page.close();
    console.log(width, "片源管理通过");
  }
} finally {
  await browser.close();
}
