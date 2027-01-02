package ink.music.data.lx

import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Starts every script of a folder of real plugins (INK_PLUGINS) and writes what came of each to result.tsv there.
 * With INK_PLUGIN_SEARCH, also searches with each. Not part of the usual run: the plugins are other people's.
 */
class PluginFolderTest {
    @Test fun eachStarts() = runBlocking {
        val folder = System.getenv("INK_PLUGINS")?.let(::File)
        assumeTrue(folder != null)
        val word = System.getenv("INK_PLUGIN_SEARCH")
        val rows = folder!!.listFiles { file -> file.extension == "js" }!!.sorted().chunked(4).flatMap { group ->
            group.map { file -> async(Dispatchers.Default) { file.name + "\t" + report(file.readText(), word) } }.awaitAll()
        }
        File(folder, "result.tsv").writeText(rows.joinToString("\n", postfix = "\n"))
    }

    private suspend fun report(raw: String, word: String?): String {
        if (!commonJs(raw)) return "not a plugin"
        val lines = mutableListOf<String>()
        val note = { line: String -> synchronized(lines) { lines.add(line); Unit } }
        fun why(e: Throwable) = synchronized(lines) { lines.lastOrNull { it.startsWith("error") } }?.lineSequence()?.first() ?: e.message ?: e.javaClass.simpleName
        val start = System.nanoTime()
        val info = runCatching { executeScript(raw, log = note) }.getOrElse { return "FAILED\t" + why(it) }
        val head = "ok\t${(System.nanoTime() - start) / 1_000_000} ms\t${info.text("platform")}\t${info["methods"]?.jsonArray?.size}"
        if (word == null || "search" !in info["methods"].toString()) return head
        val call = buildJsonObject { put("method", "search"); putJsonArray("args") { add(word); add(1); add("music") } }
        val found = runCatching { executeScript(raw, call, 20_000, note)["result"] }.getOrElse { return "$head\tsearch FAILED\t" + why(it) }
        val songs = (found as? JsonObject)?.get("data") as? JsonArray ?: found as? JsonArray
        return "$head\tsearch ${songs?.size}\t" + (songs?.firstOrNull() as? JsonObject)?.text("title")
    }
}
