package ink.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** One picture, one address: NetEase hands the same cover out from p1…p4 (see [secureUrl]). */
class CoverUrlTest {
    @Test fun neteaseHostsBecomeOne() {
        assertEquals("https://p1.music.126.net/abc==/109951.jpg", secureUrl("http://p3.music.126.net/abc==/109951.jpg"))
        assertEquals("https://p1.music.126.net/abc==/109951.jpg?param=200y200", secureUrl("https://p4.music.126.net/abc==/109951.jpg?param=200y200"))
        assertEquals("https://p1.music.126.net/abc==/109951.jpg", secureUrl("https://p1.music.126.net/abc==/109951.jpg"))
    }

    @Test fun otherAddressesStayAsTheyAre() {
        assertEquals("https://example.com/p2.music.126.net/a.jpg", secureUrl("https://example.com/p2.music.126.net/a.jpg"))
        assertEquals("http://example.com/a.jpg", secureUrl("http://example.com/a.jpg"))
        assertEquals("https://imgsrc.baidu.com/x.jpg", secureUrl("https://imgsrc.baidu.com/x.jpg"))
        assertEquals("sample://cover/3", secureUrl("sample://cover/3"))
    }

    @Test fun theSamePictureFromAnotherHostIsNotANewOne() {
        assertEquals(revealKey("http://p2.music.126.net/abc==/1.jpg"), revealKey("https://p3.music.126.net/abc==/1.jpg?param=64y64"))
        assertNotEquals(revealKey("https://p2.music.126.net/abc==/1.jpg"), revealKey("https://p2.music.126.net/abd==/2.jpg"))
    }
}
