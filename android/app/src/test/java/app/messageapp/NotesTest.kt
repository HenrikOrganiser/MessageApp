package app.messageapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Rules for the change notes and the page "Where your data is stored". If one
 * of the lists below no longer matches, the app saves or sends something new:
 * describe it on the page and in the change notes before changing the list.
 */
class NotesTest {
    private val now = BuildConfig.VERSION_NAME
    private val code = File("src/main/java").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }

    private fun find(pattern: String, text: String = code) = Regex(pattern).findAll(text).map { it.groupValues[1] }.toSortedSet().joinToString(" ")
    private fun number(version: String) = version.split(".").map { it.toInt() }.let { it[0] * 1000 + it[1] }

    @Test fun thisVersionHasNotes() {
        assertEquals(now, ChangeNotes.all.first().version)
        assertTrue(ChangeNotes.all.zipWithNext().all { (a, b) -> number(a.version) > number(b.version) && a.date >= b.date })
        // The same text goes with the update.
        File("build/change-notes.txt").writeText(ChangeNotes.all.first().notes.joinToString("\n") { n -> "• " + n.joinToString("") { it.text } })
    }

    @Test fun storageIsMarkedInTheChangeNotes() {
        val storage = Regex("""\b(saved|stored|kept|sent|deleted|cop(y|ies))\b.*\b(phone|Pi|gallery|app|OneDrive|Google|GitHub)\b""")
        val parts = ChangeNotes.all.flatMap { it.notes }.flatten()
        assertEquals(emptyList<String>(), parts.filter { !it.marked }.flatMap { it.text.split(". ") }.filter(storage::containsMatchIn))
        parts.filter { it.marked }.forEach { assertTrue(it.text, it.text == it.text.trim() && it.text.endsWith(".")) }
    }

    @Test fun everythingSavedOnThePhone() {
        assertEquals("app", find("getSharedPreferences\\(\"([^\"]+)\""))
        assertEquals("appLock notificationsAnswered test textWhenLocked update updateCheck updateLater", find("\\.put(?:Boolean|Long|Int|String)\\(\"([^\"]+)\""))
        assertEquals("card cards chat code cursor erase gave hidden history identity joinedAt leaving owe phase push recovery sha shutOut silent url", find("store\\[\"([a-zA-Z]+)[:\"]"))
        assertEquals("closed kv message missing old outbox reaction seen", find("CREATE TABLE ([a-z]+)"))
        assertEquals("chats", find("filesDir, \"([a-z]+)"))
        assertEquals("camera open update voice", find("cacheDir, \"([a-z]+)"))
    }

    @Test fun everythingInAMessage() = assertEquals(
        "at card chat device doc emoji file full h hidden id ids message mime ms name original out photo refs reply seq sha256 sig size spans state text thumb to type v voice w",
        find("json:\"([a-z0-9]+)", File("../../core/message.go").readText()),
    )

    @Test fun everyPermission() = assertEquals(
        "CAMERA INTERNET POST_NOTIFICATIONS RECORD_AUDIO REQUEST_INSTALL_PACKAGES USE_BIOMETRIC",
        find("uses-permission android:name=\"android\\.permission\\.([A-Z_]+)", File("src/main/AndroidManifest.xml").readText()),
    )

    @Test fun everyAddress() = assertEquals("raw.githubusercontent.com", find("\"https?://([a-z.-]+)", code + File("build.gradle.kts").readText()))

    /**
     * Compares the page with the version before, kept in src/test/resources.
     * This writes the page to build/, to copy there when the next version starts.
     */
    @Test fun whatIsNewOrChangedIsMarked() {
        val notes = DataNotes.all.flatMap { it.notes }
        File("build/data-notes-$now.txt").writeText(notes.joinToString("") { it.plain + "\n" })
        val last = ChangeNotes.all[1].version
        if (last == "0.1") return // the page came with 0.2
        val before = File("src/test/resources/data-notes-$last.txt").readLines()
        val marked = notes.filter { it.version == now }
        assertEquals("New or changed, but not marked", emptyList<String>(), (notes - marked.toSet()).map { it.plain } - before.toSet())
        assertEquals("Marked, but the same as before", emptyList<String>(), marked.map { it.plain }.filter { it in before })
        assertEquals("Nothing is underlined", emptyList<String>(), marked.filter { n -> n.parts.none { it.marked } }.map { it.plain })
        // Something no longer saved can't be marked on the page. Mention it in the change notes and count it here.
        assertEquals("Removed from the page", REMOVED, (before - notes.map { it.plain }.toSet()).size - marked.count { !it.isNew })
        if (marked.isNotEmpty()) assertTrue("Mention it in the change notes", ChangeNotes.all.first().notes.flatten().any { it.marked })
    }

    private companion object {
        const val REMOVED = 0
    }
}
