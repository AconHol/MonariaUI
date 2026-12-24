package ink.music.data.repo

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/** Keeps everything the app itself asks for on https. As a network interceptor it sees redirects too. */
internal object HttpsOnly : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (!url.isHttps) throw IOException("No cleartext to ${url.host}")
        return chain.proceed(chain.request())
    }
}
