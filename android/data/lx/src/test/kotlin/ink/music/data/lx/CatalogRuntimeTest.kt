package ink.music.data.lx

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test

class CatalogRuntimeTest {
    @Test fun commonJsNetworkAndModules() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"term":"A&amp;B"}""").addHeader("Set-Cookie","mock=fixture"))
            val raw = """
                const api = require('axios').create({baseURL:'${server.url("/")}'})
                const crypto = require('crypto-js'), qs = require('qs'), day = require('dayjs'), he = require('he')
                module.exports = {platform:'Test', version:'1', author:'Fixture', supportedSearchType:['music','playlist'],
                    async search(q, page, type) {
                        const res = await api.get('/find', {params:{q}, headers:{Cookie:'mock=test','X-Test':'header-value'}})
                        console.log('loaded', type, page)
                        return [he.decode(res.data.term), crypto.MD5('abc').toString(), day('2026-01-02').format('YYYY'),
                                qs.stringify({a:1}), type]
                    }, getPlaylistInfo() {} }
            """
            val log = SourceLog()
            assertEquals("Test", executeScript(raw).text("platform"))
            val req = Json.parseToJsonElement("""{"method":"search","args":["query-value",1,"sheet"]}""").jsonObject
            val result = executeScript(raw, req, log = log::add)
            assertEquals(listOf("A&B","900150983cd24fb0d6963f7d28e17f72","2026","a=1","playlist"),
                result.getValue("result").jsonArray.map { it.jsonPrimitive.content })
            val call = server.takeRequest()
            assertEquals("mock=test", call.getHeader("Cookie"))
            assertEquals("/find?q=query-value", call.path)
            val lines = log.lines.value.joinToString()
            assertTrue(lines.contains("/find 200"))
            assertTrue(lines.contains("loaded playlist 1"))
            assertFalse(lines.contains("query-value") || lines.contains("header-value"))
        }
    }
    @Test fun unsupportedAndRedaction() = runBlocking {
        val log = SourceLog()
        assertTrue(runCatching { executeScript("module.exports = require('fs')", log = log::add) }.isFailure)
        assertTrue(log.lines.value.any { "unsupported module fs" in it })
        repeat(510) { log.add("line $it") }
        log.add("console { \"token\": \"sensitive\" }")
        assertEquals(500,log.lines.value.size)
        assertFalse(log.lines.value.last().contains("sensitive"))
    }

    /** [body] is what the plugin's search does; what it returns comes back. */
    private suspend fun ask(body: String, state: PluginState = PluginState(), more: String = "", log: SourceLog = SourceLog()): JsonElement {
        val raw = "module.exports = {platform:'Test', $more async search(query, page, type) { $body }}"
        val request = Json.parseToJsonElement("""{"method":"search","args":["q",1,"music"]}""").jsonObject
        return executeScript(raw, request, log = log::add, state = state).getValue("result")
    }
    private fun JsonElement.list() = jsonArray.map { it.jsonPrimitive.content }
    private fun serve(answer: (RecordedRequest) -> MockResponse) = MockWebServer().apply {
        dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = answer(request) }
    }

    @Test fun everyModuleOfTheInterface() = runBlocking {
        val found = ask("""
            const $ = require('cheerio').load('<ul><li class="a">one</li><li>two</li></ul>')
            const big = require('big-integer'), { createClient, AuthType } = require('webdav')
            return [$('li').eq(1).text(), $('.a').attr('class'), big('9007199254740993').add(1).toString(), typeof createClient, AuthType.Password,
                Buffer.from('abc').toString('base64'), require('he').decode('&lt;'), require('axios').default === require('axios'),
                typeof require('cheerio').default.load, typeof require('@react-native-cookies/cookies').get]
        """)
        assertEquals(listOf("two", "a", "9007199254740994", "function", "password", "YWJj", "<", "true", "function", "function"), found.list())
    }

    @Test fun theLastsOfAnOldPluginStillWork() = runBlocking {
        // the forms compilers write: an ES module turned into CommonJS, and the exports object by itself
        assertEquals("Old", executeScript("Object.defineProperty(exports,'__esModule',{value:true}); const a = require('axios'); exports.default = {platform:'Old', async search() { return a.default.get }}").text("platform"))
        assertEquals("This", executeScript("this.platform = 'This'; exports.search = async () => []").text("platform"))
        assertEquals("Window", executeScript("window.a = 1; global.b = self.a; module.exports = {platform: b === 1 ? 'Window' : '', async search() {}}").text("platform"))
    }

    @Test fun axiosTellsWhatWentWrong() = runBlocking {
        serve { request ->
            when (request.path) {
                "/gone" -> MockResponse().setResponseCode(404).setBody("""{"why":"no"}""")
                "/away" -> MockResponse().setResponseCode(302).setHeader("Location", "/there").addHeader("Set-Cookie", "a=1").addHeader("Set-Cookie", "b=2")
                "/there" -> MockResponse().setBody("arrived " + request.getHeader("Cookie"))
                "/gbk" -> MockResponse().setHeader("Content-Type", "text/plain; charset=gbk").setBody(okio.Buffer().write("歌词".toByteArray(charset("GBK"))))
                "/post" -> MockResponse().setBody(request.getHeader("Content-Type") + "|" + request.body.readUtf8())
                else -> MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
            }
        }.use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val found = ask("""
                const axios = require('axios'), base = '$base'
                const gone = await axios.get(base + '/gone').catch(e => e)
                const away = await axios.get(base + '/away', { maxRedirects: 0, validateStatus: () => true })
                const there = await axios(base + '/there')
                const broken = await axios.get(base + '/broken').catch(e => e)
                const source = axios.CancelToken.source(); source.cancel('enough')
                const stopped = await axios.get(base + '/there', { cancelToken: source.token }).catch(e => axios.isCancel(e) + e.message)
                const post = await axios.post(base + '/post', { a: 1 }), form = await axios.post(base + '/post', new URLSearchParams({ a: 'b c' }))
                const quiet = axios.create({ baseURL: base }); quiet.interceptors.response.use(r => r.data)
                return [gone.response.status, gone.response.data.why, axios.isAxiosError(gone), away.status, away.headers.location, away.headers['set-cookie'].length,
                    there.data, there.request.responseURL, broken.code, stopped, post.data, form.data, await quiet.get('/gbk')]
            """)
            assertEquals(listOf("404", "no", "true", "302", "/there", "2", "arrived a=1; b=2", "$base/there", "ERR_NETWORK", "trueenough",
                """application/json|{"a":1}""", "application/x-www-form-urlencoded;charset=utf-8|a=b+c", "歌词"), found.list())
        }
    }

    @Test fun cookiesStayWithTheirPluginAndTheirSite() = runBlocking {
        serve { request -> MockResponse().setBody(request.getHeader("Cookie").orEmpty()).apply { if (request.path == "/in") addHeader("Set-Cookie", "kept=1; Path=/") } }.use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val state = PluginState()
            ask("await fetch('$base/in'); return []", state)
            val found = ask("""
                const axios = require('axios'), base = '$base', text = async (url, init) => (await fetch(url, init)).text()
                return [await text(base + '/'), await text(base + '/', { credentials: 'omit' }), await text(base + '/', { headers: { Cookie: 'own=2' } }),
                    (await axios.get(base + '/', { headers: { Cookie: 'own=2' }, withCredentials: true })).data]
            """, state)
            assertEquals(listOf("kept=1", "", "own=2", "own=2; kept=1"), found.list())
            assertEquals("another plugin has none of it", listOf(""), ask("return [await (await fetch('$base/')).text()]").list())
        }
    }

    @Test fun whatIsStoredAndFilledIn() = runBlocking {
        val file = java.io.File.createTempFile("plugin", ".json").also { it.delete() }
        try {
            val state = PluginState(file).apply { variables = """{"url":"https://fixture.invalid/home","password":"four-words"}""" }
            val log = SourceLog()
            val first = ask("""
                const store = require('musicfree/storage')
                store.setItem('a', '1'); store.setItem('b', { c: 2 }); store.session.setItem('s', 'now')
                console.log('uses ' + env.getUserVariables().password)
                return [env.userVariables.url, env.os, process.env === env, store.getItem('none') === null]
            """, state, log = log)
            assertEquals(listOf("https://fixture.invalid/home", "android", "true", "true"), first.list())
            assertFalse("the log does not keep what the user filled in", log.lines.value.joinToString().contains("four-words"))
            val again = PluginState(file)
            assertEquals(listOf("1", """{"c":2}""", "true"), ask("const s = require('@musicfree/storage'); const r = [s.getItem('a'), s.getItem('b'), s.session.getItem('s') === null]; s.removeItem('a'); return r", again).list())
            assertEquals(listOf("true"), ask("return [require('musicfree/storage').getItem('a') === null]", PluginState(file)).list())
        } finally { file.delete() }
        val told = executeScript("module.exports = {platform:'Test', async search() {}, userVariables:[{key:'url',name:'Address',hint:'https'},{name:'no key'},{key:'pw',type:'password'}]}")
        assertEquals(listOf("url", "pw"), told.getValue("userVariables").jsonArray.map { it.jsonObject.text("key") })
    }

    @Test fun aFolderOverWebDav() = runBlocking {
        serve { request ->
            if (request.getHeader("Authorization") != okhttp3.Credentials.basic("me", "secret")) MockResponse().setResponseCode(401)
            else if (request.method != "PROPFIND") MockResponse().setResponseCode(405)
            else MockResponse().setResponseCode(207).setHeader("Content-Type", "application/xml").setBody("""<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">
                <D:response><D:href>/music/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
                <D:response><D:href>/music/a%20song.mp3</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>12</D:getcontentlength><D:getcontenttype>audio/mpeg</D:getcontenttype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
                </D:multistatus>""")
        }.use { server ->
            val found = ask("""
                const client = require('webdav').createClient('${server.url("/")}', { username: 'me', password: 'secret' })
                const files = await client.getDirectoryContents('/music')
                return [files.length, files[0].basename, files[0].type, files[0].size, client.getFileDownloadLink(files[0].filename)]
            """)
            assertEquals(listOf("1", "a song.mp3", "file", "12", "http://me:secret@${server.hostName}:${server.port}/music/a%20song.mp3"), found.list())
        }
    }

    @Test fun playlistsAreAskedForByTheWordThePluginKnows() = runBlocking {
        suspend fun words(more: String, type: String = "sheet"): List<String> {
            val raw = "let asked = []; module.exports = {platform:'Test', $more async search(q, page, type) { asked.push(type); return {data: type === 'playlist' ? [] : [{asked}]} }}"
            val result = executeScript(raw, Json.parseToJsonElement("""{"method":"search","args":["q",1,"$type"]}""").jsonObject).getValue("result").jsonObject
            return result.getValue("data").jsonArray.firstOrNull()?.jsonObject?.getValue("asked")?.list().orEmpty()
        }
        assertEquals(listOf("playlist", "sheet"), words(""))
        assertEquals(listOf("sheet"), words("supportedSearchType:['music','sheet'],"))
        assertEquals(emptyList<String>(), words("supportedSearchType:['playlist'],"))
        // lyrics: as such where the plugin knows them, else the songs they belong to
        assertEquals(listOf("music"), words("", "lyric"))
        assertEquals(listOf("lyric"), words("supportedSearchType:['music','lyric'],", "lyric"))
    }

    @Test fun formsAndFiles() = runBlocking {
        serve { request -> MockResponse().setBody(request.getHeader("Content-Type")!!.substringBefore(';') + "\n" + request.body.readUtf8()) }.use { server ->
            val sent = ask("""
                const form = new FormData(); form.append('a', '1'); form.append('f', new Blob(['hello'], { type: 'text/plain' }), 'x.txt')
                const signal = AbortSignal.abort(), stopped = await fetch('${server.url("/")}', { signal }).catch(e => e.name)
                return [await (await fetch('${server.url("/")}', { method: 'POST', body: form })).text(), stopped, structuredClone({ a: [1, new Date(5)] }).a[1].getTime(),
                    await new Blob(['ab', new Uint8Array([99])]).text(), new Response('{"x":3}').status, (await new Response('{"x":3}').json()).x]
            """).list()
            assertTrue(sent[0], sent[0].startsWith("multipart/form-data\n--") && "name=\"a\"\r\n\r\n1\r\n" in sent[0] && "filename=\"x.txt\"\r\nContent-Type: text/plain\r\n\r\nhello\r\n" in sent[0])
            assertEquals(listOf("AbortError", "5", "abc", "200", "3"), sent.drop(1))
        }
    }

    @Test fun aSubscriptionListsPlugins() {
        assertEquals(listOf("https://fixture.invalid/a.js", "https://fixture.invalid/b.js"),
            subscription("""{"desc":"x","plugins":[{"name":"A","url":"https://fixture.invalid/a.js"},{"name":"B","url":"https://fixture.invalid/b.js","version":"1"},{"url":"https://fixture.invalid/a.js"},{"url":"javascript:x"}]}"""))
        assertNull(subscription("module.exports = {platform: 'Test'}"))
        assertNull(subscription("""{"plugins":[]}"""))
    }
}
