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
        // The user may have used another word than the label ("navigateur" for Chrome): let the model choose.
        val best = matches.firstOrNull()
            ?: return ToolOutput.error(
                "No app matches '$name'. Installed apps: " +
                    apps.map { it.label }.distinct().sorted().take(MAX_LISTED).joinToString(),
            )
        return if (launcher.launchApp(best.packageName)) {
            ToolOutput.ok("Opened ${best.label}")
        } else {
            ToolOutput.error("Could not launch ${best.label}")
        }
    }

    private companion object {
        const val MAX_LISTED = 200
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
        val url = input.requireString("url").let { if (bareWebAddress.matches(it)) "https://$it" else it }
        return if (launcher.openUri(url)) ToolOutput.ok("Opened $url") else ToolOutput.error("Nothing can open $url")
    }

    private companion object {
        /** "lemonde.fr/sport", "example.org:8443": a host said without its scheme (not "tel:…", "spotify:…"). */
        val bareWebAddress = Regex("""[\w-]+(\.[\w-]+)+(:\d+)?([/?#].*)?""")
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

    override fun describe(input: JsonObject): String {
        val channel = input.stringOrNull("channel")
        return "${MessageChannel.from(channel)?.label ?: channel} → ${input.stringOrNull("recipient")} : " +
            "« ${input.stringOrNull("text")} »"
    }

    override suspend fun execute(input: JsonObject): ToolOutput {
        val channel = MessageChannel.from(input.stringOrNull("channel"))
            ?: return ToolOutput.error(
                "Unknown channel '${input.stringOrNull("channel")}'. Nothing was sent. " +
                    "Available: ${MessageChannel.entries.joinToString { it.id }}.",
            )
        val text = input.requireString("text")
        val recipient = input.requireString("recipient")

        val phone: String? = when {
            PhoneNumbers.looksLikeNumber(recipient) -> PhoneNumbers.toE164(recipient, defaultCountryCode())
                ?: return ToolOutput.error(
                    "'$recipient' cannot be dialled: give it with its country code (+33…), " +
                        "or set the default country code in Lumen's settings.",
                )
            !channel.byNumber -> null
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
        // The directory searches loosely ("Jean Dupont" may come back as "Jean Martin"): only a contact
        // whose name holds every word asked for is messaged without asking.
        val named = TextMatching.best(name, found, threshold = NAMED) { listOf(it.name) }
        val exact = named.filter { TextMatching.normalize(it.name) == TextMatching.normalize(name) }
        val numbers = numbersOf(exact.ifEmpty { named }, cc)
        return when {
            named.isEmpty() -> Resolution.Error(
                "No contact named '$name'. Nothing was sent. Closest: " +
                    numbersOf(found, cc).listed().ifEmpty { found.take(6).joinToString("; ") { it.name } } +
                    ". Ask the user whether one of them is meant.",
            )
            numbers.isEmpty() -> Resolution.Error("Contact '$name' has no phone number.")
            numbers.size == 1 -> Resolution.One(numbers.single().second)
            else -> Resolution.Error("Ambiguous recipient. Candidates: ${numbers.listed()}")
        }
    }

    private fun numbersOf(contacts: List<Contact>, countryCode: String): List<Pair<String, String>> =
        contacts.flatMap { c -> c.phones.mapNotNull { PhoneNumbers.toE164(it, countryCode) }.map { c.name to it } }
            .distinctBy { it.second }

    private fun List<Pair<String, String>>.listed() = take(6).joinToString("; ") { "${it.first} ${it.second}" }

    private companion object {
        /** [TextMatching.score] of a name that starts with, or holds every word of, the one asked for. */
        const val NAMED = 0.8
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
