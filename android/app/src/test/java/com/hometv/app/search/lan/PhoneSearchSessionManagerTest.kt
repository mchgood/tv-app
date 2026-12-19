package com.hometv.app.search.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机扫码搜索一次性短时会话管理器单元测试（票据 #26 / Q46 / A08）。
 */
class PhoneSearchSessionManagerTest {

    @Test
    fun `开启会话生成高熵唯一令牌并在有效期内接受关键词提交`() {
        var nowMs = 1_000_000L
        val manager = PhoneSearchSessionManager(
            clockMs = { nowMs },
            ttlMs = 300_000L,
        )

        val session = manager.openSession()
        assertTrue("会话令牌应不少于 24 个 URL 安全字符", session.id.length >= 24)
        assertTrue("会话令牌仅允许 URL 安全字符", session.id.matches(Regex("^[a-zA-Z0-9_-]+$")))
        assertEquals(1_000_000L, session.createdAtMs)
        assertEquals(1_300_000L, session.expiresAtMs)
        assertEquals(session, manager.activeSession())
        assertFalse("日志与 toString 不得暴露完整会话令牌", session.toString().contains(session.id))

        assertTrue(manager.checkSession(session.id) is SessionCheckResult.Active)

        val accepted = manager.submitKeyword(session.id, "  甄嬛传  ")
        assertEquals(KeywordSubmissionResult.Accepted("甄嬛传"), accepted)

        // 有效期内可连续修正关键词
        nowMs = 1_299_999L
        assertEquals(
            KeywordSubmissionResult.Accepted("ZHZ"),
            manager.submitKeyword(session.id, "ZHZ"),
        )
    }

    @Test
    fun `会话到期或注销后旧会话一律返回失效`() {
        var nowMs = 500_000L
        val manager = PhoneSearchSessionManager(
            clockMs = { nowMs },
            ttlMs = 60_000L,
        )

        val first = manager.openSession()
        // 严格到达过期时刻即失效
        nowMs = 560_000L
        assertEquals(SessionCheckResult.Gone, manager.checkSession(first.id))
        assertEquals(KeywordSubmissionResult.SessionGone, manager.submitKeyword(first.id, "甄嬛传"))
        assertNull(manager.activeSession())

        // 重新打开后主动注销（模拟退出搜索页）
        nowMs = 600_000L
        val second = manager.openSession()
        assertNotEquals(first.id, second.id)
        manager.closeSession()
        assertNull(manager.activeSession())
        assertEquals(SessionCheckResult.Gone, manager.checkSession(second.id))
        assertEquals(KeywordSubmissionResult.SessionGone, manager.submitKeyword(second.id, "甄嬛传"))
    }

    @Test
    fun `开启新会话立即使旧会话失效且伪造令牌返回失效`() {
        var nowMs = 100_000L
        val manager = PhoneSearchSessionManager(
            clockMs = { nowMs },
            ttlMs = 300_000L,
        )

        val oldSession = manager.openSession()
        val newSession = manager.openSession()
        assertNotEquals(oldSession.id, newSession.id)

        assertEquals(SessionCheckResult.Gone, manager.checkSession(oldSession.id))
        assertEquals(KeywordSubmissionResult.SessionGone, manager.submitKeyword(oldSession.id, "甄嬛传"))
        assertEquals(KeywordSubmissionResult.SessionGone, manager.submitKeyword("forged-session-id", "甄嬛传"))
        assertEquals(
            KeywordSubmissionResult.Accepted("西游记"),
            manager.submitKeyword(newSession.id, "西游记"),
        )
    }

    @Test
    fun `空关键词、纯控制字符与超长关键词被拒绝且不影响当前有效会话`() {
        val manager = PhoneSearchSessionManager(
            clockMs = { 10_000L },
            ttlMs = 300_000L,
            maxKeywordLength = 64,
        )
        val session = manager.openSession()

        assertTrue(manager.submitKeyword(session.id, "") is KeywordSubmissionResult.InvalidKeyword)
        assertTrue(manager.submitKeyword(session.id, "   \t\r\n  ") is KeywordSubmissionResult.InvalidKeyword)
        assertTrue(
            manager.submitKeyword(session.id, "字".repeat(65)) is KeywordSubmissionResult.InvalidKeyword,
        )

        // 边界 64 字符应合法通过，且会去除嵌入换行符
        val maxLenKeyword = "剧".repeat(64)
        assertEquals(
            KeywordSubmissionResult.Accepted(maxLenKeyword),
            manager.submitKeyword(session.id, maxLenKeyword),
        )
        assertEquals(
            KeywordSubmissionResult.Accepted("甄嬛 传"),
            manager.submitKeyword(session.id, "甄嬛\r\n传"),
        )
    }
}
