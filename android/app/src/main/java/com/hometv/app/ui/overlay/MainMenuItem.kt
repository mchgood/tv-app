package com.hometv.app.ui.overlay

/**
 * 左侧主菜单固定 7 项（严格对齐 prototype/tv.js 顺序）。
 */
enum class MainMenuItem(val title: String) {
    LIVE_TV("电视直播"),
    MOVIES("电影"),
    SERIES("电视剧"),
    SEARCH("搜索"),
    FAVORITES("我的收藏"),
    HISTORY("观看历史"),
    SETTINGS("设置"),
}
