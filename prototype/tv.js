// 仅供交互评审。所有节目、时间进度和故障均为模拟数据。
const $ = (id) => document.getElementById(id),
  tv = $("tv"),
  ui = $("ui"),
  I = (k) => icons[k] || "",
  pic = (i) => "assets/" + i + ".jpg";
onresize = () =>
  (tv.style.transform =
    "translate(-50%,-50%) scale(" +
    Math.min(innerWidth / 1920, innerHeight / 1080) +
    ")");
onresize();
const channels = [
  "CCTV-9 纪录",
  "CCTV-1 综合",
  "CCTV-5 体育",
  "东方卫视",
  "浙江卫视",
  "CCTV-14 少儿",
  "湖南卫视",
  "北京卫视",
];
const shows = [
  "航拍世界 · 湖畔之境",
  "蔚蓝星球",
  "巅峰挑战",
  "城市灯火",
  "森林纪行",
  "星空课堂",
  "山野之间",
  "远方的家",
];
const titles = [
  "湖光",
  "深海回声",
  "攀登者",
  "夜色之城",
  "林间来信",
  "星空之下",
  "山海之间",
  "远方的家",
  "银河之旅",
  "甄嬛传",
  "古堡往事",
  "追光者",
];
const initials = [
  "HG",
  "SHHS",
  "PDZ",
  "YSZC",
  "LJLX",
  "XKZX",
  "SHZJ",
  "YFDJ",
  "YHZL",
  "ZHZ",
  "GBWS",
  "ZGZ",
];
const intro = [
  "湖边的一座木屋，见证了山谷里的四季更迭。",
  "一支考察队向海洋深处出发，寻找鲸群的歌声。",
  "面对最后一段雪坡，队员们做出了各自的选择。",
  "在霓虹闪烁的街头，两位陌生人因一封信相遇。",
  "一封迟来的信，带她回到童年生活的森林。",
  "跟随观星者，踏上穿越雪山的旅程。",
  "从山村到海岸，记录平凡人家的故事。",
  "三代人在海边小镇重逢，重新理解家的意义。",
  "少年跟随天文学家的脚步，寻找星光的起点。",
  "甄嬛入宫后，经历命运沉浮与人心变迁。",
  "古堡中尘封的旧事，因一张照片逐渐浮现。",
  "一群年轻人穿越荒野，寻找理想中的生活。",
];
const menu = [
    "电视直播",
    "电影",
    "电视剧",
    "搜索",
    "我的收藏",
    "观看历史",
    "设置",
  ],
  iconsM = [
    "tv",
    "film",
    "clapperboard",
    "search",
    "star",
    "history",
    "settings",
  ];
let page = "live",
  stack = [],
  focus = 0,
  ch = 0,
  group = 1,
  movie = 0,
  q = "",
  ep = 1,
  pos = 0,
  paused = false,
  overlay = true,
  timer,
  keytimer,
  digits = "",
  lastBack = 0,
  long = false,
  filter = [0, 0, 0, 0],
  replay = "",
  queryHistory = [],
  fav = [0, 2],
  saved = [],
  historyMap = {},
  opts = [false, false, false, false, false, false],
  advanced = [0, 0, 0, 0, 0, 0];
const settings = [
  "长辈模式",
  "仅切换收藏频道",
  "隐藏影视入口",
  "隐藏搜索",
  "开机自启",
  "允许远程诊断",
];
const controls = [
    "播放线路",
    "解码方式",
    "画面比例",
    "点播倍速",
    "音轨",
    "字幕",
  ],
  choices = [
    ["自动", "线路一", "线路二"],
    ["自动", "硬件", "软件"],
    ["原始", "16:9", "4:3", "铺满"],
    ["1.0", "1.25", "1.5", "2.0"],
    ["普通话", "原声"],
    ["关闭", "中文"],
  ];
const btn = (action, label, cls = "") =>
  '<button class="' + cls + '" data-a="' + action + '">' + label + "</button>";
const row = (x, c = "") => '<div class="row ' + c + '">' + x + "</div>",
  brand = '<div class="brand">' + I("tv") + "家视 <small>HomeTV</small></div>";
const clock = () => new Date().toTimeString().slice(0, 5),
  pad = (n) => String(n).padStart(2, "0"),
  time = (n) => pad(Math.floor(n / 60)) + ":" + pad(Math.floor(n % 60));
const ids = (a) => a.map((_, i) => i),
  allowed = () => (opts[0] && opts[1] && fav.length ? fav : ids(channels));
function toast(t) {
  $("toast").textContent = t;
  clearTimeout(keytimer);
  keytimer = setTimeout(() => ($("toast").textContent = ""), 1800);
}
function go(p, f = 0) {
  $("toast").textContent = "";
  lastBack = 0;
  stack.push([page, focus]);
  page = p;
  focus = f;
  render();
}
function back() {
  if (page === "exit") {
    live();
    return;
  }
  if (page === "live") {
    if (Date.now() - lastBack < 2000) {
      go("exit");
      lastBack = 0;
    } else {
      lastBack = Date.now();
      toast("再按一次返回键退出");
    }
    return;
  }
  [page, focus] = stack.pop() || ["live", 0];
  render();
}
function live(n = ch) {
  ch = n;
  stack = [];
  page = "live";
  focus = 0;
  overlay = true;
  render();
}
function zap(d) {
  let a = allowed();
  live(a[(a.indexOf(ch) + d + a.length) % a.length]);
  toast("正在切换至 " + channels[ch]);
  clearTimeout(keytimer);
  keytimer = setTimeout(() => ($("toast").textContent = ""), 400);
}
function toggle(a, i) {
  if (a.includes(i)) a.splice(a.indexOf(i), 1);
  else a.push(i);
  toast(a.includes(i) ? "已收藏" : "已取消收藏");
  render();
}
function panel(t, body) {
  return (
    '<section class="fill screen"><div class="head">' +
    row(btn("back", I("arrow-left"), "plain") + "<h2>" + t + "</h2>") +
    "<small>家视　/　" +
    clock() +
    "</small></div>" +
    body +
    "</section>"
  );
}
function dialog(t, body) {
  return (
    '<div class="fill center"><div class="dialog"><h2>' +
    t +
    "</h2>" +
    body +
    "</div></div>"
  );
}
function cards(a) {
  return a.length
    ? '<div class="cards">' +
        a
          .map(
            (i) =>
              '<button class="card" data-a="movie:' +
              i +
              '" style="background-image:url(' +
              pic(i) +
              ')"><span>' +
              titles[i] +
              "<small>" +
              (i < 6 ? "电影" : "电视剧") +
              " · " +
              (historyMap[i] ? "已看 " + time(historyMap[i].pos) : year(i)) +
              "</small></span></button>",
          )
          .join("") +
        "</div>"
    : '<p class="empty">暂无内容</p>';
}
const year = (i) => (i === 9 ? 2011 : 2025 - (i % 3));
const progress = (p) =>
  '<div class="progress"><div id="bar" style="width:' + p + '%"></div></div>';
function draw() {
  let now = new Date(),
    h = now.getHours(),
    m = now.getMinutes(),
    next = pad((h + 1) % 24) + ":00",
    name = channels[ch];
  if (page === "live") {
    clearTimeout(timer);
    if (overlay)
      timer = setTimeout(() => {
        if (page === "live") {
          overlay = false;
          ui.innerHTML = "";
        }
      }, 3000);
    return overlay
      ? '<section class="fill shade"><div class="spread"><div class="logo">' +
          name.split(" ")[0] +
          "<em>" +
          (name.split(" ")[1] || "高清") +
          "</em></div>" +
          row(
            '<span class="tag">直播演示</span>' +
              clock() +
              btn("full", I("maximize"), "plain"),
          ) +
          '</div><div><div class="bottom"><div class="number">' +
          pad(ch + 1) +
          "</div><div><h1>" +
          shows[ch] +
          "</h1>" +
          progress((m / 60) * 100) +
          '<div class="spread"><small>' +
          pad(h) +
          ":00</small><small>" +
          next +
          '</small></div></div><div style="border-left:2px solid #fff5;padding-left:45px"><small>接下来　' +
          next +
          '</small><h2 style="margin-top:14px">' +
          shows[(ch + 1) % 8] +
          '</h2></div></div><div class="spread hint">' +
          row(
            btn("menu", "←　主菜单", "plain") +
              btn("channels", "确定　频道列表", "plain") +
              btn("guide", "→　节目单", "plain") +
              btn("next", "↑ ↓　换台", "plain"),
          ) +
          btn(
            "fav",
            I("star") + (fav.includes(ch) ? "已收藏" : "长按确定收藏"),
            "plain",
          ) +
          "</div></div></section>"
      : "";
  }
  if (page === "menu")
    return (
      '<div class="side">' +
      brand +
      menu
        .map((t, i) =>
          opts[0] && ((opts[2] && [1, 2].includes(i)) || (opts[3] && i === 3))
            ? ""
            : btn("menuitem:" + i, I(iconsM[i]) + t),
        )
        .join("") +
      '<small class="foot">← 返回直播　 ·　 ' +
      clock() +
      "</small></div>"
    );
  if (page === "channels") {
    let a = allowed().filter(
      (i) =>
        [
          fav.includes(i),
          true,
          channels[i].includes("CCTV"),
          channels[i].includes("卫视"),
        ][group],
    );
    return (
      '<div class="side wide"><h2>频道列表</h2><div class="columns"><div class="stack">' +
      ["我的收藏", "全部频道", "央视频道", "卫视频道"]
        .map((t, i) => btn("group:" + i, t, i === group ? "active" : ""))
        .join("") +
      '</div><div class="stack">' +
      (a
        .map((i) =>
          btn(
            "ch:" + i,
            "<small>" +
              pad(i + 1) +
              "</small>" +
              channels[i] +
              (ch === i ? I("radio") : "") +
              (fav.includes(i) ? " ★" : ""),
            ch === i ? "active" : "",
          ),
        )
        .join("") || "暂无收藏") +
      '</div></div><small class="foot">左右切换列表　 ·　 长按确定收藏</small></div>'
    );
  }
  if (page === "guide")
    return (
      '<div class="side right"><h2>' +
      name +
      '　节目单</h2><div class="stack">' +
      Array.from({ length: 24 }, (_, i) =>
        btn(
          "program:" + i,
          pad(i) +
            ":00　" +
            shows[(ch + i - h + 24) % 8] +
            "<small>" +
            (i === h ? "直播中" : i < h && ch % 2 === 0 ? "回看" : "") +
            "</small>",
          i === h ? "active" : "",
        ),
      ).join("") +
      "</div><small>今天　 ·　 " +
      clock() +
      "</small></div>"
    );
  if (page === "films" || page === "series") {
    let lists = [
        ["全部类型", "剧情", "纪录"],
        ["全部地区", "国内", "海外"],
        ["全部年份", "2025", "2024", "2023", "2011"],
        ["最近更新", "热门"],
      ],
      a = ids(titles).filter(
        (i) =>
          i < 6 === (page === "films") &&
          (!filter[0] || (i % 2) + 1 === filter[0]) &&
          (!filter[1] || (Math.floor(i / 2) % 2) + 1 === filter[1]) &&
          (!filter[2] || year(i) == lists[2][filter[2]]),
      );
    a.sort((a, b) => (filter[3] ? b - a : year(b) - year(a)));
    return panel(
      page === "films" ? "电影" : "电视剧",
      row(
        lists
          .map((l, i) => btn("filter:" + i, l[filter[i]] + I("chevron-down")))
          .join(""),
      ) +
        (a.length
          ? '<div class="feature" style="background-image:linear-gradient(90deg,#081423eb,transparent),url(' +
            pic(a[0]) +
            ')"><small>本期精选　 /　 ' +
            year(a[0]) +
            "</small><h2>" +
            titles[a[0]] +
            "</h2><small>" +
            intro[a[0]] +
            "</small></div>"
          : "") +
        cards(a),
    );
  }
  if (page === "detail")
    return (
      '<div class="fill detail">' +
      btn("back", I("arrow-left") + "返回", "plain") +
      "<h1>" +
      titles[movie] +
      "</h1><small>" +
      year(movie) +
      "　 ·　" +
      (movie < 6 ? "电影" : "电视剧") +
      "　 ·　主演　" +
      (movie === 9 ? "孙俪　陈建斌" : "林晓　周远") +
      "</small><p>" +
      intro[movie] +
      "</p>" +
      row(
        btn("play", I("play") + (historyMap[movie] ? "继续观看" : "立即播放")) +
          btn(
            "save",
            I("star") + (saved.includes(movie) ? "取消收藏" : "收藏"),
          ),
      ) +
      (movie >= 6
        ? "<p>选集　 ·　 演示 8 集</p>" +
          row(
            Array.from({ length: 8 }, (_, i) =>
              btn("ep:" + (i + 1), "第 " + (i + 1) + " 集"),
            ).join(""),
          )
        : "") +
      "</div>"
    );
  if (page === "play")
    return (
      '<div class="fill playing"><h1>' +
      (replay || titles[movie] + (movie >= 6 ? "　第 " + ep + " 集" : "")) +
      "</h1>" +
      progress(pos / 18) +
      '<div class="spread">' +
      row(
        btn(
          "pause",
          I(paused ? "play" : "pause") + (paused ? "播放" : "暂停"),
        ) +
          btn("rew", "− 15 秒") +
          btn("ff", "+ 15 秒") +
          (!replay && movie >= 6 && ep < 8 ? btn("nextep", "下一集") : "") +
          (!opts[0] ? btn("advanced", I("settings") + "播放菜单") : "") +
          btn("back", "返回"),
      ) +
      '<small id="elapsed">' +
      time(pos) +
      " / 30:00　模拟播放</small></div></div>"
    );
  if (page === "saved" || page === "history")
    return panel(
      page === "saved" ? "我的收藏" : "观看历史",
      (page === "saved"
        ? row(fav.map((i) => btn("ch:" + i, channels[i])).join(""), "wrap")
        : "") +
        cards(
          page === "saved"
            ? saved
            : Object.keys(historyMap).map(Number).reverse(),
        ),
    );
  if (page === "search") {
    let a = ids(titles).filter(
      (i) => titles[i].includes(q) || initials[i].includes(q.toUpperCase()),
    );
    return panel(
      "影视搜索",
      '<div class="search"><div class="keys"><input id="query" placeholder="输入片名或拼音首字母" maxlength="24"><div class="grid">' +
        [..."ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"]
          .map((k) => btn("letter:" + k, k))
          .join("") +
        "</div><br>" +
        row(
          btn("erase", "退格") +
            btn("clear", "清空") +
            btn("scan", I("smartphone") + "扫码"),
        ) +
        "<br>" +
        row(
          queryHistory.map((t, i) => btn("recent:" + i, "")).join(""),
          "wrap",
        ) +
        "</div>" +
        cards(a) +
        "</div>",
    );
  }
  if (page === "scan")
    return dialog(
      "手机扫码搜索 · 模拟",
      "<p>真实扫码将在电视端接入局域网服务。<br>演示输入会发送到当前搜索页。</p>" +
        row(btn("simulate", "模拟手机输入「甄嬛传」") + btn("back", "取消")),
    );
  if (page === "settings" || page === "advanced") {
    let adv = page === "advanced";
    return panel(
      adv ? "播放设置" : "设置",
      '<div class="stack" style="max-height:815px">' +
        (adv ? controls : settings)
          .map((t, i) =>
            btn(
              (adv ? "adv:" : "opt:") + i,
              t +
                "　" +
                (adv ? choices[i][advanced[i]] : opts[i] ? "已开启" : "关闭"),
            ),
          )
          .join("") +
        (adv
          ? "<p>1920 × 1080　 ·　 25 fps　 ·　 4.2 Mbps（演示）</p>" +
            btn("refresh", "刷新远端配置")
          : (!opts[0] ? btn("advanced", "高级播放菜单") : "") +
            btn("fail", "模拟直播中断") +
            btn("update", "检查更新") +
            ["观看历史", "搜索历史", "缓存"]
              .map((t, i) => btn("wipe:" + i, "清空" + t))
              .join("")) +
        "</div>",
    );
  }
  if (page === "fail")
    return dialog(
      "当前频道暂时无法播放",
      "<p>按确定键重试，按上下键切换频道</p>" + btn("retry", "重新连接"),
    );
  if (page === "update")
    return dialog(
      "发现新版本 · 演示",
      "<p>家视 1.1　改善播放稳定性</p>" +
        row(btn("back", "稍后处理") + btn("install", "模拟更新")),
    );
  if (page === "exit")
    return dialog("已退出家视", "<p>演示已结束</p>" + btn("live", "重新打开"));
}
const buttons = () => Array.from(ui.querySelectorAll("button"));
function select(i) {
  let a = buttons();
  if (!a.length) return;
  focus = Math.min(Math.max(i, 0), a.length - 1);
  a.forEach((b, n) => b.classList.toggle("sel", n === focus));
  a[focus].scrollIntoView({ block: "nearest", inline: "nearest" });
}
function render() {
  tv.classList.toggle("big", opts[0]);
  $("scene").style.backgroundImage =
    "url(" +
    pic(page === "detail" || (page === "play" && !replay) ? movie : ch) +
    ")";
  ui.innerHTML = draw();
  if (page === "search") {
    $("query").value = q;
    ui.querySelectorAll('[data-a^="recent:"]').forEach(
      (b, i) => (b.textContent = queryHistory[i]),
    );
    $("query").oninput = (e) => {
      q = e.target.value;
      render();
      $("query").focus();
    };
  }
  if (page !== "live") select(focus);
}
function start(n, p = 0) {
  replay = "";
  ep = n;
  pos = p;
  historyMap[movie] = { pos, ep };
  paused = false;
  go("play");
}
function act(a) {
  if (!a) return;
  let [k, v] = a.split(":"),
    i = Number(v);
  switch (k) {
    case "back":
      back();
      break;
    case "live":
    case "ch":
      live(k === "ch" ? i : ch);
      break;
    case "full":
      document.fullscreenElement
        ? document.exitFullscreen()
        : document.documentElement.requestFullscreen();
      break;
    case "next":
      zap(1);
      break;
    case "fav":
      toggle(fav, ch);
      break;
    case "menuitem":
      filter = [0, 0, 0, 0];
      if (!i) live();
      else
        go(
          ["", "films", "series", "search", "saved", "history", "settings"][i],
          1,
        );
      break;
    case "channels":
      group = 1;
      go("channels", 4 + Math.max(0, allowed().indexOf(ch)));
      break;
    case "group":
      group = i;
      focus = i;
      render();
      break;
    case "guide":
      go("guide", new Date().getHours());
      break;
    case "program": {
      let h = new Date().getHours();
      if (i === h) live();
      else if (i < h && ch % 2 === 0) {
        replay = "回看 · " + shows[(ch + i - h + 24) % 8];
        pos = 0;
        paused = false;
        go("play");
      } else toast(i < h ? "本频道暂不支持回看" : "节目尚未开始");
      break;
    }
    case "filter":
      filter[i] = (filter[i] + 1) % [3, 3, 5, 2][i];
      render();
      break;
    case "movie":
      movie = i;
      if (page === "search" && q)
        queryHistory = [q, ...queryHistory.filter((x) => x !== q)].slice(0, 3);
      go("detail", 1);
      break;
    case "play":
      start(historyMap[movie]?.ep || 1, historyMap[movie]?.pos || 0);
      break;
    case "save":
      toggle(saved, movie);
      break;
    case "ep":
      start(i);
      break;
    case "pause":
      paused = !paused;
      render();
      break;
    case "rew":
    case "ff":
      pos = Math.min(1800, Math.max(0, pos + (k === "ff" ? 15 : -15)));
      render();
      break;
    case "nextep":
      ep++;
      pos = 0;
      historyMap[movie] = { pos, ep };
      paused = false;
      render();
      break;
    case "letter":
    case "clear":
    case "erase":
    case "recent":
      q =
        k === "letter"
          ? (q + v).slice(0, 24)
          : k === "clear"
            ? ""
            : k === "erase"
              ? q.slice(0, -1)
              : queryHistory[i];
      render();
      break;
    case "simulate":
      q = "甄嬛传";
      back();
      break;
    case "opt":
      opts[i] = !opts[i];
      render();
      break;
    case "adv":
      advanced[i] = (advanced[i] + 1) % choices[i].length;
      render();
      break;
    case "refresh":
      toast("演示配置已刷新");
      break;
    case "wipe":
      if (!i) historyMap = {};
      if (i === 1) queryHistory = [];
      toast("已清空（演示）");
      break;
    case "fail":
      live();
      go("fail");
      setTimeout(() => {
        if (page === "fail") act("retry");
      }, 8000);
      break;
    case "retry":
      toast("正在尝试备用线路…");
      setTimeout(() => {
        if (page === "fail") {
          live();
          toast("已恢复播放");
        }
      }, 900);
      break;
    case "install":
      back();
      toast("已模拟完成更新");
      break;
    default:
      go(k);
  }
}
function move(key) {
  let a = buttons(),
    c = a[focus];
  if (!c) return;
  let vertical = ["Up", "Down"].includes(key),
    sign = ["Up", "Left"].includes(key) ? -1 : 1;
  if (page === "channels" && !vertical) {
    select(sign < 0 ? group : 4);
    return;
  }
  if ((page === "films" || page === "series") && vertical) {
    if (sign === 1 && focus <= 4 && a.length > 5)
      select(5 + Math.max(focus - 1, 0));
    else if (sign === -1 && focus > 4) select(Math.min(focus - 4, 4));
    else if (sign === -1) select(0);
    return;
  }
  if (page === "menu" && key === "Left") {
    back();
    return;
  }
  if (page === "guide" && vertical) {
    select(focus + sign);
    return;
  }
  let best = Infinity,
    n = focus;
  function point(b) {
    let r = b.getBoundingClientRect();
    return vertical
      ? [r.y + r.height / 2, r.x + r.width / 2]
      : [r.x + r.width / 2, r.y + r.height / 2];
  }
  let [x, y] = point(c);
  a.forEach((b, i) => {
    let [u, v] = point(b),
      d = (u - x) * sign,
      w = Math.abs(v - y);
    if (d > 5 && w < d * 2.7 && d + w * 2 < best) {
      best = d + w * 2;
      n = i;
    }
  });
  select(n);
}
ui.onclick = (e) => {
  let b = e.target.closest("button");
  if (b) {
    focus = buttons().indexOf(b);
    act(b.dataset.a);
  } else if (page === "live") act("channels");
};
let hold, numberTimer;
onkeydown = (e) => {
  let k = e.key;
  if (
    e.target.tagName === "INPUT" &&
    !["Enter", "Escape", "ArrowDown"].includes(k)
  )
    return;
  if (e.target.tagName === "INPUT") {
    e.target.blur();
    select(1);
    return;
  }
  if (
    !e.key.startsWith("Arrow") &&
    !["Enter", "Escape", "Backspace", " ", "f", "F", "m", "M"].includes(k) &&
    !/^\d$/.test(k)
  )
    return;
  e.preventDefault();
  if (k === "Escape" || k === "Backspace") {
    back();
    return;
  }
  if (k === "f" || k === "F") {
    act("full");
    return;
  }
  if (k === "Enter") {
    if (e.repeat) return;
    long = false;
    hold = setTimeout(() => {
      let a = buttons()[focus]?.dataset.a;
      if (page === "live" || (page === "channels" && a?.startsWith("ch:"))) {
        long = true;
        toggle(fav, page === "live" ? ch : Number(a.split(":")[1]));
      }
    }, 650);
    return;
  }
  if (page === "live") {
    if (/^\d$/.test(k)) {
      digits += k;
      toast(digits);
      clearTimeout(numberTimer);
      numberTimer = setTimeout(() => {
        let i = Number(digits) - 1;
        digits = "";
        if (page !== "live") return;
        allowed().includes(i) ? live(i) : toast("没有这个频道");
      }, 850);
      return;
    }
    if (k === "ArrowLeft") act("menu");
    else if (k === "ArrowRight") act("guide");
    else if (k === "ArrowUp" || k === "ArrowDown")
      zap(k === "ArrowUp" ? -1 : 1);
    else if (k.toLowerCase() === "m" && !opts[0]) go("advanced", 1);
    else live();
  } else if (page === "fail" && ["ArrowUp", "ArrowDown"].includes(k))
    zap(k === "ArrowUp" ? -1 : 1);
  else if (k.startsWith("Arrow")) move(k.slice(5));
  else if (k === " " && page === "play") act("pause");
};
onkeyup = (e) => {
  if (e.key === "Enter" && hold) {
    clearTimeout(hold);
    hold = null;
    if (!long) act(page === "live" ? "channels" : buttons()[focus]?.dataset.a);
  }
};
onblur = () => {
  clearTimeout(hold);
  hold = null;
};
let lastMove = 0;
onmousemove = () => {
  if (page === "live" && !overlay && Date.now() - lastMove > 500) {
    lastMove = Date.now();
    live();
  }
};
setInterval(() => {
  if (page !== "play" || paused) return;
  pos += Number(choices[3][advanced[3]]);
  if (pos >= 1800) {
    if (movie >= 6 && !replay && ep < 8) {
      act("nextep");
    } else {
      paused = true;
      pos = 1800;
      render();
    }
  }
  if (!replay) historyMap[movie] = { pos, ep };
  $("elapsed").textContent = time(pos) + " / 30:00　模拟播放";
  $("bar").style.width = pos / 18 + "%";
}, 1000);
render();
