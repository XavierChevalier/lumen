package app.lumen.core.tools.device

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceToolsTest {
    private class FakeLauncher(
        private val apps: List<InstalledApp> = emptyList(),
        private val openable: (String, String?) -> Boolean = { _, _ -> true },
    ) : DeviceLauncher {
        val launched = mutableListOf<String>()
        val opened = mutableListOf<Pair<String, String?>>()

        override suspend fun installedApps() = apps

        override suspend fun launchApp(packageName: String) = true.also { launched += packageName }

        override suspend fun openUri(uri: String, packageName: String?) =
            openable(uri, packageName).also { if (it) opened += uri to packageName }
    }

    private class FakeSender(private val result: SendResult = SendResult.Sent) : MessageSender {
        val sent = mutableListOf<Triple<MessageChannel, String?, String>>()

        override suspend fun send(channel: MessageChannel, phoneE164: String?, text: String) =
            result.also { sent += Triple(channel, phoneE164, text) }
    }

    private fun contacts(vararg c: Contact) = object : ContactDirectory {
        override suspend fun search(name: String) = c.toList()
    }

    private fun input(vararg pairs: Pair<String, String>) =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    @Test
    fun `open app picks best fuzzy match`() = runTest {
        val launcher = FakeLauncher(
            listOf(InstalledApp("Spotify", "com.spotify.music"), InstalledApp("Signal", "org.thoughtcrime.securesms")),
        )
        val out = OpenAppTool(launcher).execute(input("name" to "spotifi"))
        assertEquals(listOf("com.spotify.music"), launcher.launched)
        assertEquals("Opened Spotify", out.content)
    }

    @Test
    fun `open app reports error when nothing matches`() = runTest {
        val out = OpenAppTool(FakeLauncher(listOf(InstalledApp("Waze", "com.waze")))).execute(input("name" to "Excel"))
        assertTrue(out.isError)
    }

    @Test
    fun `navigate opens google maps turn-by-turn for Grenoble`() = runTest {
        val launcher = FakeLauncher()
        NavigateTool(launcher) { false }.execute(input("destination" to "Grenoble"))
        assertEquals("google.navigation:q=Grenoble&mode=d" to NavigationUris.GOOGLE_MAPS, launcher.opened.single())
    }

    @Test
    fun `navigate falls back to web url when maps is missing`() = runTest {
        val launcher = FakeLauncher(openable = { _, pkg -> pkg == null })
        NavigateTool(launcher) { false }.execute(input("destination" to "Gare de Lyon", "mode" to "walking"))
        val (uri, pkg) = launcher.opened.single()
        assertNull(pkg)
        assertTrue(uri.contains("destination=Gare%20de%20Lyon"))
        assertTrue(uri.contains("travelmode=walking"))
    }

    @Test
    fun `transit never uses google navigation scheme`() {
        assertTrue(NavigationUris.candidates("Lyon", TravelMode.TRANSIT).none { it.uri.startsWith("google.navigation") })
    }

    @Test
    fun `waze preferred for driving when enabled`() {
        assertEquals(NavigationUris.WAZE, NavigationUris.candidates("Lyon", TravelMode.DRIVING, true).first().packageName)
    }

    @ParameterizedTest
    @CsvSource(
        "06 12 34 56 78, +33612345678",
        "+44 7700 900123, +447700900123",
        "0033612345678, +33612345678",
        "12, ",
    )
    fun `phone numbers normalize to E164`(raw: String, expected: String?) {
        assertEquals(expected, PhoneNumbers.toE164(raw, "33"))
    }

    @Test
    fun `send message resolves single contact number`() = runTest {
        val sender = FakeSender()
        SendMessageTool(contacts(Contact("Marie Dupont", listOf("06 11 22 33 44"))), sender) { "33" }
            .execute(input("recipient" to "Marie", "text" to "J'arrive", "channel" to "whatsapp"))
        assertEquals(Triple(MessageChannel.WHATSAPP, "+33611223344", "J'arrive"), sender.sent.single())
    }

    @Test
    fun `send message prefers exact name match over partial ones`() = runTest {
        val sender = FakeSender()
        SendMessageTool(
            contacts(Contact("Paul", listOf("0611111111")), Contact("Paula Martin", listOf("0622222222"))),
            sender,
        ) { "33" }.execute(input("recipient" to "Paul", "text" to "hey"))
        assertEquals("+33611111111", sender.sent.single().second)
    }

    @Test
    fun `send message refuses ambiguous recipients and lists candidates`() = runTest {
        val sender = FakeSender()
        val out = SendMessageTool(
            contacts(Contact("Marie A", listOf("0611111111")), Contact("Marie B", listOf("0622222222"))),
            sender,
        ) { "33" }.execute(input("recipient" to "Marie", "text" to "x"))
        assertTrue(out.isError)
        assertTrue(out.content.contains("+33611111111") && out.content.contains("+33622222222"))
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun `send message uses raw number without contact lookup`() = runTest {
        val sender = FakeSender()
        SendMessageTool(contacts(), sender) { "33" }.execute(input("recipient" to "0699999999", "text" to "x"))
        assertEquals("+33699999999", sender.sent.single().second)
    }

    @Test
    fun `send message defaults to sms and is sensitive`() {
        val tool = SendMessageTool(contacts(), FakeSender()) { "33" }
        assertEquals(app.lumen.core.agent.Sensitivity.CONFIRM, tool.sensitivity(input()))
        assertTrue(tool.describe(input("recipient" to "Marie", "text" to "ok")).startsWith("SMS"))
    }
}
