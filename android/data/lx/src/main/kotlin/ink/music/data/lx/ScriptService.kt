package ink.music.data.lx

import android.app.Service
import android.content.*
import android.os.*
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*

internal fun Context.scriptFile(id: String) = File(noBackupFilesDir, "lx/${UUID.fromString(id)}.js")

private const val CALL = 1
private const val CANCEL = 2
private const val LOGS = 3
private const val FORGET = 4
/** The most scripts kept open at once in the worker process. */
private const val OPEN = 3
private const val IDLE_MS = 60_000L

/** Crashes in native JS execution stay in the worker process. Binder carries only IDs and bounded JSON. */
class ScriptService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val open = LinkedHashMap<String, Worker>(8, 0.75f, true)

    private class Worker(val stamp: String, val output: Output, val runtime: ScriptRuntime) {
        var calls = 0
        fun close() { runtime.close(); output.close() }
    }

    /** A script's lines go out as they are written, so a run that never ends still leaves its log. */
    private class Output(scope: CoroutineScope) {
        private val lines = ArrayDeque<String>()
        private val wake = Channel<Unit>(Channel.CONFLATED)
        @Volatile var target: Messenger? = null
        private val pump = scope.launch { for (signal in wake) { flush(); delay(100) } }
        fun add(line: String) {
            synchronized(lines) {
                if (lines.size >= SourceLog.LIMIT) lines.removeFirst()
                lines.addLast(line.take(2000))
            }
            wake.trySend(Unit)
        }
        fun flush() {
            val to = target ?: return
            while (true) {
                val chunk = synchronized(lines) { ArrayList<String>().apply { while (size < 64 && lines.isNotEmpty()) add(lines.removeFirst()) } }
                if (chunk.isEmpty()) return
                val message = Message.obtain().apply { what = LOGS; data = Bundle().apply { putStringArrayList("logs", chunk) } }
                try { to.send(message) } catch (_: RemoteException) { return }
            }
        }
        fun close() { pump.cancel() }
    }

    private fun worker(id: String): Worker {
        val file = scriptFile(id)
        val stamp = "${file.lastModified()}:${file.length()}"
        synchronized(open) { open[id]?.takeIf { it.stamp == stamp }?.let { it.calls++; return it } }
        val raw = file.inputStream().use { it.readLimited().decodeToString() }
        synchronized(open) {
            open.remove(id)?.close()
            for ((key, old) in open.entries.toList()) if (open.size >= OPEN && old.calls == 0) open.remove(key)?.close()
            val output = Output(scope)
            return Worker(stamp, output, ScriptRuntime(raw, output::add)).also { it.calls++; open[id] = it }
        }
    }

    private fun discard(id: String, only: Worker? = null) {
        synchronized(open) { if (only == null || open[id] === only) open.remove(id)?.close() else only.close() }
    }

    private suspend fun answer(id: String, request: JsonObject?, timeout: Long, reply: Messenger): Bundle {
        val result = Bundle()
        var worker: Worker? = null
        try {
            worker = worker(id)
            worker.output.target = reply
            val runtime = worker.runtime
            val text = withTimeout(timeout) { if (request == null) runtime.describe() else runtime.call(request, timeout) }.toString()
            if (text.length <= 320_000) result.putString("result", text) else throw ScriptError(TOO_LARGE)
        } catch (e: TimeoutCancellationException) {
            result.putString("error", TIMED_OUT)
            // one that did not even start, or sits in a loop, is of no use to the next call
            if (request == null || worker?.runtime?.stuck == true) discard(id, worker)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ScriptError) {
            result.putString("error", e.reason)
            result.putString("detail", e.detail)
            if (request == null || e.reason == CRASHED || e.reason == NOT_STARTED) discard(id, worker)
        } catch (e: Throwable) {
            result.putString("error", BROKEN)
            result.putString("detail", e.message ?: e.javaClass.simpleName)
            discard(id, worker)
        } finally {
            worker?.let { synchronized(open) { it.calls-- }; it.output.flush() }
        }
        return result
    }

    private val receiver = Messenger(Handler(Looper.getMainLooper()) { message ->
        val token = message.data.getString("token").orEmpty()
        val id = message.data.getString("id")
        when (message.what) {
            CANCEL -> jobs.remove(token)?.cancel()
            FORGET -> if (id != null) discard(id)
            CALL -> {
                val request = message.data.getString("request")
                val timeout = message.data.getLong("timeout")
                val reply = message.replyTo
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val data = answer(id!!, request?.let { Json.parseToJsonElement(it).jsonObject }, timeout, reply)
                        try { reply.send(Message.obtain().apply { this.data = data }) } catch (_: RemoteException) {}
                    } finally { jobs.remove(token) }
                }
                jobs[token] = job
                job.start()
            }
        }
        true
    })

    override fun onBind(intent: Intent) = receiver.binder
    override fun onDestroy() {
        synchronized(open) { open.values.forEach { it.close() }; open.clear() }
        scope.cancel()
        super.onDestroy()
    }
}

/** What came of a call: the script's answer, or which of the fixed texts says why there is none, and its own words. */
internal class ScriptResult(val value: JsonObject?, val error: String? = null, val detail: String? = null)

/** The app's end. The worker stays bound for a minute after the last call: from song to song a script keeps its engine. */
internal class ScriptClient(private val context: Context, private val scope: CoroutineScope) {
    private inner class Link : ServiceConnection {
        val remote = CompletableDeferred<Messenger>()
        val pending = ConcurrentHashMap<String, CompletableDeferred<Bundle>>()
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote.complete(Messenger(binder)) }
        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) = lost()
        fun lost() {
            synchronized(this@ScriptClient) { if (link === this) link = null }
            remote.completeExceptionally(RemoteException())
            pending.values.forEach { it.complete(Bundle().apply { putString("error", CRASHED) }) }
            runCatching { context.unbindService(this) }
        }
    }
    private var link: Link? = null
    private var users = 0
    private var idle: Job? = null

    private fun acquire(): Link? = synchronized(this) {
        idle?.cancel()
        val current = link ?: Link().also {
            if (!context.bindService(Intent(context, ScriptService::class.java), it, Context.BIND_AUTO_CREATE)) {
                runCatching { context.unbindService(it) }
                return null
            }
            link = it
        }
        users++
        current
    }

    private fun release() {
        synchronized(this) {
            if (--users > 0) return
            idle = scope.launch {
                delay(IDLE_MS)
                synchronized(this@ScriptClient) {
                    if (users == 0) link?.let { link = null; runCatching { context.unbindService(it) } }
                }
            }
        }
    }

    private fun message(kind: Int, fill: Bundle.() -> Unit) = Message.obtain().apply { what = kind; data = Bundle().apply(fill) }

    fun forget(id: String) {
        val remote = synchronized(this) { link }?.remote ?: return
        if (remote.isCompleted) scope.launch { runCatching { remote.await().send(message(FORGET) { putString("id", id) }) } }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun execute(id: String, request: JsonObject?, timeoutMs: Long, log: (String) -> Unit): ScriptResult {
        val link = acquire() ?: return ScriptResult(null, CRASHED)
        val token = UUID.randomUUID().toString()
        val response = CompletableDeferred<Bundle>()
        link.pending[token] = response
        val reply = Messenger(Handler(Looper.getMainLooper()) {
            if (it.what == LOGS) it.data.getStringArrayList("logs")?.forEach(log) else response.complete(it.data)
            true
        })
        try {
            // the worker keeps the time itself; this end only waits a little longer, for its process to start
            val data = withTimeoutOrNull(timeoutMs + 8_000) {
                link.remote.await().send(message(CALL) {
                    putString("token", token)
                    putString("id", id)
                    putString("request", request?.toString())
                    putLong("timeout", timeoutMs)
                }.apply { replyTo = reply })
                response.await()
            } ?: return ScriptResult(null, TIMED_OUT)
            val value = data.getString("result")?.let { Json.parseToJsonElement(it).jsonObject }
            return ScriptResult(value, data.getString("error"), data.getString("detail"))
        } catch (_: RemoteException) {
            return ScriptResult(null, CRASHED)
        } finally {
            link.pending.remove(token)
            if (!response.isCompleted) runCatching { link.remote.getCompleted().send(message(CANCEL) { putString("token", token) }) }
            release()
        }
    }
}
