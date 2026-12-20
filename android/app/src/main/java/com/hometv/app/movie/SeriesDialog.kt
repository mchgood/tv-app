package com.hometv.app.movie


import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.hometv.app.R

/**
 * 豆瓣推荐命中片源后的电视剧选集对话框：
 * 浏览和选集期间保留底层直播不中断，仅在明确选择某集起播时进入全屏点播播放器。
 */
class SeriesDialog(
    private val host: ComponentActivity,
    private val drama: Series,
) : Dialog(host, android.R.style.Theme_Material_NoActionBar_Fullscreen) {

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(
        value: String,
        size: Float = 18f,
        color: Int = Color.WHITE,
        bold: Boolean = false,
    ) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }

    private fun focusButton(textValue: String, size: Float = 18f): Button = Button(context).apply {
        text = textValue
        textSize = size
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundResource(R.drawable.bg_focus_button)
        isFocusable = true
        isFocusableInTouchMode = true
        minimumHeight = dp(48)
        setPadding(dp(16), dp(10), dp(16), dp(10))
    }

    init {
        var activeSeason = drama.defaultSeason()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xff081322.toInt())
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }

        // 上半区：海报 + 作品信息 + 快速起播
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }

        val posterView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xff121f32.toInt())
            loadPoster(drama.poster)
        }
        headerRow.addView(posterView, LinearLayout.LayoutParams(dp(168), dp(244)))

        val infoColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, 0, 0)
        }
        infoColumn.addView(
            label(drama.title, size = 28f, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        val metaText = buildString {
            drama.year?.let { append("$it · ") }
            if (drama.seasons.size > 1) {
                append("共 ${drama.seasons.size} 季 · ")
            }
            append("${activeSeason.displayTitle} · 共 ${drama.totalEpisodeCount} 集")
        }
        val metaView = label(metaText, size = 16f, color = 0xff75bcff.toInt())
        infoColumn.addView(metaView)

        infoColumn.addView(
            label(
                "演员 · ${drama.actors.ifBlank { "暂无" }}",
                size = 16f,
                color = 0xffcad5e6.toInt(),
            ).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        infoColumn.addView(
            label(
                drama.summary.ifBlank { "暂无简介" },
                size = 16f,
                color = 0xffe4ebf5.toInt(),
            ).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            },
        )

        val quickPlayButton = focusButton(
            "立即播放 ${activeSeason.episodes.first().shortLabel}",
            size = 19f,
        ).apply {
            setOnClickListener {
                val firstEp = activeSeason.episodes.first()
                launchEpisode(drama, activeSeason.seasonNumber, firstEp.episodeNumber)
            }
        }
        infoColumn.addView(
            LinearLayout(context).apply {
                addView(quickPlayButton)
                addView(com.hometv.app.ui.overlay.favoriteButton(host, com.hometv.app.history.VodFavoriteItem.fromSeries(drama)))
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )

        headerRow.addView(
            infoColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(headerRow)

        // 选集标题与当前聚焦分集副标题
        val episodeSectionHeader = label(
            "选集 · ${activeSeason.displayTitle}（共 ${activeSeason.episodes.size} 集）",
            size = 19f,
            bold = true,
        ).apply {
            setPadding(dp(4), dp(14), dp(4), dp(6))
        }
        val episodeFocusHint = label(
            "方向键选择任意集按确定起播 · 返回键回到电视剧墙",
            size = 14f,
            color = 0xffcad5e6.toInt(),
        )

        // 季切换栏（仅多季展示）
        val seasonBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(4))
        }

        // 分集网格容器（按行排布可聚焦按钮，遥控器焦点零死角）
        val episodesGridContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }

        fun renderEpisodes(season: SeriesSeason) {
            activeSeason = season
            quickPlayButton.text = "立即播放 ${season.episodes.first().shortLabel}"
            metaView.text = buildString {
                drama.year?.let { append("$it · ") }
                if (drama.seasons.size > 1) append("共 ${drama.seasons.size} 季 · ")
                append("${season.displayTitle} · 共 ${drama.totalEpisodeCount} 集")
            }
            episodeSectionHeader.text = "选集 · ${season.displayTitle}（共 ${season.episodes.size} 集）"
            episodesGridContainer.removeAllViews()

            val columns = 5
            season.episodes.chunked(columns).forEach { rowEpisodes ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                rowEpisodes.forEach { ep ->
                    val epButton = focusButton(ep.shortLabel, size = 18f).apply {
                        contentDescription = ep.fullLabel
                        setOnFocusChangeListener { _, hasFocus ->
                            if (hasFocus) {
                                episodeFocusHint.text = if (ep.title.isNotBlank()) {
                                    "当前选中：${ep.fullLabel} · 按确定立即起播"
                                } else {
                                    "当前选中：${ep.shortLabel} · 按确定立即起播"
                                }
                            }
                        }
                        setOnClickListener {
                            launchEpisode(drama, season.seasonNumber, ep.episodeNumber)
                        }
                    }
                    row.addView(
                        epButton,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            setMargins(dp(6), dp(6), dp(6), dp(6))
                        },
                    )
                }
                // 补齐最后一行空白占位，保证按钮宽度均匀对齐
                repeat(columns - rowEpisodes.size) {
                    row.addView(
                        View(context),
                        LinearLayout.LayoutParams(0, 1, 1f).apply {
                            setMargins(dp(6), dp(6), dp(6), dp(6))
                        },
                    )
                }
                episodesGridContainer.addView(row)
            }
        }

        if (drama.seasons.size > 1) {
            val seasonButtons = mutableListOf<Button>()
            fun refreshSeasonHighlight() {
                seasonButtons.forEachIndexed { idx, btn ->
                    val s = drama.seasons[idx]
                    val current = s.seasonNumber == activeSeason.seasonNumber
                    btn.text = if (current) "${s.displayTitle} ✓" else s.displayTitle
                    btn.setTextColor(if (current) 0xff75bcff.toInt() else Color.WHITE)
                }
            }
            drama.seasons.forEach { season ->
                val sBtn = focusButton(season.displayTitle, size = 16f).apply {
                    setOnClickListener {
                        renderEpisodes(season)
                        refreshSeasonHighlight()
                    }
                }
                seasonButtons.add(sBtn)
                seasonBar.addView(
                    sBtn,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { rightMargin = dp(10) },
                )
            }
            refreshSeasonHighlight()
            root.addView(seasonBar)
        }

        root.addView(episodeSectionHeader)
        root.addView(episodeFocusHint)

        renderEpisodes(activeSeason)

        val episodeScroll = ScrollView(context).apply {
            isFocusable = false
            addView(episodesGridContainer)
        }
        root.addView(
            episodeScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply { topMargin = dp(6) },
        )

        setContentView(root)
        quickPlayButton.requestFocus()
    }

    private fun launchEpisode(series: Series, seasonNumber: Int, episodeNumber: Int) {
        val intent = MoviePlayerActivity.createSeriesIntent(
            context = host,
            series = series,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
        host.startActivity(intent)
    }
}
