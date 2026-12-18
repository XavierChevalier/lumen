package app.lumen.core.tools.device

import app.lumen.core.agent.Sensitivity
import app.lumen.core.json.ToolInputException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.net.URLDecoder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceToolsTest {
    private class FakeLauncher(
        private val apps: List<InstalledApp> = emptyList(),
        private val openable: (String, String?) -> Boolean = { _, _ -> true },
        private val launchable: Boolean = true,
    ) : DeviceLauncher {
        val launched = mutableListOf<String>()
        val opened = mutableListOf<Pair<String, String?>>()

        override suspend fun installedApps() = apps

        override suspend fun launchApp(packageName: String) = launchable.also { if (it) launched += packageName }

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
    fun `open app finds an app whose label is translated by its package name`() = runTest {
        val launcher = FakeLauncher(listOf(InstalledApp("Appareil photo", "com.sec.android.app.camera")))
        OpenAppTool(launcher).execute(input("name" to "camera"))
        assertEquals(listOf("com.sec.android.app.camera"), launcher.launched)
    }

    @Test
    fun `open app asked by a synonym answers with what is installed`() = runTest {
        val launcher = FakeLauncher(
            listOf(InstalledApp("Chrome", "com.android.chrome"), InstalledApp("Paramètres", "com.android.settings")),
        )
        val out = OpenAppTool(launcher).execute(input("name" to "navigateur"))
        assertTrue(out.isError)
        assertTrue(out.content.contains("Chrome") && out.content.contains("Paramètres"), out.content)
        assertTrue(launcher.launched.isEmpty())
    }

    @Test
    fun `open app reports an app that refuses to start`() = runTest {
        val launcher = FakeLauncher(listOf(InstalledApp("Spotify", "com.spotify.music")), launchable = false)
        assertTrue(OpenAppTool(launcher).execute(input("name" to "Spotify")).isError)
    }

    @Test
    fun `open app without a name is an invalid input`() = runTest {
        assertFailsWith<ToolInputException> { OpenAppTool(FakeLauncher()).execute(input()) }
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

    @Test
    fun `navigate uses google maps directions for public transport`() = runTest {
        val launcher = FakeLauncher()
        NavigateTool(launcher) { true }.execute(input("destination" to "Gare de Lyon", "mode" to "transit"))
        val (uri, pkg) = launcher.opened.single()
        assertEquals(NavigationUris.GOOGLE_MAPS, pkg)
        assertTrue(uri.contains("travelmode=transit"), uri)
    }

    @Test
    fun `navigate falls back to google maps when waze is preferred but missing`() = runTest {
        val launcher = FakeLauncher(openable = { _, pkg -> pkg != NavigationUris.WAZE })
        val out = NavigateTool(launcher) { true }.execute(input("destination" to "Lyon"))
        assertEquals(NavigationUris.GOOGLE_MAPS, launcher.opened.single().second)
        assertFalse(out.isError)
    }

    @Test
    fun `waze is not used on foot`() {
        assertTrue(NavigationUris.candidates("Lyon", TravelMode.WALKING, true).none { it.packageName == NavigationUris.WAZE })
    }

    @Test
    fun `navigate reports when no app can show the route`() = runTest {
        val out = NavigateTool(FakeLauncher(openable = { _, _ -> false })) { false }.execute(input("destination" to "Lyon"))
        assertTrue(out.isError)
    }

    @ParameterizedTest
    @CsvSource("DRIVING, false", "DRIVING, true", "WALKING, false", "BICYCLING, false", "TRANSIT, false")
    fun `an address with accents, ampersand and hash stays one destination`(mode: TravelMode, preferWaze: Boolean) {
        val address = "Café Zoé & Fils #2, 3 rue de l'Église, Saint-Étienne"
        NavigationUris.candidates(address, mode, preferWaze).forEach { target ->
            val encoded = Regex("(?:[?&:]q|destination)=([^&#]*)").find(target.uri)!!.groupValues[1]
            assertEquals(address, URLDecoder.decode(encoded, "UTF-8"), target.uri)
            assertFalse(target.uri.contains('#') || target.uri.contains(' '), target.uri)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "lemonde.fr, https://lemonde.fr",
        "www.lemonde.fr/sport?page=2, https://www.lemonde.fr/sport?page=2",
        "example.org:8443/status, https://example.org:8443/status",
        "https://example.com/a, https://example.com/a",
        "http://192.168.0.10:8123, http://192.168.0.10:8123",
        "tel:0612345678, tel:0612345678",
        "mailto:marie@example.com, mailto:marie@example.com",
        "spotify:track:4uLU6hMCjMI75M1A2tKUQC, spotify:track:4uLU6hMCjMI75M1A2tKUQC",
        "google.navigation:q=Lyon, google.navigation:q=Lyon",
    )
    fun `open url completes a bare web address and leaves real uris alone`(said: String, opened: String) = runTest {
        val launcher = FakeLauncher()
        OpenUrlTool(launcher).execute(input("url" to said))
        assertEquals(opened to null, launcher.opened.single())
    }

    @Test
    fun `open url reports a link nothing can open`() = runTest {
        val out = OpenUrlTool(FakeLauncher(openable = { _, _ -> false })).execute(input("url" to "foo:bar"))
        assertTrue(out.isError)
    }

    @ParameterizedTest
    @CsvSource(
        "06 12 34 56 78, +33612345678",
        "06.12.34.56.78, +33612345678",
        "+33 (0)6 12 34 56 78, +33612345678",
        "0033 (0) 6 12 34 56 78, +33612345678",
        "+33612345678, +33612345678",
        "36179, 36179",
        "114, 114",
        "+44 7700 900123, +447700900123",
        "0033612345678, +33612345678",
        "12, ",
    )
    fun `phone numbers normalize to E164`(raw: String, expected: String?) {
        assertEquals(expected, PhoneNumbers.toE164(raw, "33"))
    }

    @ParameterizedTest
    @CsvSource("33", "+33", "0033", "' 33 '")
    fun `country code setting is understood however it is written`(setting: String) {
        assertEquals("+33612345678", PhoneNumbers.toE164("06 12 34 56 78", setting))
    }

    @Test
    fun `a national number is not turned into a foreign one when the country code is empty`() {
        assertNull(PhoneNumbers.toE164("06 12 34 56 78", ""))
        assertEquals("+33612345678", PhoneNumbers.toE164("+33 6 12 34 56 78", ""))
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
        assertEquals(Sensitivity.CONFIRM, tool.sensitivity(input()))
        assertTrue(tool.describe(input("recipient" to "Marie", "text" to "ok")).startsWith("SMS"))
    }

    @Test
    fun `the confirmation names the channel, the recipient and the text`() {
        val label = SendMessageTool(contacts(), FakeSender()) { "33" }
            .describe(input("recipient" to "Marie", "text" to "J'arrive", "channel" to "whatsapp"))
        assertTrue(label.contains("WhatsApp") && label.contains("Marie") && label.contains("J'arrive"), label)
    }

    @Test
    fun `send message does not pick a contact that only shares the first name`() = runTest {
        val sender = FakeSender()
        val out = SendMessageTool(contacts(Contact("Jean Martin", listOf("0611111111"))), sender) { "33" }
            .execute(input("recipient" to "Jean Dupont", "text" to "On se voit demain"))
        assertTrue(sender.sent.isEmpty())
        assertTrue(out.isError)
        assertTrue(out.content.contains("Jean Martin") && out.content.contains("+33611111111"), out.content)
    }

    @Test
    fun `send message finds a contact whatever the accents and the word order`() = runTest {
        val sender = FakeSender()
        SendMessageTool(contacts(Contact("Dupont Hélène", listOf("0611111111"))), sender) { "33" }
            .execute(input("recipient" to "helene dupont", "text" to "x"))
        assertEquals("+33611111111", sender.sent.single().second)
    }

    @Test
    fun `the same number written two ways is one recipient`() = runTest {
        val sender = FakeSender()
        SendMessageTool(contacts(Contact("Marie", listOf("06 11 22 33 44", "+33 6 11 22 33 44"))), sender) { "33" }
            .execute(input("recipient" to "Marie", "text" to "x"))
        assertEquals("+33611223344", sender.sent.single().second)
    }

    @Test
    fun `send message asks for the number of an unknown contact or one without a phone`() = runTest {
        val sender = FakeSender()
        val unknown = SendMessageTool(contacts(), sender) { "33" }.execute(input("recipient" to "Zoé", "text" to "x"))
        val noPhone = SendMessageTool(contacts(Contact("Zoé", emptyList())), sender) { "33" }
            .execute(input("recipient" to "Zoé", "text" to "x"))
        assertTrue(unknown.isError && noPhone.isError)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun `an unknown channel is refused instead of sending an sms`() = runTest {
        val sender = FakeSender()
        val tool = SendMessageTool(contacts(Contact("Marie", listOf("0611111111"))), sender) { "33" }
        val request = input("recipient" to "Marie", "text" to "x", "channel" to "instagram")
        val out = tool.execute(request)
        assertTrue(sender.sent.isEmpty())
        assertTrue(out.isError)
        assertFalse(tool.describe(request).startsWith("SMS"), tool.describe(request))
    }

    @ParameterizedTest
    @CsvSource("telegram, TELEGRAM", "messenger, MESSENGER")
    fun `apps where the user picks the conversation need no contact number`(id: String, channel: MessageChannel) = runTest {
        val sender = FakeSender(SendResult.Drafted("ouvert"))
        val out = SendMessageTool(contacts(), sender) { "33" }
            .execute(input("recipient" to "Marie", "text" to "J'arrive", "channel" to id))
        assertEquals(Triple<MessageChannel, String?, String>(channel, null, "J'arrive"), sender.sent.single())
        assertFalse(out.isError)
    }

    @Test
    fun `a text to a short code goes to the short code`() = runTest {
        val sender = FakeSender()
        SendMessageTool(contacts(), sender) { "33" }.execute(input("recipient" to "36179", "text" to "STOP"))
        assertEquals(Triple<MessageChannel, String?, String>(MessageChannel.SMS, "36179", "STOP"), sender.sent.single())
    }

    @Test
    fun `a typed number that cannot be completed is refused, not sent anywhere`() = runTest {
        val sender = FakeSender()
        val out = SendMessageTool(contacts(), sender) { "" }.execute(input("recipient" to "06 12 34 56 78", "text" to "x"))
        assertTrue(out.isError)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun `a message the app could not send is an error with its reason`() = runTest {
        val out = SendMessageTool(contacts(), FakeSender(SendResult.Failed("WhatsApp n'est pas installé."))) { "33" }
            .execute(input("recipient" to "0611111111", "text" to "x", "channel" to "whatsapp"))
        assertTrue(out.isError)
        assertTrue(out.content.contains("WhatsApp n'est pas installé."))
    }

    @Test
    fun `a draft left for the user to send is not reported as sent`() = runTest {
        val out = SendMessageTool(contacts(), FakeSender(SendResult.Drafted("il reste à appuyer sur Envoyer."))) { "33" }
            .execute(input("recipient" to "0611111111", "text" to "x", "channel" to "signal"))
        assertFalse(out.isError)
        assertTrue(out.content.contains("il reste à appuyer sur Envoyer."))
        assertFalse(out.content.startsWith("Sent"))
    }
}
