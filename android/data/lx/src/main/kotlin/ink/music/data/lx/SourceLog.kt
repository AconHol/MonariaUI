package ink.music.data.lx

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * What one script and its requests had to say, newest last. Scripts never see an account, so their own lines are kept
 * whole for whoever is finding out why one fails; only the values of what looks like a key or a cookie are masked, as
 * the log is there to be copied and passed on.
 */
internal class SourceLog {
    val lines = MutableStateFlow(emptyList<String>())
    /** Its script is gone: whoever keeps it on disk stops. */
    @Volatile var dropped = false
    fun add(line: String) {
        val clean = LocalTime.now().format(clock) + " " + redact(line)
        lines.update { (it + clean).takeLast(LIMIT) }
    }
    companion object {
        const val LIMIT = 500
        private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")
        private val query = Regex("""([?&][\w.\[\]%-]{1,64}=)[^&#\s"'<>\\]{17,}""")
        private val secret = Regex("""(?i)((?<![a-z])(?:set-cookie2?|cookie2?|authorization|bearer|password|passwd|music_u|[\w-]*(?:token|secret|sign|signature|apikey|api_key|api-key|access_key|vkey|musickey|session|phone|uin))\\?["']?\s*[:= ]\s*\\?["']?)(?!\s)([^\s"',;&}\\]{4,})""")
        private val opaque = Regex("""[\w-]{48,}""")
        fun redact(raw: String): String {
            val text = raw.take(2000).replace("\r", "").replace("\t", "  ").trimEnd()
            return opaque.replace(secret.replace(query.replace(text, "$1…"), "$1…"), "…")
        }
    }
}
