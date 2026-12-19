// 仅在独立且空白的 Compose 测试项目上运行。
import { chromium } from "playwright-core";
import assert from "node:assert/strict";
const { ADMIN_PASSWORD, HOMETV_PORT, CHROME_PATH } = process.env;
assert(ADMIN_PASSWORD && HOMETV_PORT && CHROME_PATH);
const browser = await chromium.launch({ executablePath: CHROME_PATH });
try {
  for (const width of [1280, 375]) {
    const page = await browser.newPage({
      viewport: { width, height: 800 },
      isMobile: width === 375,
    });
    page.setDefaultTimeout(5000);
    const click = (name) =>
      page.getByRole("button", { name, exact: true }).click();
    await page.goto("http://127.0.0.1:" + HOMETV_PORT);
    await page.getByPlaceholder("维护密码").fill(ADMIN_PASSWORD);
    await click("登录");
    const title = "测试频道" + width;
    await click("添加频道");
    await page.getByPlaceholder("频道名称").fill(title);
    await page
      .getByPlaceholder("公开播放地址")
      .fill("https://tv.example.org/test.m3u8");
    await page.getByText("确认频道信息和线路可向所有人公开").click();
    await click("保存草稿");
    await page.getByText(title, { exact: true }).waitFor();
    if (width === 375) await click("设为默认");
    await page.getByText("默认频道", { exact: true }).waitFor();
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    );
    await click("添加片库");
    await page.getByPlaceholder("片库名称").fill("电影库" + width);
    await page
      .getByPlaceholder("公开接口地址")
      .fill("https://tv.example.org/movies");
    await page.getByText("确认片库接口可公开").click();
    await click("保存片库");
    await click("停用");
    await click("启用");
    await click("发布配置");
    await page
      .getByText("已发布 v" + (width === 375 ? 2 : 1), { exact: true })
      .waitFor();
    const data = await page.evaluate(() =>
      fetch("/config.json").then((r) => r.json()),
    );
    assert.equal(data.catalogs[0].type, "cms");
    await click("删除片库");
    await click("确认删除");
    await page
      .getByText("电影库" + width, { exact: true })
      .waitFor({ state: "detached" });
    assert.equal(
      data.channels.find((c) => c.id === data.defaultChannelId).name,
      title,
    );
    if (width === 375) {
      const first = page.locator("article").first();
      await first.getByText("编辑").click();
      await page.getByPlaceholder("频道名称").fill("编辑测试");
      await page.getByText("确认频道信息和线路可向所有人公开").click();
      await click("保存草稿");
      await first.getByText("编辑测试").waitFor();
      await first.getByText("删除").click();
      await click("确认删除");
      await page
        .getByText("编辑测试", { exact: true })
        .waitFor({ state: "detached" });
      assert.equal(await page.locator("article").count(), 1);
      assert.deepEqual(
        await page.evaluate(() => fetch("/config.json").then((r) => r.json())),
        data,
      );
    }
    await click("退出");
    await page.close();
    console.log(width, "通过");
  }
} finally {
  await browser.close();
}
