package ink.music.data.repo

import java.io.IOException
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** The platform lets http:// through (imported sources need it), so the app's own client keeps itself to https. */
class HttpsOnlyTest {
    @Test fun ownRequestsStayOnHttps() = MockWebServer().use { server ->
        server.start()
        val local = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1")) }
        val own = OkHttpClient.Builder().dns(local).addNetworkInterceptor(HttpsOnly).build()
        fun url(host: String) = "http://$host:${server.port}/a".toHttpUrl()
        fun get(client: OkHttpClient, host: String) = client.newCall(Request.Builder().url(url(host)).build()).execute().use { it.code }
        assertThrows(IOException::class.java) { get(own, "example.com") }
        assertEquals(0, server.requestCount)
        // what sources hand out goes through a client without it
        server.enqueue(MockResponse())
        val open = own.newBuilder().apply { networkInterceptors().clear() }.build()
        assertEquals(200, get(open, "example.com"))
    }
}
