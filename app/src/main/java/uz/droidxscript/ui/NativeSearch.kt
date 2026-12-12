package uz.droidxscript.ui

internal object NativeSearch {
    private val loaded by lazy {
        try {
            System.loadLibrary("droidx_search")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic private external fun offsets(text: CharArray, query: CharArray, exact: Boolean): IntArray?

    fun tryFind(text: String, query: String, exact: Boolean): IntArray? {
        if (!loaded || text.length > 512 * 1024 || query.length > text.length) return null
        return try {
            offsets(text.toCharArray(), query.toCharArray(), exact)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }
}
