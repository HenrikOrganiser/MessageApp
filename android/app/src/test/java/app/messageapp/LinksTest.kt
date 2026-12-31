package app.messageapp

import org.junit.Assert.assertEquals
import org.junit.Test

class LinksTest {
    private fun links(text: String) = Links.find(text).map { text.substring(it.start, it.end) }

    @Test fun finding() {
        assertEquals(listOf("https://example.com/a?b=1&c=å#d"), links("See https://example.com/a?b=1&c=å#d."))
        assertEquals(listOf("www.example.com", "http://example.org"), links("(www.example.com), or http://example.org!"))
        assertEquals(listOf("https://example.com/Name_(place)"), links("(https://example.com/Name_(place))"))
        assertEquals(listOf("HTTPS://EXAMPLE.COM"), links("HTTPS://EXAMPLE.COM\nnext line"))
        assertEquals(listOf<String>(), links("me@www.example.com https:// www. javascript:alert(1) file:///a example.com"))
        assertEquals("https://www.example.com", Links.target("www.example.com"))
    }

    @Test fun hiddenTextStaysHidden() {
        val (text, parts) = Hidden.split("Go to https://example.com/secret now, www.example.org", listOf(Span(26, 32)))
        val (closed, dots) = Hidden.shown(text, null)
        assertEquals(listOf("www.example.org"), Links.find(closed, dots).map { closed.substring(it.start, it.end) })
        val (open, _) = Hidden.shown(text, parts)
        assertEquals(listOf("https://example.com/secret", "www.example.org"), Links.find(open, emptyList()).map { open.substring(it.start, it.end) })
    }
}
