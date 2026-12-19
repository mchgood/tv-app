package com.hometv.app

import com.hometv.app.model.*
import org.junit.Assert.*
import org.junit.Test

class FamilyPolicyTest {
    @Test fun defaultAndNumberRespectGroup() {
        val channels = listOf("a", "b").mapIndexed { index, id -> Channel(id, index + 1, id, "直播", lines = emptyList()) }
        val config = RemoteConfig(1, defaultChannelId = "a", channels = channels)
        val group = config.restricted(FamilyRules(blockedChannels = listOf("a")))
        assertEquals("b", group.findDefaultChannel()?.id)
        assertEquals(listOf(2), group.channels.map { it.number })
        assertEquals("a", config.restricted(FamilyRules()).findDefaultChannel()?.id)
        assertNull(config.restricted(FamilyRules(blockedChannels = listOf("a", "b"))).findDefaultChannel())
    }

    @Test fun missingCategoryAndKeywords() {
        val rules = FamilyRules(blockedCategories = listOf("恐怖"), blockedKeywords = listOf("Night"))
        assertFalse(rules.allowsVod("电影", ""))
        assertFalse(rules.allowsVod("电影", "喜剧 恐怖片"))
        assertFalse(rules.allowsVod("NIGHT", "喜剧"))
        assertTrue(rules.allowsVod("电影", "喜剧"))
        assertFalse(FamilyRules().allowsVod("电影", "成人"))
    }
}
