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
    const signOut = async () => {
      if (width < 960) {
        await page.getByRole("button", { name: "打开导航" }).click();
      }
      await click("退出");
    };
    await page.goto("http://127.0.0.1:" + HOMETV_PORT);
    await page.getByPlaceholder("维护密码").fill(ADMIN_PASSWORD);
    await click("登录");
    await goMenu("直播频道");
    const title = "测试频道" + width;
    await click("添加频道");
    await page.getByPlaceholder("频道名称").fill(title);
    await page
      .getByPlaceholder("公开播放地址")
      .fill("https://tv.example.org/test.m3u8");
    if (width === 375) {
      await page.getByPlaceholder("分类").fill("纪录");
      await page
        .getByPlaceholder(/备用线路/)
        .fill("https://tv.example.org/backup.ts");
      await page
        .getByPlaceholder(/公开台标/)
        .fill("https://tv.example.org/logo.png");
    }
    await page.getByText("确认频道信息和线路可向所有人公开").click();
    await click("保存草稿");
    await page.locator("article").getByText(title, { exact: true }).waitFor();
    if (width === 375) await click("设为默认");
    await page.getByText("默认频道", { exact: true }).waitFor();
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    );
    await goMenu("影视源管理");
    await click("添加片库");
    await page.getByPlaceholder("片库名称").fill("电影库" + width);
    await page
      .getByPlaceholder("公开接口地址")
      .fill("https://tv.example.org/movies");
    await page.getByText("确认片库接口可公开").click();
    await click("保存片库");
    await click("停用");
    await click("启用");
    await goMenu("直播频道");
    if (width === 375) {
      await click("播放策略");
      const threshold = page.locator(".policy input").first();
      await threshold.fill("4500");
      await threshold.blur();
      const saved = page.waitForResponse(
        (r) => r.url().endsWith("/channels") && r.request().method() === "PUT",
      );
      await click("保存策略");
      assert.equal((await saved).status(), 200);
    }
    await page
      .locator("article")
      .last()
      .getByText("节目单", { exact: true })
      .click();
    await click("添加节目");
    await page.getByPlaceholder("节目名称").fill("早间新闻");
    await page.getByLabel("开始时间").fill("2030-01-01T08:00");
    await page.getByLabel("结束时间").fill("2030-01-01T09:00");
    await page
      .getByPlaceholder("公开回看地址（可选）")
      .fill("https://tv.example.org/archive.m3u8");
    await page.getByText("确认节目单和回看地址可公开").click();
    await click("保存节目单");
    await page.getByRole("dialog").waitFor({ state: "hidden" });
    await click("发布配置");
    await page
      .locator("#section-channels")
      .getByText("已发布 v" + (width === 375 ? 2 : 1), { exact: true })
      .waitFor();
    const data = await page.evaluate(() =>
      fetch("/config.json").then((r) => r.json()),
    );
    assert.equal(data.guide.length, width === 375 ? 2 : 1);
    assert.equal(data.guide.at(-1).title, "早间新闻");
    assert.equal(data.catalogs[0].type, "cms");
    await goMenu("影视源管理");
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
      await goMenu("直播频道");
      assert.equal(data.playback.firstFrameMs, 4500);
      const selected = data.channels.find(
        (c) => c.id === data.defaultChannelId,
      );
      assert.equal(selected.group, "纪录");
      assert.deepEqual(
        selected.lines.map((l) => l.priority),
        [1, 2],
      );
      for (const [from, to] of [
        [1, 3],
        [2, 4],
      ]) {
        await click("发布历史");
        await page
          .locator("p")
          .filter({ hasText: "v" + from + " ·" })
          .getByRole("button", { name: "恢复此版本" })
          .click();
        await click("恢复并发布");
        await page
          .locator("#section-channels")
          .getByText("已发布 v" + to, { exact: true })
          .waitFor();
        const restored = await page.evaluate(() =>
          fetch("/config.json").then((r) => r.json()),
        );
        assert.equal(restored.channels.length, from);
        if (to === 4) assert.deepEqual(restored, { ...data, revision: 4 });
      }
      data.revision = 4;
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
      await goMenu("订阅刷新");
      await page
        .getByPlaceholder("粘贴 M3U、TXT 或 JSON")
        .fill("新闻,https://tv.example.org/a\n新闻,https://tv.example.org/b");
      await click("预览订阅");
      await page.getByText("合并 1 条重复项").waitFor();
      await page.getByText("确认订阅内容可公开").click();
      await click("导入草稿");
      await goMenu("直播频道");
      const added = page.locator("article").last();
      await added.getByText("新闻", { exact: true }).waitFor();
      await added.getByText("删除").click();
      await click("确认删除");
      await page
        .locator("article")
        .getByText("新闻")
        .waitFor({ state: "detached" });
      assert.deepEqual(
        await page.evaluate(() => fetch("/config.json").then((r) => r.json())),
        data,
      );
      await goMenu("应用更新");
      await page.getByLabel("版本号").fill("2");
      await page.getByLabel("版本名称").fill("1.0");
      await page.getByLabel("更新说明").fill("改善换台");
      await page.getByLabel("安装包").setInputFiles({
        name: "test.apk",
        mimeType: "application/vnd.android.package-archive",
        buffer: Buffer.from(process.env.TEST_APK, "base64"),
      });
      await click("发布应用");
      await page.getByText("已发布 1.0（2）").waitFor();
      const release = await page.evaluate(() =>
        fetch("/v1/updates/latest").then((r) => r.json()),
      );
      assert.equal(release.mode, "recommended");
      assert.equal(release.notes, "改善换台");
    }
    await signOut();
    await page.close();
    console.log(width, "通过");
  }
} finally {
  await browser.close();
}
