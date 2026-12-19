package com.hometv.app.search

import java.nio.charset.Charset
import java.util.Locale

/**
 * 轻量级纯 Kotlin 拼音首字母与中英数字匹配器（兼容 Android 6.0，无外部重依赖）：
 * - 支持中文、英文（大小写不敏感）、数字及混合关键词子串匹配；
 * - 支持汉字拼音首字母匹配（例如“甄嬛传”→ ZHZ、“西游记”→ XYJ、“长安3万里”→ CA3WL）；
 * - 优先查多音字与常见影视二级字表，其余常用简体汉字通过 GBK 一级字拼音区间映射，
 *   并在匹配时按字符候选集滑动校验，避免组合爆炸。
 */
object PinyinMatcher {

    private val gbkCharset: Charset? = runCatching {
        if (Charset.isSupported("GBK")) Charset.forName("GBK") else null
    }.getOrNull()

    /**
     * GB2312 一级汉字（3755 字）按拼音顺序分段起点（不含 I / U / V）。
     */
    private val gb2312Starts = intArrayOf(
        0xB0A1, // A
        0xB0C5, // B
        0xB2C1, // C
        0xB4EE, // D
        0xB6EA, // E
        0xB7A2, // F
        0xB8C1, // G
        0xB9FE, // H
        0xBBF7, // J
        0xBFA6, // K
        0xC0AC, // L
        0xC2E8, // M
        0xC4C3, // N
        0xC5B6, // O
        0xC5BE, // P
        0xC6DA, // Q
        0xC8BB, // R
        0xC8F6, // S
        0xCBFA, // T
        0xCDDA, // W
        0xCEF4, // X
        0xD1B9, // Y
        0xD4D1, // Z
    )
    private const val GB2312_FIRST_LEVEL_END = 0xD7F9
    private const val GB2312_LETTERS = "ABCDEFGHJKLMNOPQRSTWXYZ"

    /**
     * 常用多音字与 GB2312 二级/GBK 常见影视用字首字母表（支持单字多个候选首字母）。
     */
    private val specialInitials: Map<Char, String> = mapOf(
        // 关键测试片库与高发影视二级/扩展字
        '甄' to "Z",
        '嬛' to "HX",
        '皓' to "H",
        '宸' to "C",
        '岚' to "L",
        '瑾' to "J",
        '曦' to "X",
        '懿' to "Y",
        '翊' to "Y",
        '弈' to "Y",
        '烨' to "Y",
        '祺' to "Q",
        '茗' to "M",
        '萱' to "X",
        '薇' to "W",
        '沐' to "M",
        '汐' to "X",
        '洛' to "L",
        '璃' to "L",
        '魅' to "M",
        '殇' to "S",
        '镖' to "B",
        '枭' to "X",
        '穹' to "Q",
        '弑' to "S",
        '烬' to "J",
        '诛' to "Z",
        '谍' to "D",
        '诡' to "G",
        '瞳' to "T",
        '狩' to "S",
        '侠' to "X",
        '曜' to "Y",
        '玄' to "X",
        '琅' to "L",
        '琊' to "Y",
        '芈' to "M",
        '延' to "Y",
        '禧' to "X",
        '璎' to "Y",
        '珞' to "L",
        '祯' to "Z",
        '胤' to "Y",
        '雍' to "Y",
        '乾' to "Q",
        '霆' to "T",
        '逍' to "X",
        '遥' to "Y",
        '倩' to "Q",
        '岚' to "L",
        '魇' to "Y",
        '麒' to "Q",
        '麟' to "L",
        '凤' to "F",
        '凰' to "H",
        '蛟' to "J",
        '鲲' to "K",
        '鹏' to "P",
        '玺' to "X",
        '璟' to "J",
        '晏' to "Y",
        '洵' to "X",
        '琛' to "C",
        '嫣' to "Y",
        '绾' to "W",
        '姝' to "S",
        '玥' to "Y",
        '璇' to "X",
        '珩' to "H",
        '峥' to "Z",
        '昊' to "H",
        '煜' to "Y",
        '旻' to "M",
        '晟' to "S",
        '曜' to "Y",
        '韬' to "T",
        '睿' to "R",
        '翊' to "Y",
        // 常见多音字（首字符为最常用或剧名高发读音）
        '传' to "ZC",
        '长' to "CZ",
        '重' to "CZ",
        '乐' to "LY",
        '行' to "XH",
        '藏' to "CZ",
        '都' to "DZ",
        '朝' to "CZ",
        '调' to "DT",
        '弹' to "DT",
        '恶' to "EW",
        '给' to "GJ",
        '会' to "HK",
        '降' to "JX",
        '觉' to "JX",
        '解' to "JX",
        '奇' to "QJ",
        '强' to "QJ",
        '盛' to "SC",
        '宿' to "SX",
        '着' to "Z",
        '还' to "H",
        '和' to "H",
        '干' to "G",
        '单' to "DS",
        '查' to "CZ",
        '仇' to "CQ",
        '区' to "QO",
        '曾' to "ZC",
        '沈' to "S",
        '任' to "R",
        '秘' to "MB",
        '朴' to "PB",
        '柏' to "B",
        '校' to "XJ",
        '率' to "SL",
        '模' to "M",
        '露' to "L",
        '落' to "L",
        '绿' to "L",
        '血' to "X",
        '塞' to "S",
        '参' to "CS",
        '差' to "C",
        '数' to "S",
        '说' to "SY",
        '度' to "D",
        '量' to "L",
        '省' to "SX",
        '佛' to "F",
        '阿' to "A",
        '刹' to "SC",
    )

    /**
     * 判断候选标题是否匹配用户输入的查询词（中文 / 英文 / 数字 / 拼音首字母）。
     */
    fun matches(title: String, query: String): Boolean {
        val normalizedQuery = normalizeForSearch(query)
        if (normalizedQuery.isEmpty()) return false
        val normalizedTitle = normalizeForSearch(title)
        if (normalizedTitle.isEmpty()) return false

        // 1. 直接子串匹配（覆盖中文、英文、数字及混合精确/模糊输入）
        if (normalizedTitle.contains(normalizedQuery)) {
            return true
        }

        // 2. 仅当查询词仅含 ASCII 字母与数字时，执行拼音首字母序列匹配
        if (!isAsciiAlphaNumeric(normalizedQuery)) {
            return false
        }
        val queryUpper = normalizedQuery.uppercase(Locale.ROOT)
        val tokenCandidates = buildInitialCandidates(normalizedTitle)
        return matchesInitialSequence(tokenCandidates, queryUpper)
    }

    /**
     * 判断查询词是否为纯 ASCII 字母/数字（常用于遥控器拼音首字母或编号输入）。
     */
    fun isAsciiQuery(query: String): Boolean {
        val normalized = normalizeForSearch(query)
        return normalized.isNotEmpty() && isAsciiAlphaNumeric(normalized)
    }

    /**
     * 提取文本的主拼音首字母串（保留 ASCII 字母与数字，汉字取首选首字母）。
     */
    fun primaryInitials(text: String): String {
        val normalized = normalizeForSearch(text)
        if (normalized.isEmpty()) return ""
        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            val candidates = initialsForChar(ch)
            if (candidates.isNotEmpty()) {
                sb.append(candidates[0])
            }
        }
        return sb.toString()
    }

    /**
     * 将文本规整为便于检索比较的形式：全角转半角、英文小写、移除空白与常见标点符号。
     */
    internal fun normalizeForSearch(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val half = toHalfWidth(ch)
            if (half.isWhitespace() || isIgnoredPunctuation(half)) continue
            sb.append(
                if (half in 'A'..'Z') half.lowercaseChar() else half,
            )
        }
        return sb.toString()
    }

    internal fun toHalfWidth(ch: Char): Char = when {
        ch == '\u3000' -> ' '
        ch in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar()
        else -> ch
    }

    private fun isIgnoredPunctuation(ch: Char): Boolean =
        ch in "《》「」『』【】[]()（）:：·・-—_./,，。!！?？'\"“”‘’~～;；、"

    private fun isAsciiAlphaNumeric(text: String): Boolean =
        text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

    private fun buildInitialCandidates(normalizedTitle: String): List<String> {
        val list = ArrayList<String>(normalizedTitle.length)
        for (ch in normalizedTitle) {
            val candidates = initialsForChar(ch)
            if (candidates.isNotEmpty()) {
                list.add(candidates)
            }
        }
        return list
    }

    private fun initialsForChar(ch: Char): String {
        if (ch in 'a'..'z') return ch.uppercaseChar().toString()
        if (ch in 'A'..'Z' || ch in '0'..'9') return ch.toString()

        specialInitials[ch]?.let { return it }

        val charset = gbkCharset ?: return ""
        val bytes = ch.toString().toByteArray(charset)
        if (bytes.size != 2) return ""
        val code = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        if (code < gb2312Starts[0] || code > GB2312_FIRST_LEVEL_END) return ""

        var lo = 0
        var hi = gb2312Starts.lastIndex
        var found = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (gb2312Starts[mid] <= code) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return GB2312_LETTERS[found].toString()
    }

    private fun matchesInitialSequence(candidates: List<String>, queryUpper: String): Boolean {
        val m = queryUpper.length
        val n = candidates.size
        if (m == 0 || m > n) return false
        for (start in 0..(n - m)) {
            var matched = true
            for (offset in 0 until m) {
                if (queryUpper[offset] !in candidates[start + offset]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }
}
