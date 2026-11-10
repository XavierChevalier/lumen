package app.lumen.core.tools.device

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.json.objectSchema
import app.lumen.core.json.requireString
import app.lumen.core.json.stringOrNull
import app.lumen.core.llm.ToolSpec
import app.lumen.core.text.TextMatching
import kotlinx.serialization.json.JsonObject

class OpenAppTool(private val launcher: DeviceLauncher) : AssistantTool {
    override val spec = ToolSpec(
        "open_app",
        "Open an installed app by (approximate) name, e.g. 'Spotify', 'appareil photo', 'réglages'.",
        objectSchema { string("name", "App name", required = true) },
    )

    override fun describe(input: JsonObject) = "Ouvrir ${input.stringOrNull("name")}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val name = input.requireString("name")
        val apps = launcher.installedApps()
        val matches = TextMatching.best(name, apps, threshold = 0.55) { listOf(it.label, it.packageName) }
        val best = matches.firstOrNull()
            ?: return ToolOutput.error(
                "No app matches '$name'. Closest: " +
                    TextMatching.best(name, apps, 0.3) { listOf(it.label) }.take(5).joinToString { it.label },
            )
        return if (launcher.launchApp(best.packageName)) {
            ToolOutput.ok("Opened ${best.label}")
        } else {
            ToolOutput.error("Could not launch ${best.label}")
        }
    }
}

class NavigateTool(
    private val launcher: DeviceLauncher,
    private val preferWaze: () -> Boolean,
) : AssistantTool {
    override val spec = ToolSpec(
        "navigate_to",
        "Start GPS navigation / directions to a destination (address, city, place name).",
        objectSchema {
            string("destination", "Destination as the user said it, e.g. 'Grenoble'", required = true)
            enum("mode", "Travel mode", TravelMode.entries.map { it.id })
        },
    )

    override fun describe(input: JsonObject) = "Itinéraire → ${input.stringOrNull("destination")}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val destination = input.requireString("destination")
        val mode = TravelMode.from(input.stringOrNull("mode"))
        val target = NavigationUris.candidates(destination, mode, preferWaze())
            .firstOrNull { launcher.openUri(it.uri, it.packageName) }
            ?: return ToolOutput.error("No navigation app could be opened")
        return ToolOutput.ok("Navigation to $destination started (${mode.id}) via ${target.packageName ?: "browser"}")
    }
}

class OpenUrlTool(private val launcher: DeviceLauncher) : AssistantTool {
    override val spec = ToolSpec(
        "open_url",
        "Open a URL or deep link (https://, tel:, mailto:, spotify:, etc.).",
        objectSchema { string("url", "URL or URI", required = true) },
    )

    override fun describe(input: JsonObject) = "Ouvrir ${input.stringOrNull("url")}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val url = input.requireString("url")
        return if (launcher.openUri(url)) ToolOutput.ok("Opened $url") else ToolOutput.error("Nothing can open $url")
    }
}

class SendMessageTool(
    private val contacts: ContactDirectory,
    private val sender: MessageSender,
    private val defaultCountryCode: () -> String,
) : AssistantTool {
    override val spec = ToolSpec(
        "send_message",
        "Send a message to a contact or phone number via SMS, WhatsApp, Signal, Telegram or Messenger. " +
            "Write the text exactly as the user wants it sent (fix obvious dictation errors). " +
            "If the result lists several contacts, ask the user which one and call again with the number.",
        objectSchema {
            string("recipient", "Contact name or phone number", required = true)
            string("text", "Message body", required = true)
            enum("channel", "Default sms", MessageChannel.entries.map { it.id })
        },
    )

    override fun sensitivity(input: JsonObject) = Sensitivity.CONFIRM

    override fun describe(input: JsonObject) =
        "${MessageChannel.from(input.stringOrNull("channel")).label} → ${input.stringOrNull("recipient")} : " +
            "« ${input.stringOrNull("text")} »"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val channel = MessageChannel.from(input.stringOrNull("channel"))
        val text = input.requireString("text")
        val recipient = input.requireString("recipient")

        val phone: String? = when {
            PhoneNumbers.looksLikeNumber(recipient) -> PhoneNumbers.toE164(recipient, defaultCountryCode())
            channel == MessageChannel.MESSENGER -> null
            else -> when (val r = resolve(recipient)) {
                is Resolution.One -> r.phone
                is Resolution.Error -> return ToolOutput.error(r.message)
            }
        }
        return when (val result = sender.send(channel, phone, text)) {
            SendResult.Sent -> ToolOutput.ok("Sent via ${channel.label} to $recipient")
            is SendResult.Drafted -> ToolOutput.ok("Draft opened in ${channel.label}: ${result.note}")
            is SendResult.Failed -> ToolOutput.error(result.reason)
        }
    }

    private sealed interface Resolution {
        data class One(val phone: String) : Resolution

        data class Error(val message: String) : Resolution
    }

    private suspend fun resolve(name: String): Resolution {
        val cc = defaultCountryCode()
        val found = contacts.search(name)
        if (found.isEmpty()) return Resolution.Error("No contact named '$name'. Ask the user for the number.")
        val ranked = TextMatching.best(name, found, threshold = 0.0) { listOf(it.name) }
        val exact = ranked.filter { TextMatching.normalize(it.name) == TextMatching.normalize(name) }
        val pool = exact.ifEmpty { ranked }
        val numbers = pool.flatMap { c -> c.phones.mapNotNull { PhoneNumbers.toE164(it, cc) }.map { c.name to it } }
            .distinctBy { it.second }
        return when {
            numbers.isEmpty() -> Resolution.Error("Contact '$name' has no phone number.")
            numbers.size == 1 -> Resolution.One(numbers.single().second)
            else -> Resolution.Error(
                "Ambiguous recipient. Candidates: " +
                    numbers.take(6).joinToString("; ") { "${it.first} ${it.second}" },
            )
        }
    }
}

fun deviceTools(
    launcher: DeviceLauncher,
    contacts: ContactDirectory,
    sender: MessageSender,
    defaultCountryCode: () -> String,
    preferWaze: () -> Boolean,
): List<AssistantTool> = listOf(
    OpenAppTool(launcher),
    NavigateTool(launcher, preferWaze),
    OpenUrlTool(launcher),
    SendMessageTool(contacts, sender, defaultCountryCode),
)
