package app.messageapp

import java.time.LocalDate

/** Part of a line. What is marked is underlined on the screen. */
data class NotePart(val text: String, val marked: Boolean) {
    companion object {
        /** What stands in {braces} is marked. */
        fun read(text: String) = text.split("{", "}").mapIndexed { i, part -> NotePart(part, i % 2 == 1) }.filter { it.text.isNotEmpty() }
    }
}

class Release(val version: String, val date: LocalDate, notes: List<String>) {
    val notes = notes.map(NotePart::read)
}

/**
 * What is new in each version, newest first. Write it before the version is
 * built. Put {braces} around everything that says what the app saves or sends,
 * or where. NotesTest checks this.
 */
object ChangeNotes {
    val all = listOf(
        release("0.14", "2027-01-02",
            "The box you write in is wider while you type. The buttons beside it fold into a +, which brings them back. The box also grows to ten lines instead of six.",
            "Fixed: if you typed a letter just as you tapped Send, the text could stay in the box after it was sent.",
        ),
        release("0.13", "2027-01-01",
            "Move to a new phone: Settings, under Your chat. The new phone scans one code from the old one, and gets the whole chat with photos, files, reactions and hidden text. Nothing old shows up as new, and lines that say “Message deleted” don’t come along.",
            "If a phone was lost and is shut out, the same person can join again on a new phone with a code from the other person's phone, and gets the whole chat too.",
            "Messages that wait on the old phone are sent first. The old phone is shut out when the new one has everything.",
            "{The phone that helps passes on a key for each old message and file, encrypted for the new phone only. That list is removed from the Pi when the new phone has used it. No phone gives away its own keys.}",
            "Try it with the test partner: shut out its phone at the bottom of Settings, and then connect its new one.",
        ),
        release("0.12", "2027-01-01",
            "Shut out the other person's phone if it is lost or stolen: Settings, under Your chat. The app asks for your fingerprint or PIN first. It can't be undone, and a new phone can't be connected until a later version.",
            "{The phone that is shut out can't send or fetch anything more, and new messages are not encrypted for it. The Pi keeps a note of when it was shut out. What is already on that phone stays there.}",
            "Try it with the test partner at the bottom of Settings. Switch the test partner off and on to start again.",
            "The top of the chat is lower, so more of the messages fit.",
        ),
        release("0.11", "2027-01-01",
            "A new look: rounder shapes, a coloured top on every page, clearer letters and new icons. The colours are the same, with white cards in light mode.",
            "A new version shows as a card in the settings and above the chat. Choose Later to hide it there. You see how the download is going, and can use the browser if it doesn't work.",
            "Photos and PDFs have arrows, and Save and Share are at the bottom. The search box is at the top of its page.",
            "Hidden text shows as a bar instead of dots.",
            "The app asks before Android does if it may show notifications, and the settings tell you when they are off.",
            "{Your answers Later and Not now are saved on this phone.}",
        ),
        release("0.10", "2027-01-01",
            "Swiping to reply is smooth. The message follows your finger and always slides back, where it could jump or get stuck before.",
            "The line above the message field now opens and closes gently, so the chat doesn't jump.",
        ),
        release("0.9", "2027-01-01",
            "Swipe a message to the right to reply to it. The reply shows what it answers, and a tap on that takes you to the message. You can also press and hold the message and tap Reply.",
            "Hidden text shows as dots in a reply too.",
            "{Which message you reply to is sent with your message, encrypted like the rest.}",
            "Deleting your own message now asks first. Press and hold the message and tap Delete for both of you.",
            "{A deleted message is removed from both phones and from the Pi, with its photo or file. The phones keep a line that says Message deleted, and when it was sent.}",
        ),
        release("0.8", "2026-12-31",
            "Tap a web link in a message to open it. Press and hold works as before.",
            "Links in hidden text stay hidden, and can't be tapped before the text has been opened.",
        ),
        release("0.7", "2026-12-31",
            "Share from other apps: photos, videos, files, links and text. The app is in Android's share menu, and so is the person you write with. Android decides the order, and moves up those you use often.",
            "What you share is put ready in the chat. Nothing is sent until you tap Send, and the Original switch works for photos as usual.",
            "A video goes as a file of at most 50 MB, for now.",
            "{To show the chat in the share menu, Android keeps the chat's name on this phone.}",
            "The place is now removed from original photos that other apps share too. Videos and other files are left exactly as they are, so a video can show where it was taken.",
        ),
        release("0.6", "2026-12-31",
            "Hide part of a message, or all of it: choose the text while you write and tap the crossed-out eye. For a message already in the chat, press and hold it and tap Hide text.",
            "Hidden text shows as dots on both phones. Tap it and use your fingerprint, or the phone's PIN, to read it. It is hidden again when you leave the chat.",
            "Hidden text never shows in search, in notifications, in screenshots or in the list of recent apps.",
            "{Hidden text is encrypted twice. The key that opens it is kept in the phone's secure hardware, which asks for your fingerprint or PIN each time.}",
            "If the phone's screen lock is removed, hidden text from before then can't be opened on that phone any more.",
        ),
        release("0.5", "2026-12-31",
            "Like or reply straight from the notification. On a locked phone you unlock it first. The buttons only show together with the message, so not while the notification just says New message.",
            "Tap the name at the top of the chat to see all the photos. Swipe between them, and tap Show in chat to see what was written around one.",
            "Search the messages on the same page. Tap one you find to go to it in the chat.",
        ),
        release("0.4", "2026-12-31",
            "Send any file, up to 50 MB: tap the paperclip in the message field. {Files are encrypted on the phone and saved like photos.}",
            "Files are sent exactly as they are. A photo sent with the paperclip may therefore say where it was taken, unlike one sent with the photo button.",
            "Tap a PDF to read it in the app. The first page shows in the chat. Swipe between the pages, and pinch or double tap to zoom.",
            "Tap any other file to open it in another app. {To open or share something, the app makes a temporary copy that isn't encrypted in its private storage on the phone, and deletes it after a day or more.}",
            "Save photos, voice messages and files on the phone or straight to OneDrive. {Photos you save on the phone go to your gallery, and everything else to Downloads. What you save there or in OneDrive isn't encrypted by the app.}",
            "Tap Share to send a photo, voice message or file on to another app, such as an email.",
            "The chat now shows in the phone's list of recent apps. {Android keeps that picture on the phone.} Switch on Lock this app in Settings to hide it.",
            "Write PDF or file to the test partner to get one back.",
        ),
        release("0.3", "2026-12-31",
            "Send voice messages: tap the microphone, speak, and tap Send. The cross throws the recording away. Drag in a voice message to hear a part again. {Voice messages are encrypted on the phone and saved like photos.}",
            "Leaving the app stops the recording, but keeps what you have said. {A recording is kept in the app only until you send it or throw it away.}",
            "Write voice to the test partner to get a little tune back.",
        ),
        release("0.2", "2026-12-31",
            "Take a photo with the camera button beside the message field. Original works there too. {The photo is kept in the app only until it is sent, and isn't put in your gallery unless you save it.}",
            "Save your own photos too: press and hold the photo, or open it and tap Save.",
            "React to a message: press and hold it and choose 👍 👎 ❤️ 😂 😮 or 😢. Choose the same one again to take it back. {Reactions are encrypted and saved like messages.}",
            "The app opens without your fingerprint. If you want it to ask, switch on Lock this app in Settings.",
            "Choose in Settings if new messages may be read on the locked screen. It is off to begin with.",
            "Check for updates at the bottom of Settings. When there is a new version, it also shows above the chat. {The app looks for new versions on GitHub, at most twice a day and when you tap the button. Nothing about you or the chat is sent there.}",
            "Tap the version number at the bottom of Settings to see these notes. Below it is a page about where your data is stored.",
        ),
        release("0.1", "2026-12-31",
            "The first version: text and photos, with receipts for delivered and read, and a test partner to try it with.",
            "{Messages and photos are encrypted on the phone, and saved on this phone and on the Pi.}",
        ),
    )

    private fun release(version: String, date: String, vararg notes: String) = Release(version, LocalDate.parse(date), notes.toList())
}

/** A line on the data page. [version] is when it was added or last changed, or empty. */
data class DataNote(val parts: List<NotePart>, val version: String, val isNew: Boolean) {
    val plain get() = parts.joinToString("") { it.text }

    companion object {
        private val mark = Regex("""^\{(New|Changed) in ([0-9.]+)\} """)

        fun read(text: String): DataNote {
            val found = mark.find(text) ?: return DataNote(NotePart.read(text), "", false)
            val isNew = found.groupValues[1] == "New"
            val rest = text.substring(found.range.last + 1)
            return DataNote(if (isNew) listOf(NotePart(rest, true)) else NotePart.read(rest), found.groupValues[2], isNew)
        }
    }
}

class DataPlace(val title: String, vararg notes: String) {
    val notes = notes.map(DataNote::read)
}

/**
 * The page "Where your data is stored". It is short, and says only what this
 * version really does. When something the app saves or sends changes, change
 * this page and the change notes in the same version.
 *
 * Start a new line with {New in 0.3}, or a changed one with {Changed in 0.3}
 * and braces around {what is changed}. Old marks may stay, since only those of
 * the installed version are shown.
 */
object DataNotes {
    const val TITLE = "Where your data is stored"

    val all = listOf(
        DataPlace("In short",
            "Almost everything is on the Pi at home, encrypted. Only the phones in the chat and your paper recovery key can open it.",
            "Nobody who made the app can see your messages or photos.",
        ),
        DataPlace("On the Pi",
            "{Changed in 0.9} Messages, {which message a reply is about,} photos, voice messages, files, reactions and receipts, all encrypted before they leave the phone.",
            "{Changed in 0.3} The Pi can't read them. It can see which phone sent something, when, and how big it is, {which messages have been deleted, and which photos have been saved.}",
            "{New in 0.13} While someone changes phones, a list of keys to the old messages, which only the new phone can open. It is removed when the new phone has used it.",
            "{New in 0.12} Which phones belong to the chat, and when one was shut out. A phone that is shut out can't fetch anything more, but keeps what it already has.",
            "There is no backup in OneDrive yet.",
        ),
        DataPlace("On this phone",
            "{Changed in 0.11} An encrypted copy of the chat, your choices in Settings, {and whether you answered Later to an update or Not now to notifications.} The phone's own backup doesn't include them.",
            "{New in 0.9} When a message has been deleted, only a line that says so, and when it was sent, is kept.",
            "{New in 0.6} Hidden text has a key of its own, which only opens with your fingerprint or the phone's PIN.",
            "{New in 0.13} If this phone took over from another one, the keys to the messages and files from before that, in the same encrypted storage as the chat.",
            "A photo you take in the app is kept in the app's private storage until you send or remove it. If you do neither, it is deleted after a day or more.",
            "{New in 0.3} A voice message you record is kept in the app's private storage until you send it or throw it away. If the app is stopped before that, it is deleted the next time the app starts.",
            "{New in 0.4} When you open something in another app, share it or save it to OneDrive, a copy that isn't encrypted is kept in the app's private storage. It is deleted after a day or more. PDFs opened in the app leave no copy.",
            "{New in 0.4} Voice messages and files you save go to Downloads as ordinary files that aren't encrypted.",
            "{New in 0.4} What you save to OneDrive or share is no longer encrypted by this app. The app you choose decides where it is stored.",
            "Photos you save go to your gallery as ordinary photos that aren't encrypted. If your gallery is backed up, they are too.",
            "{New in 0.4} Android keeps a picture of the app for the list of recent apps, unless Lock this app is on.",
            "{New in 0.7} Android keeps the chat's name on this phone, to show it in the share menu.",
            "The test partner's chat is only on this phone. It is deleted when you switch it off.",
        ),
        DataPlace("Google and GitHub",
            "Google can wake the phone with an empty signal, if that was chosen when the Pi was set up. Google then sees when the phone is woken, but no names and no content.",
            "The app looks for new versions on GitHub, at most twice a day and when you tap Check for updates. GitHub sees your internet address, as every website does, but nothing about you or the chat.",
        ),
    )
}
