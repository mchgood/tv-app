// 原型中的修改仅存放在当前页面内存中。
const $ = (s) => document.querySelector(s),
  names = [
    "概览",
    "直播管理",
    "点播管理",
    "订阅源",
    "设备管理",
    "版本管理",
    "诊断中心",
    "配置管理",
    "家庭限制",
  ],
  glyph = [
    "house",
    "radio",
    "film",
    "layers",
    "monitor",
    "cloud-upload",
    "chart-column",
    "history",
    "shield-check",
  ];
const fields = [
  [],
  ["频道", "分类", "线路", "状态"],
  ["接口", "类型", "可用率", "状态"],
  ["订阅", "格式", "刷新周期", "状态"],
  ["设备", "家庭分组", "版本", "状态"],
  ["版本", "更新策略", "说明", "状态"],
  ["设备", "故障", "最近发生", "处理状态"],
  ["版本", "适用分组", "说明", "状态"],
  ["分组", "屏蔽频道", "分类及关键词", "设置 PIN"],
];
let data = [
  [],
  [
    "CCTV-9 纪录",
    "CCTV-1 综合",
    "CCTV-5 体育",
    "东方卫视",
    "浙江卫视",
    "CCTV-14 少儿",
    "湖南卫视",
    "北京卫视",
  ].map((x, i) => [
    x,
    x.includes("卫视") ? "卫视频道" : "央视频道",
    i === 2 ? "线路一" : "线路一、线路二",
    i === 2 ? "待检测" : "正常",
  ]),
  [
    ["家庭片库", "JSON", "99%", "启用"],
    ["影视精选", "苹果 CMS", "97%", "启用"],
  ],
  [
    ["本地电视", "M3U", "每 6 小时", "正常"],
    ["高清频道", "TXT", "每天", "正常"],
  ],
  [
    ["客厅电视", "我家", "1.0.2", "在线"],
    ["小米电视", "父母家", "1.0.1", "在线"],
    ["卧室盒子", "我家", "1.0.2", "离线"],
  ],
  [
    ["1.0.2", "推荐更新", "优化换台体验", "已发布"],
    ["1.0.1", "静默检查", "首次发布", "历史版本"],
  ],
  [
    ["小米电视", "首帧超时 · 线路二", "今天 09:42", "已恢复"],
    ["客厅电视", "配置刷新超时", "昨天 21:06", "已恢复"],
  ],
  [
    ["V3", "全局", "调整频道排序", "当前版本"],
    ["V2", "全局", "新增高清线路", "历史版本"],
    ["V1", "全局", "初始配置", "历史版本"],
  ],
  [
    ["父母家", "无", "成人、博彩", "开启"],
    ["我家", "无", "成人", "关闭"],
  ],
];
let tab = 0,
  filter = "",
  timer,
  limit = 10;
const esc = (x) =>
    String(x)
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;"),
  button = (a, t, c = "", g = "") =>
    '<button class="' +
    c +
    '" data-a="' +
    a +
    '">' +
    (icons[g] || "") +
    t +
    "</button>",
  pill = (x) =>
    '<span class="pill ' +
    (/离线|禁用|待检测|历史/.test(x) ? "warn" : "") +
    '">' +
    esc(x) +
    "</span>";
const line = (a, b) => '<div class="line spread">' + a + b + "</div>",
  box = (title, x, n) =>
    '<div class="box"><div class="spread"><h3>' +
    title +
    "</h3>" +
    button("tab:" + n, "查看全部") +
    "</div>" +
    x +
    "</div>";
function notify(t) {
  clearTimeout(timer);
  $("output").hidden = false;
  $("output").textContent = t;
  timer = setTimeout(() => ($("output").hidden = true), 2200);
}
function home() {
  let count = (n, t) => data[n].filter((x) => x[3] === t).length;
  return (
    '<div class="stats">' +
    [
      ["在线设备", count(4, "在线") + " / " + data[4].length, 4],
      ["直播频道", data[1].length, 1],
      ["启用点播接口", count(2, "启用"), 2],
      ["当前配置", data[7][0][0], 7],
    ]
      .map(
        ([t, v, n]) =>
          '<div class="box"><div class="spread">' +
          t +
          icons[glyph[n]] +
          "</div><b>" +
          esc(v) +
          "</b></div>",
      )
      .join("") +
    '</div><div class="pair">' +
    box(
      "家庭设备",
      data[4]
        .map((x) =>
          line(
            '<div class="row">' +
              icons.monitor +
              esc(x[0]) +
              " <small>" +
              esc(x[1]) +
              " · " +
              esc(x[2]) +
              "</small></div>",
            pill(x[3]),
          ),
        )
        .join(""),
      4,
    ) +
    box(
      "内容可用性",
      [
        [1, "正常", "直播频道"],
        [2, "启用", "点播接口"],
        [3, "正常", "订阅源"],
      ]
        .map(
          ([n, t, s]) =>
            '<br><div class="spread">' +
            s +
            "<small>" +
            count(n, t) +
            " / " +
            data[n].length +
            '</small></div><div class="meter"><div style="width:' +
            (100 * count(n, t)) / Math.max(data[n].length, 1) +
            '%"></div></div>',
        )
        .join(""),
      1,
    ) +
    "</div>" +
    box(
      "近期诊断",
      data[6]
        .map((x) => line(esc(x.slice(0, 3).join("　")), pill(x[3])))
        .join(""),
      6,
    )
  );
}
function rows() {
  return (
    data[tab]
      .map((x, i) =>
        !x.join(" ").includes(filter)
          ? ""
          : "<tr>" +
            x
              .map((v, j) => "<td>" + (j === 3 ? pill(v) : esc(v)) + "</td>")
              .join("") +
            '<td><div class="row">' +
            (tab === 7
              ? i
                ? button("roll:" + i, "回滚")
                : "当前生效"
              : button("edit:" + i, tab === 6 ? "详情" : "编辑") +
                ([2, 4].includes(tab)
                  ? button("toggle:" + i, x[3] === "禁用" ? "启用" : "禁用")
                  : "") +
                (tab === 1 && i ? button("up:" + i, "上移") : "") +
                (tab === 6 ? "" : button("del:" + i, "删除", "danger"))) +
            "</div></td></tr>",
      )
      .join("") || '<tr><td colspan="5">暂无匹配数据</td></tr>'
  );
}
function draw() {
  $("#side").innerHTML =
    "<strong>" +
    icons.tv +
    '家视 <small style="margin:0">HomeTV</small></strong>' +
    names
      .map(
        (n, i) =>
          (["工作台", "内容管理", "", "", "家庭运维", "", "", "", ""][i]
            ? "<small>" +
              ["工作台", "内容管理", "", "", "家庭运维"][i] +
              "</small>"
            : "") + button("tab:" + i, n, i === tab ? "blue" : "", glyph[i]),
      )
      .join("");
  $("#crumb").textContent = "管理后台　/　" + names[tab];
  $("article").innerHTML =
    '<div class="spread"><div><h1>' +
    (tab ? names[tab] : "家庭概览") +
    "</h1><p>" +
    [
      "查看电视设备、内容来源和最近的播放情况",
      "维护频道、分组及备用线路",
      "管理电影和电视剧接口",
      "管理外部订阅与刷新周期",
      "设备接入上限 " + limit + " 台",
      "模拟 APK 发布与更新策略",
      "仅展示已授权设备的模拟事件",
      "每次回滚都生成新版本",
      "按家庭分组配置内容限制",
    ][tab] +
    "</p></div>" +
    (tab === 6
      ? ""
      : tab === 0
        ? button("tab:7", "配置管理", "blue", "settings")
        : button(
            "add",
            [
              "",
              "添加频道",
              "添加接口",
              "添加订阅",
              "添加设备",
              "发布新版",
              "",
              "发布配置",
              "添加分组",
            ][tab],
            "blue",
            "plus",
          )) +
    "</div>" +
    (tab
      ? '<div class="box"><div class="row tools"><input placeholder="搜索' +
        fields[tab][0] +
        '" value="' +
        esc(filter) +
        '">' +
        ([1, 2, 3].includes(tab)
          ? button("check", tab === 3 ? "刷新订阅" : "检测可用性")
          : "") +
        (tab === 1
          ? button("import", "批量导入")
          : tab === 4
            ? button("limit", "接入上限")
            : "") +
        '</div><div class="scroll"><table><thead><tr>' +
        [...fields[tab], "操作"].map((x) => "<th>" + x + "</th>").join("") +
        "</tr></thead><tbody>" +
        rows() +
        "</tbody></table></div></div>"
      : home());
  if (tab)
    $("article input").oninput = (e) => {
      filter = e.target.value;
      $("tbody").innerHTML = rows();
    };
}
function modal(t, html, submit) {
  let d = $("dialog");
  d.innerHTML =
    "<form><h3>" +
    t +
    "</h3>" +
    html +
    '<br><div class="spread">' +
    button("cancel", "取消") +
    '<button class="blue">确认</button></div></form>';
  d.querySelector("form").onsubmit = (e) => {
    e.preventDefault();
    submit(
      Array.from(d.querySelectorAll("input,textarea,select")).map((x) =>
        x.value.trim(),
      ),
    );
    d.close();
    filter = "";
    draw();
  };
  d.showModal();
}
// 版本快照只包含配置，回滚不修改设备在线状态和诊断事件。
const sections = [1, 2, 3, 8];
const snapshot = () => structuredClone(sections.map((n) => data[n]));
const versions = data[7].map(() => snapshot());
versions[1][0].reverse();
versions[2][0].splice(4);
function restore(i, x) {
  sections.forEach((n, j) => (data[n] = structuredClone(versions[i][j])));
  publish([0, x[1], "回滚至 " + x[0]]);
}
function publish(x) {
  versions.unshift(snapshot());
  data[7][0][3] = "历史版本";
  data[7].unshift(["V" + (data[7].length + 1), x[1], x[2], "当前版本"]);
}
document.onclick = (e) => {
  let b = e.target.closest("button");
  if (b?.id === "burger") {
    $("aside").classList.toggle("open");
    return;
  }
  $("aside").classList.remove("open");
  if (!b?.dataset.a) return;
  e.preventDefault();
  let [a, id] = b.dataset.a.split(":"),
    i = Number(id),
    list = data[tab],
    x = list[i];
  if (a === "cancel") {
    $("dialog").close();
    return;
  }
  if (a === "tab") {
    tab = i;
    filter = "";
  }
  if (a === "up") [list[i - 1], list[i]] = [x, list[i - 1]];
  if (a === "toggle")
    x[3] = x[3] === "禁用" ? (tab === 2 ? "启用" : "离线") : "禁用";
  if (a === "check") {
    list.forEach((x) => {
      if (x[3] !== "禁用") x[3] = tab === 2 ? "启用" : "正常";
    });
    notify("模拟检测完成");
  }
  if (a === "del" || a === "roll")
    return modal(
      (a === "del" ? "删除 " : "回滚至 ") + esc(x[0]) + "？",
      "<p>仅影响本次演示数据。</p>",
      () => (a === "del" ? list.splice(i, 1) : restore(i, x)),
    );
  if (a === "limit")
    return modal(
      "设备接入上限",
      '<label>设备数<input required type="number" min="1" value="' +
        limit +
        '"></label>',
      (v) => (limit = Number(v[0])),
    );
  if (a === "import")
    return modal(
      "导入频道",
      '<label>每行一个名称，自动去重<textarea required rows="6"></textarea></label>',
      (v) =>
        v[0]
          .split("\n")
          .map((s) => s.trim())
          .forEach((s) => {
            if (s && !list.some((x) => x[0] === s))
              list.push([s, "未分组", "线路一", "待检测"]);
          }),
    );
  if (a === "add" || a === "edit") {
    if (tab === 4 && !x && list.length >= limit)
      return notify("已达到设备上限");
    let values =
      x ||
      [
        [],
        ["", "央视频道", "线路一", "正常"],
        ["", "JSON", "100%", "启用"],
        ["", "M3U", "每天", "正常"],
        ["", "我家", "1.0.2", "离线"],
        ["", "推荐更新", "", "已发布"],
        [],
        ["V" + (list.length + 1), "全局", "", "当前版本"],
        ["", "无", "成人", "关闭"],
      ][tab];
    return modal(
      tab === 6 ? "诊断详情" : (x ? "编辑" : "新增") + " · " + names[tab],
      fields[tab]
        .map(
          (f, j) =>
            "<label>" +
            f +
            "<input required " +
            (tab === 6 || (tab === 7 && (j === 0 || j === 3))
              ? "readonly"
              : "") +
            ' value="' +
            esc(values[j]) +
            '"></label>',
        )
        .join("") +
        (tab === 5
          ? '<label>选择 APK（仅演示，不上传）<input type="file" accept=".apk"></label>'
          : ""),
      (v) => {
        if (tab === 7) publish(v);
        else if (x) list[i] = v.slice(0, 4);
        else list.unshift(v.slice(0, 4));
      },
    );
  }
  draw();
};
draw();
