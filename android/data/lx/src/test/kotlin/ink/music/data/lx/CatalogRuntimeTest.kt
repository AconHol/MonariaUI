package ink.music.data.lx

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CatalogRuntimeTest {
    @Test fun commonJsNetworkAndModules() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"term":"A&amp;B"}""").addHeader("Set-Cookie","mock=fixture"))
            val raw = """
                const api = require('axios').create({baseURL:'${server.url("/")}'})
                const crypto = require('crypto-js'), qs = require('qs'), day = require('dayjs'), he = require('he')
                module.exports = {platform:'Test', version:'1', author:'Fixture',
                    async search(q, page, type) {
                        const res = await api.get('/find', {params:{q}, headers:{Cookie:'mock=test','X-Test':'header-value'}})
                        console.log('loaded', type, page)
                        if(typeof process !== 'undefined') throw Error()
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
}
