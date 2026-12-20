package com.hometv.app.search.lan

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 一次手机扫码搜索的短时会话元数据（日志输出自动脱敏，不暴露完整令牌）。
 */
data class PhoneSearchSession(
    val id: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
) {
    val ttlMs: Long get() = (expiresAtMs - createdAtMs).coerceAtLeast(0L)

    override fun toString(): String =
        "PhoneSearchSession(id=***, createdAtMs=$createdAtMs, expiresAtMs=$expiresAtMs)"
}

/**
 * 校验手机访问某会话 URL 时的状态结果。
 */
sealed interface SessionCheckResult {
    data class Active(val session: PhoneSearchSession) : SessionCheckResult
    data object Gone : SessionCheckResult
}

/**
 * 校验手机提交搜索关键词时的结果。
 */
sealed interface KeywordSubmissionResult {
    data class Accepted(val keyword: String) : KeywordSubmissionResult
    data object SessionGone : KeywordSubmissionResult
    data class InvalidKeyword(val reason: String) : KeywordSubmissionResult
}

/**
 * 手机扫码搜索一次性短时会话管理器（票据 #26 / Q12 / Q46 / A08）：
 * - 每次打开搜索页生成高熵随机短时令牌，默认 5 分钟过期；
 * - 仅当前活跃且未过期的会话接受输入；
 * - 开启新会话、到达过期时间或退出搜索页主动注销后，所有旧会话一律失效（对应 HTTP 410）。
 */
class PhoneSearchSessionManager(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    val ttlMs: Long = DEFAULT_TTL_MS,
    val maxKeywordLength: Int = MAX_KEYWORD_LENGTH,
    private val tokenGenerator: () -> String = ::generateSecureSessionToken,
) {
    init {
        require(ttlMs > 0L) { "会话有效期必须大于 0 毫秒" }
        require(maxKeywordLength > 0) { "关键词最大长度必须大于 0" }
    }

    private val lock = Any()
    private var currentSession: PhoneSearchSession? = null

    /**
     * 开启新的短时会话并立即使任何旧会话失效。
     */
    fun openSession(): PhoneSearchSession = synchronized(lock) {
        val now = clockMs()
        val token = tokenGenerator()
        require(token.isNotBlank()) { "会话令牌不能为空" }
        val session = PhoneSearchSession(
            id = token,
            createdAtMs = now,
            expiresAtMs = now + ttlMs,
        )
        currentSession = session
        session
    }

    /**
     * 立即注销当前会话（退出搜索页或 Activity 停止时调用）。
     */
    fun closeSession() = synchronized(lock) {
        currentSession = null
    }

    /**
     * 返回当前仍处于有效期内的活跃会话；若已过期或已注销则清理并返回 null。
     */
    fun activeSession(): PhoneSearchSession? = synchronized(lock) {
        activeSessionLocked()
    }

    /**
     * 检查传入会话标识是否对应当前未过期会话。
     */
    fun checkSession(sessionId: String?): SessionCheckResult = synchronized(lock) {
        val active = activeSessionLocked() ?: return SessionCheckResult.Gone
        if (sessionId.isNullOrEmpty() || !constantTimeEquals(active.id, sessionId)) {
            return SessionCheckResult.Gone
        }
        SessionCheckResult.Active(active)
    }

    /**
     * 原子校验会话状态与提交关键词：
     * - 会话无效/过期/已注销 -> [KeywordSubmissionResult.SessionGone]（绝不操作电视或污染搜索框）；
     * - 关键词为空或超过最大长度 -> [KeywordSubmissionResult.InvalidKeyword]；
     * - 校验通过 -> [KeywordSubmissionResult.Accepted]。
     */
    fun submitKeyword(sessionId: String?, rawKeyword: String?): KeywordSubmissionResult = synchronized(lock) {
        val active = activeSessionLocked() ?: return KeywordSubmissionResult.SessionGone
        if (sessionId.isNullOrEmpty() || !constantTimeEquals(active.id, sessionId)) {
            return KeywordSubmissionResult.SessionGone
        }
        val normalized = normalizeKeyword(rawKeyword)
            ?: return KeywordSubmissionResult.InvalidKeyword("请输入有效搜索关键词")
        if (normalized.length > maxKeywordLength) {
            return KeywordSubmissionResult.InvalidKeyword("搜索关键词不能超过 $maxKeywordLength 个字符")
        }
        KeywordSubmissionResult.Accepted(normalized)
    }

    private fun activeSessionLocked(): PhoneSearchSession? {
        val session = currentSession ?: return null
        if (clockMs() >= session.expiresAtMs) {
            currentSession = null
            return null
        }
        return session
    }

    private fun normalizeKeyword(raw: String?): String? {
        if (raw == null) return null
        // 将控制字符（含换行/制表符）折叠为空格，去除首尾空白
        val cleaned = buildString(raw.length) {
            var lastWasSpace = false
            for (ch in raw) {
                if (Character.isISOControl(ch) || ch == '\u0000') {
                    if (!lastWasSpace && isNotEmpty()) {
                        append(' ')
                        lastWasSpace = true
                    }
                } else {
                    append(ch)
                    lastWasSpace = ch.isWhitespace()
                }
            }
        }.trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    companion object {
        /** 默认扫码会话有效期：5 分钟。 */
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L

        /** 单次关键词最大字符数，与搜索历史上限保持一致。 */
        const val MAX_KEYWORD_LENGTH = 64

        private const val SESSION_TOKEN_BYTES = 16
        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
        private val secureRandom = SecureRandom()

        fun generateSecureSessionToken(): String {
            val bytes = ByteArray(SESSION_TOKEN_BYTES)
            secureRandom.nextBytes(bytes)
            val chars = CharArray(SESSION_TOKEN_BYTES * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[v ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
            }
            return String(chars)
        }

        private fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(
                a.toByteArray(StandardCharsets.UTF_8),
                b.toByteArray(StandardCharsets.UTF_8),
            )
    }
}
