package uz.droidxscript.ui

import kotlin.system.measureNanoTime
import kotlin.random.Random

private fun medianMicros(expected: IntArray, search: () -> IntArray): Long {
    repeat(10) { check(search().contentEquals(expected)) }
    val samples = LongArray(31) {
        val result: IntArray
        val timing = measureNanoTime { result = search() }
        check(result.contentEquals(expected))
        timing / 1000
    }
    return samples.sorted()[samples.size / 2]
}

fun main() {
    val random = Random(29)
    repeat(300) {
        val text = CharArray(500) { "aABCb012"[random.nextInt(8)] }.concatToString()
        val query = text.substring(0, random.nextInt(1, 10))
        val exact = random.nextBoolean()
        check(findMatchesKotlin(text, query, exact).contentEquals(NativeSearch.tryFind(text, query, exact)))
    }
    check(NativeSearch.tryFind("Я", "я", false) == null)
    check(NativeSearch.tryFind("🚀Я", "Я", true)!!.contentEquals(intArrayOf(2)))
    println("Median microseconds for 31 samples including JNI copies")
    val code = "const value = await droidx.device.getInfo()\n".repeat(5000)
    for ((name, text, query) in listOf(
        Triple("small", code.take(4096), "DroidX"),
        Triple("normal", code, "DroidX"),
        Triple("dense", code, "e"),
        Triple("prefix", "a".repeat(65536), "a".repeat(128) + "b"),
    )) {
        for (exact in listOf(false, true)) {
            val expected = findMatchesKotlin(text, query, exact)
            val kotlin = medianMicros(expected) { findMatchesKotlin(text, query, exact) }
            val rust = medianMicros(expected) { checkNotNull(NativeSearch.tryFind(text, query, exact)) }
            println("$name exact=$exact hits=${expected.size} Kotlin=$kotlin Rust=$rust")
        }
    }
}
