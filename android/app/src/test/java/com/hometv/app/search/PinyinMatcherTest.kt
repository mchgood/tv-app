package com.hometv.app.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拼音首字母与中英数字轻量匹配器接缝测试（票据 #21 / Q12 / A08）。
 */
class PinyinMatcherTest {

    @Test
    fun `支持拼音首字母匹配常见剧名且大小写不敏感`() {
        assertTrue(PinyinMatcher.matches("甄嬛传", "ZHZ"))
        assertTrue(PinyinMatcher.matches("甄嬛传", "zhz"))
        assertTrue(PinyinMatcher.matches("西游记", "XYJ"))
        assertTrue(PinyinMatcher.matches("西游记", "xy"))
        assertTrue(PinyinMatcher.matches("山海之间", "SHZJ"))
        assertTrue(PinyinMatcher.matches("流浪地球", "LLDQ"))
        assertTrue(PinyinMatcher.matches("庆余年", "QYN"))
        assertTrue(PinyinMatcher.matches("三体", "ST"))
        assertTrue(PinyinMatcher.matches("红楼梦", "HLM"))
        assertFalse(PinyinMatcher.matches("西游记", "ZHZ"))
    }

    @Test
    fun `支持中文、英文、数字及混合标题匹配并忽略标点与空白差异`() {
        assertTrue(PinyinMatcher.matches("甄嬛传", "甄嬛"))
        assertTrue(PinyinMatcher.matches("《甄嬛传》", "甄嬛传"))
        assertTrue(PinyinMatcher.matches("Star Wars 2024", "star"))
        assertTrue(PinyinMatcher.matches("Star Wars 2024", "WARS"))
        assertTrue(PinyinMatcher.matches("Star Wars 2024", "2024"))
        assertTrue(PinyinMatcher.matches("长安3万里", "CA3WL"))
        assertTrue(PinyinMatcher.matches("长安3万里", "3"))
        assertTrue(PinyinMatcher.matches("2001太空漫游", "2001"))
        assertTrue(PinyinMatcher.matches("2001太空漫游", "2001TKMY"))
        assertFalse(PinyinMatcher.matches("2001太空漫游", "2025"))
    }

    @Test
    fun `支持常用多音字在首字母检索中的合理读音匹配`() {
        // “传”可读 zhuàn(Z) 或 chuán(C)
        assertTrue(PinyinMatcher.matches("甄嬛传", "ZHZ"))
        assertTrue(PinyinMatcher.matches("甄嬛传", "ZHC"))
        // “长”可读 cháng(C) 或 zhǎng(Z)
        assertTrue(PinyinMatcher.matches("长安十二时辰", "CASESC"))
        // “重”可读 chóng(C) 或 zhòng(Z)
        assertTrue(PinyinMatcher.matches("重庆森林", "CQSL"))
        assertTrue(PinyinMatcher.matches("重启人生", "CQRS"))
        // “乐”可读 lè(L) 或 yuè(Y)
        assertTrue(PinyinMatcher.matches("欢乐颂", "HLS"))
    }

    @Test
    fun `空白查询或空标题不误匹配`() {
        assertFalse(PinyinMatcher.matches("甄嬛传", ""))
        assertFalse(PinyinMatcher.matches("甄嬛传", "   "))
        assertFalse(PinyinMatcher.matches("", "ZHZ"))
    }
}
