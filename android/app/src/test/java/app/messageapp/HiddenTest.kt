package app.messageapp

import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenTest {
    private fun spans(vararg s: Pair<Int, Int>) = s.map { Span(it.first, it.second) }

    @Test fun splitAndShow() {
        val (text, parts) = Hidden.split("Code 1234 and 5678.", spans(5 to 9, 14 to 18))
        assertEquals("Code \u2063 and \u2063.", text)
        assertEquals(listOf("1234", "5678"), parts)
        assertEquals("Code •••••• and ••••••.", Hidden.dots(text))
        assertEquals("Code 1234 and 5678." to spans(5 to 9, 14 to 18), Hidden.shown(text, parts))
        assertEquals("Code •••••• and ••••••." to spans(5 to 11, 16 to 22), Hidden.shown(text, null))
        assertEquals("ab", Hidden.clean("a\u2063b"))
    }

    @Test fun choosing() {
        val t = "The code is 1234 today"
        assertEquals(spans(12 to 16), Hidden.toggle(t, 16, 11, emptyList())) // spaces aren't hidden
        assertEquals(spans(0 to 22), Hidden.toggle(t, 5, 5, emptyList())) // nothing chosen: all of it
        assertEquals(spans(), Hidden.toggle(t, 14, 14, spans(12 to 16))) // the cursor in a hidden part shows it
        assertEquals(spans(12 to 13, 15 to 16), Hidden.toggle(t, 13, 15, spans(12 to 16)))
        assertEquals(spans(4 to 16), Hidden.toggle(t, 4, 13, spans(12 to 16)))
        assertEquals(spans(), Hidden.toggle("  ", 0, 0, emptyList()))
    }

    @Test fun editing() {
        fun edit(old: String, new: String, cursor: Int) = Hidden.edited(old, new, cursor, spans(5 to 9)).map { new.substring(it.start, it.end) }
        assertEquals(listOf("1234"), edit("Code 1234 ok", "My code 1234 ok", 7))
        assertEquals(listOf("1234"), edit("Code 1234 ok", "Code 1234 okay", 14))
        assertEquals(listOf("12934"), edit("Code 1234 ok", "Code 12934 ok", 8))
        assertEquals(listOf("124"), edit("Code 1234 ok", "Code 124 ok", 7))
        assertEquals(listOf("1234"), edit("Code 1234", "Code 12344", 10)) // typed after it
        assertEquals(listOf("1234"), edit("Code 1234", "Code 11234", 6)) // typed before it
        assertEquals(listOf<String>(), edit("Code 1234 ok", "Code  ok", 5))
        assertEquals(listOf<String>(), edit("Code 1234 ok", "", 0))
        assertEquals(listOf("New"), edit("Code 1234 ok", "New", 3)) // all replaced: stays hidden
    }
}
