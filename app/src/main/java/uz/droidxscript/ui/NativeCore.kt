package uz.droidxscript.ui

import uz.droidxscript.BuildConfig

/** The Android adapter is optional. Kotlin always owns Unicode case folding. */
internal object NativeCore {
    private const val SEARCH_LIMIT = 512 * 1024

    val available by lazy {
        BuildConfig.RUST_CORE && try {
            System.loadLibrary("droidx_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic private external fun searchV1(text: CharArray, query: CharArray, exact: Boolean, limit: Int): IntArray?
    @JvmStatic private external fun tokensV1(text: CharArray): IntArray?

    fun find(text: String, query: String, exact: Boolean, limit: Int): IntArray? {
        if (!available || text.length > SEARCH_LIMIT || query.length > text.length) return null
        if (query.isEmpty() || limit <= 0) return IntArray(0)
        val hits = try {
            searchV1(text.toCharArray(), query.toCharArray(), exact, limit)
        } catch (_: UnsatisfiedLinkError) {
            null
        } ?: return null
        // Only allow ordered, disjoint ranges to reach Replace All.
        if (hits.size > limit) return null
        var end = 0
        for (start in hits) {
            if (start < end || start > text.length - query.length) return null
            end = start + query.length
        }
        return hits
    }

    fun tokens(code: String): List<JsToken>? {
        if (!available || code.length > MAX_HIGHLIGHT_CHARS) return null
        val spans = try {
            tokensV1(code.toCharArray())
        } catch (_: UnsatisfiedLinkError) {
            null
        } ?: return null
        return decodeTokens(spans, code.length)
    }

    internal fun decodeTokens(spans: IntArray, length: Int): List<JsToken>? {
        if (spans.size % 3 != 0 || spans.size / 3 > length) return null
        val result = ArrayList<JsToken>(spans.size / 3)
        var previousEnd = 0
        var i = 0
        while (i < spans.size) {
            val start = spans[i++]
            val end = spans[i++]
            if (start < previousEnd || end <= start || end > length) return null
            val type = when (spans[i++]) {
                1 -> JsTokenType.KEYWORD
                2 -> JsTokenType.LITERAL
                3 -> JsTokenType.BUILTIN
                4 -> JsTokenType.STRING
                5 -> JsTokenType.COMMENT
                6 -> JsTokenType.NUMBER
                else -> return null
            }
            result.add(JsToken(start, end, type))
            previousEnd = end
        }
        return result
    }
}
