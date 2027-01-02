package ink.music.data.lx

import ink.music.core.model.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class LxRuntimeTest {
    private val init = """
        /**
         * @name Fixture
         * @description offline only
         * @author Test
         * @homepage https://example.invalid
         * @version 1
         */
        lx.send('inited',{sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['128k','320k']}}})
        lx.send('updateAlert',{log:'test'})
    """.trimIndent()
    private val request = buildJsonObject {
        put("source", "wy")
        put("quality", "HIRES")
        putJsonObject("musicInfo") { put("songmid", 42) }
    }

    @Test fun lyricOnlySourceGetsNoLocalPathAndNoPlaybackCapability() = runBlocking {
        val script = """
            lx.send('inited',{sources:{local:{type:'music',actions:['lyric']},kg:{type:'music',actions:['musicUrl','lyric'],qualitys:['128k']}}})
            lx.on('request',async ({source,action,info})=>{
              if(action!=='lyric' || info.musicInfo.name!=='Test') throw Error()
              return {lyric:'[00:01]Fixture',tlyric:'[00:01]翻译'}
            })
        """
        val meta = executeScript(script)
        assertEquals(setOf("kg"),meta.getValue("sources").jsonObject.keys)
        assertEquals(setOf("local","kg"),meta.getValue("lyricSources").jsonArray.map { it.jsonPrimitive.content }.toSet())
        val local = Track(-7,"Test",listOf(ArtistRef(-1,"Artist")),AlbumRef(-8,"Album","private"),
            45000,Fee.FREE,Quality.STANDARD,true,null,ref="content://private")
        val input = lyricRequest(local,"local")
        assertFalse(input.toString().contains("private"))
        val result = executeScript(script,input)
        assertEquals("[00:01]Fixture",result.text("lyric"))
        assertEquals("[00:01]翻译",result.text("tlyric"))
        assertTrue(executeScript(script.replace("['musicUrl','lyric']","['lyric']")).getValue("sources").jsonObject.isEmpty())
    }

    @Test fun importedKeysAndPictureUseOnlyAdvertisedActions() = runBlocking {
        val mock = """
            const entry = {type:'music',actions:['musicUrl','pic','lyric'],qualitys:['128k']}
            lx.send(lx.EVENT_NAMES.inited,{sources:{kw:entry,mg:entry,tx:entry,kg:entry,wy:entry}})
            lx.on(lx.EVENT_NAMES.request,async ({source,action,info})=>{
              const m = info.musicInfo
              if(action==='pic') return 'https://example.invalid/'+source+'.jpg'
              if(action==='lyric') return {lxlyric:'[00:02]<0,24>OK'}
              return 'https://example.invalid/'+source+'/'+m.songmid+'/'+(m.copyrightId||'')
            })
        """
        val meta = executeScript(mock)
        assertEquals(setOf("kw","kg","tx","wy","mg"),meta.getValue("sources").jsonObject.keys)
        assertEquals(5,meta.getValue("picSources").jsonArray.size)
        val kw = Track(IMPORTED_ID_BASE+1,"Test",listOf(ArtistRef(1,"Artist")),AlbumRef(3,"Album",null),
            45000,Fee.FREE,Quality.STANDARD,true,null,ref="KUWO:42")
        val mg = kw.copy(id = kw.id+1,ref = "MIGU:17:cr")
        for (song in listOf(kw,mg)) {
            val key = requireNotNull(song.lxKey)
            val request = buildJsonObject {
                put("source",key)
                put("quality","STANDARD")
                put("musicInfo",musicInfo(song,emptyMap()))
            }
            assertEquals(if (song == kw) "https://example.invalid/kw/42/" else "https://example.invalid/mg/17/cr",
                executeScript(mock,request).text("url"))
            val lyric = lyricRequest(song,key)
            val words = parseLyrics(executeScript(mock,lyric).text("lyric")!!).lines.single()
            assertEquals("OK",words.text)
            assertEquals(2000L to 24L,words.words!!.single().let { it.startMs to it.durationMs })
            assertEquals("[00:02]Plain",executeScript(mock.replace("lxlyric:'[00:02]<0,24>OK'","lxlyric:'[00:02]OK',lyric:'[00:02]Plain'"),lyric).text("lyric"))
            val pic = JsonObject(lyric + ("action" to JsonPrimitive("pic")))
            assertEquals("https://example.invalid/$key.jpg",executeScript(mock,pic).text("url"))
            assertNull(executeScript(mock.replace("https://example.invalid/","file:///"),pic).text("url"))
        }
    }

    @Test fun metadataOnlyLocalPlaybackHasNullTypeAndNoFileReference() = runBlocking {
        val mock = """
            lx.send('inited',{sources:{local:{type:'music',actions:['musicUrl'],qualitys:[]}}})
            lx.on('request',async ({info})=>{
                if(info.type!==null || JSON.stringify(info).includes('content:')) throw Error()
                return 'https://example.invalid/song'
            })
        """
        val local = Track(-2,"Test",listOf(ArtistRef(1,"Artist")),AlbumRef(3,"Album",null),
            45000,Fee.FREE,Quality.STANDARD,true,null,ref="content://media/private")
        val request = JsonObject(lyricRequest(local,"local") + mapOf("action" to JsonPrimitive("musicUrl"),
            "quality" to JsonPrimitive("STANDARD")))
        assertEquals("https://example.invalid/song",executeScript(mock,request).text("url"))
    }

    @Test fun aScriptIsToldWhatTheSongHasAndNotWhatTheAccountMayHear() {
        fun types(track: Track) = musicInfo(track,emptyMap()).getValue("types").jsonArray.map { it.jsonObject.text("type") }
        val song = Track(1,"Lake",listOf(ArtistRef(1,"A")),AlbumRef(1,"B",null),1000,Fee.VIP,Quality.EXHIGH,true,null)
        assertEquals(listOf("128k","320k","flac"),types(song.copy(songQuality = Quality.LOSSLESS)))
        assertEquals("not known: all of them",listOf("128k","320k","flac","flac24bit"),types(song))
        assertEquals("QQ's and Kugou's say what the song has",listOf("128k","320k"),types(song.copy(id = QQ_ID_BASE + 1)))
        assertEquals(Quality.EXHIGH,song.copy(songQuality = Quality.HIRES).topQuality(custom = false))
    }

    @Test fun prioritySkipsDisabledAndContinuesOnFailure() = runBlocking {
        fun script(id: String) = header(id,init).copy(status = LxStatus.Ready)
        val scripts = listOf(script("a"),script("off").copy(enabled = false),script("b"),script("default"))
        val tried = mutableListOf<String>()
        val result = tryScripts(scripts.orderedLx(listOf("off","b","a"),"default")) {
            tried.add(it.id)
            when (it.id) {
                "default" -> error("fixture")
                "b" -> null
                else -> it.id
            }
        }
        assertEquals("a",result)
        assertEquals(listOf("default","b","a"),tried)
    }

    @Test fun headersUtilitiesAndPromise() = runBlocking {
        val raw = init + """
            lx.on('request',async ({action,info})=>{
              const {buffer,crypto,zlib} = lx.utils
              const data = await zlib.inflate(await zlib.deflate(buffer.from('abc')))
              if (crypto.md5(data)!=='900150983cd24fb0d6963f7d28e17f72') throw Error('md5')
              if (buffer.bufToString(data,'base64')!=='YWJj' || crypto.randomBytes(8).length!==8) throw Error('bytes')
              if (crypto.aesEncrypt(data,'aes-128-ecb',buffer.from('0123456789abcdef')).length!==16) throw Error('aes')
              if (typeof require!=='undefined'||typeof fetch!=='undefined'||lx.env!=='mobile') throw Error('sandbox')
              return 'https://example.invalid/'+lx.currentScriptInfo.name+'/'+info.type
            })
        """
        assertEquals("offline only", header("fixture", raw).description)
        assertEquals("test", executeScript(raw).text("log"))
        assertEquals("https://example.invalid/Fixture/320k", executeScript(raw, request).text("url"))
    }

    @Test fun callbackKeepsItsOwnHeadersAndFallsBackByQuality() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().addHeader("Set-Cookie", "mock=fixture").setBody("""{"url":"https://example.invalid/a"}"""))
            val script = init + """
                lx.on('request', ({source,info})=>new Promise((resolve,reject)=>{
                  if (info.type==='320k') return reject(Error('retry'))
                  lx.request('${server.url("/")}' + source + info.musicInfo.songmid,{headers:{Cookie:'mock=test'}},
                    (err,resp,data)=>err?reject(err):resolve(data.url))
                }))
            """
            val result = executeScript(script, request)
            assertEquals("STANDARD", result.text("quality"))
            assertEquals("https://example.invalid/a", result.text("url"))
            val call = server.takeRequest(1, TimeUnit.SECONDS)!!
            // the script's own cookie; the client keeps none, so there is no other
            assertEquals("mock=test", call.getHeader("Cookie"))
            assertEquals("/wy42", call.path)
        }
    }

    /** An answer that never comes for the best quality must not cost the others their turn. */
    @Test fun hungQualityLeavesTimeForTheNext() = runBlocking {
        val lines = mutableListOf<String>()
        val script = init + """
            lx.on('request', ({info})=> info.type==='320k' ? new Promise(()=>{}) : Promise.resolve('https://example.invalid/b'))
        """
        assertEquals("https://example.invalid/b", executeScript(script, request, 2_000, lines::add).text("url"))
        assertTrue(lines.toString(), lines.any { "320k" in it && TIMED_OUT in it })
    }

    /** What the large packed sources lean on: deadlines raced against requests, intervals, base64, addresses, late starts. */
    @Test fun environmentOfPackedScripts() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"sources\":[\"wy\"]}").setBodyDelay(200, TimeUnit.MILLISECONDS))
            server.enqueue(MockResponse().setBody(okio.Buffer().write(byteArrayOf(0, -1, 7))).addHeader("Set-Cookie", "a=1").addHeader("Set-Cookie", "b=2"))
            val script = """
                'use strict'
                const { EVENT_NAMES, request, on, send, utils } = globalThis.lx
                function check(value, name) { if (!value) throw new Error('check ' + name) }
                const get = (url, options) => new Promise((resolve, reject) => {
                  request(url, options, (error, response) => error ? reject(error) : resolve(response))
                })
                const deadline = (promise, ms) => Promise.race([promise, new Promise((_, reject) => setTimeout(() => reject(new Error('deadline')), ms))])
                let ticks = 0
                const id = setInterval(() => { if (++ticks === 3) clearInterval(id) }, 20)
                Promise.reject(new Error('nobody listens'))
                get('${server.url("/config")}').then(({ body }) => {
                  send(EVENT_NAMES.inited, { sources: Object.fromEntries(body.sources.map(key => [key, { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] }])) })
                })
                on(EVENT_NAMES.request, async ({ info }) => {
                  check(ticks === 3, 'interval')
                  check(atob(btoa('a\u00ff')) === 'a\u00ff' && btoa('Hi') === 'SGk=', 'base64')
                  check(utils.buffer.bufToString(utils.buffer.from('_-8=', 'base64'), 'hex') === 'ffef', 'url base64')
                  check(utils.buffer.from('abc').toString('hex') === '616263', 'buffer')
                  check(new TextDecoder().decode(new TextEncoder().encode('雪')) === '雪', 'text')
                  check(new TextDecoder('gbk').decode(new Uint8Array([0xd1, 0xa9])) === '雪', 'gbk')
                  const url = new URL('../b?x=1&y=%E9%9B%AA#z', 'https://example.invalid:8443/a/c/d')
                  url.searchParams.set('x', '2 3')
                  check(url.href === 'https://example.invalid:8443/a/b?x=2+3&y=%E9%9B%AA#z', url.href)
                  check(url.origin === 'https://example.invalid:8443' && url.searchParams.get('y') === '雪', 'params')
                  check(new URLSearchParams({ a: 1, b: '&' }).toString() === 'a=1&b=%26', 'query')
                  check(!URL.canParse('nothing'), 'invalid')
                  const file = await deadline(get('${server.url("/file")}', { binary: true, headers: { cookie: 'own=1', 'User-Agent': 'lx-music-request/2.0.0' } }), 10000)
                  check(file.body.length === 3 && file.body[1] === 255 && file.headers['set-cookie'] === 'a=1, b=2', 'binary')
                  check(/native code/.test(request.toString()) && !/native code/.test(check.toString()), 'native')
                  const late = await deadline(new Promise(() => {}), 50).catch(error => error.message)
                  return 'https://example.invalid/' + late + '/' + info.musicInfo.songmid
                })
            """
            val lines = mutableListOf<String>()
            val start = System.nanoTime()
            val result = try { executeScript(script, request, 8_000, lines::add) } catch (e: ScriptError) { throw AssertionError(lines.toString(), e) }
            assertEquals("https://example.invalid/deadline/42", result.text("url"))
            // the ten-second deadline that lost its race does not hold the answer back
            assertTrue((System.nanoTime() - start) / 1_000_000 < 6_000)
            assertTrue(lines.any { "nobody listens" in it })
            assertEquals("lx-music-request/2.0.0", server.run { takeRequest(); takeRequest() }.getHeader("User-Agent"))
        }
    }

    @Test fun engineStaysOpenBetweenCalls() = runBlocking {
        val runtime = ScriptRuntime(init + """
            let count = 0
            lx.on('request', async () => 'https://example.invalid/' + ++count)
        """) {}
        try {
            assertEquals(setOf("wy"), runtime.describe().getValue("sources").jsonObject.keys)
            val urls = withTimeout(10_000) { List(3) { async { runtime.call(request, 5_000).text("url") } }.awaitAll() }
            assertEquals((1..3).map { "https://example.invalid/$it" }.toSet(), urls.toSet())
        } finally { runtime.close() }
        assertEquals(CRASHED, (runCatching { withTimeout(5_000) { runtime.call(request, 5_000) } }.exceptionOrNull() as ScriptError).reason)
    }

    @Test fun failuresSayWhy() = runBlocking {
        suspend fun reason(script: String, call: JsonObject? = null): ScriptError {
            val lines = mutableListOf<String>()
            return runCatching { executeScript(script, call, 5_000, lines::add) }.exceptionOrNull() as? ScriptError ?: throw AssertionError(lines.toString())
        }
        assertEquals("ReferenceError: 'nothing' is not defined", reason("nothing()").detail)
        assertEquals(NOT_STARTED, reason("const a = 1").reason)
        assertEquals("Error: no key", reason("setTimeout(()=>{ throw Error('no key') }, 20)").detail)
        reason("lx.send('inited',{sources:{xm:{type:'music',actions:['musicUrl'],qualitys:['128k']}}})").let {
            assertEquals(UNSUPPORTED, it.reason)
            assertEquals("xm", it.detail)
        }
        assertEquals("Error: login first", reason("lx.send('inited',{status:false,message:'login first'})").detail)
        assertEquals("Error: paid", reason("$init\nlx.on('request', async ()=>{ throw Error('paid') })", request).detail)
    }

    @Test fun consoleShowsEverythingButKeys() = runBlocking {
        val log = SourceLog()
        executeScript("""$init
            const loop = {}; loop.self = loop
            console.log('song', {name:'雪', hash:'0123456789abcdef0123456789abcdef'}, [1,2], null, undefined)
            console.error(new TypeError('bad'), loop)
            console.warn('GET https://example.invalid/url?id=42&key=0123456789abcdef0123 token: abcdefgh then more')
        """, log = log::add)
        val text = log.lines.value.joinToString("\n")
        assertTrue(text, "log song {\"name\":\"雪\",\"hash\":\"0123456789abcdef0123456789abcdef\"} [1,2] null undefined" in text)
        assertTrue(text, "error TypeError: bad" in text && "[object Object]" in text)
        assertTrue(text, "url?id=42&key=… token: … then more" in text)
    }

    @Test fun cancellationAndInvalidUrl() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("late").setBodyDelay(5, TimeUnit.SECONDS))
            val raw = init + """
                lx.on('request', async () => {
                  const cancel = lx.request('${server.url("/")}',{},()=>{ throw Error('cancelled') })
                  cancel()
                  return 'file:///private'
                })
            """
            assertEquals(BROKEN, (withTimeout(3000) { runCatching { executeScript(raw, request) } }.exceptionOrNull() as ScriptError).reason)
        }
    }

    @Test fun aScriptWithoutANetworkIsToldFromOneWithoutTheSong() = runBlocking {
        suspend fun offline(url: String, waitMs: Long = 5_000): Boolean {
            // as many scripts do: what went wrong is not passed on
            val runtime = ScriptRuntime(init + """
                lx.on('request', () => new Promise((resolve, reject) => lx.request('$url',{},(error,reply) => reject(Error('no song')))))
            """) {}
            try {
                runtime.describe()
                val since = runtime.watch()
                val error = runCatching { runtime.call(request, waitMs) }.exceptionOrNull() as ScriptError
                return since(error.reason == TIMED_OUT)
            } finally { runtime.close() }
        }
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(404))
        assertFalse(offline(server.url("/").toString()))
        server.enqueue(MockResponse().setBody("late").setHeadersDelay(20, TimeUnit.SECONDS))
        assertTrue("no reply in time", offline(server.url("/").toString(), 1_500))
        val closed = server.url("/").toString()
        server.shutdown()
        assertTrue("nobody there", offline(closed))
    }

    @Test fun timeoutAndBadScriptAreContained() = runBlocking {
        assertTrue(runCatching { executeScript("!@#") }.isFailure)
        assertTrue(runCatching { executeScript("while (true) {}", timeoutMs = 250) }.isFailure)
        assertTrue(runCatching { executeScript("lx.send('inited', {})") }.isFailure)
        assertEquals("test", executeScript(init + "\nlx.on('request', async ()=>'')").text("log"))
        assertTrue(runCatching { executeScript("const f = () => f() + 1; f()") }.isFailure)
    }
}
