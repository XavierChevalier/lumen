package app.lumen.assistant.ui

import android.speech.SpeechRecognizer
import app.lumen.assistant.data.AppSettings
import app.lumen.assistant.device.AssistantHost
import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.ConversationMemory
import app.lumen.core.agent.PromptContext
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.agent.ToolRegistry
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The assistant window as its user sees it: the real controller, agent, memory and tool registry,
 * with a scripted model and fake ears, voice and window. Every case goes through the actions the
 * screen calls and reads the state the screen renders.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private val llm = ScriptedLlm()
    private val mic = FakeMicrophone()
    private val voice = FakeVoice()
    private val window = FakeWindow()
    private val host = AssistantHost().apply { attach(window) }
    private val memory = ConversationMemory(clock = { 0L })
    private val tools = mutableListOf<AssistantTool>()
    private var settings = AppSettings()
    private var micAllowed = true

    private lateinit var scope: CoroutineScope
    private lateinit var controller: AssistantController

    private val state get() = controller.state.value
    private val answer get() = state.exchanges.last().assistant
    private val chips get() = state.exchanges.last().tools.map { it.label to it.status }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        scope = MainScope()
        controller = newController()
    }

    @After
    fun tearDown() {
        scope.cancel()
        settle()
        Dispatchers.resetMain()
    }

    private fun newController() = AssistantController(
        scope = scope,
        llm = llm,
        tools = { ToolRegistry(tools) },
        memory = memory,
        speechIn = mic,
        speechOut = voice,
        settings = { settings },
        promptContext = { PromptContext(NOW, Locale.FRANCE, deviceLocked = false, voiceReplies = true) },
        host = host,
        hasMicPermission = { micAllowed },
    )

    // region What the user does

    /** Lets everything that is ready to run on the main thread run. */
    private fun settle() = dispatcher.scheduler.runCurrent()

    private fun open() {
        controller.onShown()
        settle()
    }

    /** Opens the window on the keyboard, mic closed. */
    private fun openOnKeyboard() {
        settings = settings.copy(listenOnOpen = false)
        open()
    }

    private fun speak(text: String) {
        mic.hear(text)
        settle()
    }

    private fun type(text: String) {
        controller.onSubmitText(text)
        settle()
    }

    private fun tapOrb() {
        controller.onOrbTap()
        settle()
    }

    private fun toggleKeyboard() {
        controller.onToggleKeyboard()
        settle()
    }

    private fun confirm(accepted: Boolean) {
        controller.onConfirm(accepted)
        settle()
    }

    private fun closeWindow() {
        controller.dispose()
        settle()
    }

    /** The speech engine reaches the end of what it had to say. */
    private fun finishSpeaking() {
        voice.finish()
        settle()
    }

    private fun release(gate: CompletableDeferred<Unit>) {
        gate.complete(Unit)
        settle()
    }

    private fun gate() = CompletableDeferred<Unit>()

    private fun <T : AssistantTool> install(tool: T): T = tool.also { tools += it }

    private fun sms() = install(FakeTool("send_message", label = SMS, sensitivity = Sensitivity.CONFIRM))

    // endregion

    // region Listening

    @Test
    fun `the mic opens in the user's language when the window appears`() = runTest(dispatcher) {
        settings = settings.copy(language = "en-GB")

        open()

        assertEquals(Phase.LISTENING, state.phase)
        assertTrue(mic.isOpen)
        assertEquals(listOf("en-GB"), mic.languages)
        assertFalse(state.keyboard)
    }

    @Test
    fun `what is being heard is shown while listening`() = runTest(dispatcher) {
        open()

        mic.hearing("allume la", level = 0.7f)
        settle()

        assertEquals("allume la", state.partial)
        assertEquals(0.7f, state.level)
    }

    @Test
    fun `silence closes the mic without an error`() = runTest(dispatcher) {
        open()

        mic.fail(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()

        assertEquals(Phase.IDLE, state.phase)
        assertFalse(mic.isOpen)
        assertNull(state.error)
        assertTrue(state.exchanges.isEmpty())
    }

    @Test
    fun `a recognizer failure is shown with its code`() = runTest(dispatcher) {
        open()

        mic.fail(SpeechRecognizer.ERROR_NETWORK)
        settle()

        assertEquals(Phase.IDLE, state.phase)
        assertTrue(state.error!!.contains("(${SpeechRecognizer.ERROR_NETWORK})"), state.error)
    }

    @Test
    fun `hearing nothing intelligible goes back to idle without a request`() = runTest(dispatcher) {
        open()

        speak("")

        assertEquals(Phase.IDLE, state.phase)
        assertTrue(state.exchanges.isEmpty())
        assertTrue(llm.requests.isEmpty())
    }

    @Test
    fun `tapping the orb closes the mic, tapping again re-opens it`() = runTest(dispatcher) {
        open()

        tapOrb()
        assertEquals(Phase.IDLE, state.phase)
        assertFalse(mic.isOpen)

        tapOrb()
        assertEquals(Phase.LISTENING, state.phase)
        assertTrue(mic.isOpen)
    }

    @Test
    fun `switching to the keyboard closes the mic`() = runTest(dispatcher) {
        open()

        toggleKeyboard()

        assertTrue(state.keyboard)
        assertEquals(Phase.IDLE, state.phase)
        assertFalse(mic.isOpen)
    }

    @Test
    fun `the window opens on the keyboard when listening on open is off`() = runTest(dispatcher) {
        openOnKeyboard()

        assertTrue(state.keyboard)
        assertEquals(Phase.IDLE, state.phase)
        assertFalse(mic.isOpen)
    }

    @Test
    fun `without mic permission the window opens on the keyboard and the orb says why`() = runTest(dispatcher) {
        micAllowed = false

        open()
        assertTrue(state.keyboard)
        assertFalse(mic.isOpen)

        toggleKeyboard()
        tapOrb()

        assertFalse(mic.isOpen)
        assertTrue(state.keyboard)
        assertTrue(state.error!!.contains("Micro"), state.error)
    }

    // endregion

    // region Answers

    @Test
    fun `a spoken request shows the exchange and streams the answer`() = runTest(dispatcher) {
        val start = gate()
        val more = gate()
        llm.streams {
            start.await()
            delta("Il fait beau ")
            more.await()
            delta("aujourd'hui.")
        }
        open()

        speak("Quel temps fait-il ?")
        assertFalse(mic.isOpen)
        assertEquals(listOf("Quel temps fait-il ?" to ""), state.exchanges.map { it.user to it.assistant })
        assertEquals(Phase.THINKING, state.phase)

        release(start)
        assertEquals("Il fait beau ", answer)
        assertEquals(Phase.SPEAKING, state.phase)

        release(more)
        assertEquals("Il fait beau aujourd'hui.", answer)
        assertEquals(Phase.SPEAKING, state.phase)

        finishSpeaking()
        assertEquals(Phase.IDLE, state.phase)
        assertFalse(mic.isOpen)
    }

    @Test
    fun `a typed request is answered like a spoken one`() = runTest(dispatcher) {
        llm.answers("Il est midi.")
        openOnKeyboard()

        type("  Quelle heure est-il ?  ")

        assertEquals(listOf("Quelle heure est-il ?" to "Il est midi."), state.exchanges.map { it.user to it.assistant })
    }

    @Test
    fun `sentences are spoken as they complete when voice replies are on`() = runTest(dispatcher) {
        val more = gate()
        llm.streams {
            delta("Il fait beau aujourd'hui. Demain ")
            more.await()
            delta("il pleuvra.")
        }
        open()

        speak("Quel temps fait-il ?")
        assertEquals(listOf("Il fait beau aujourd'hui."), voice.said)

        release(more)
        assertEquals(listOf("Il fait beau aujourd'hui.", "Demain il pleuvra."), voice.said)
    }

    @Test
    fun `nothing is spoken when voice replies are off`() = runTest(dispatcher) {
        settings = settings.copy(voiceReplies = false)
        llm.answers("Il fait beau aujourd'hui. Demain il pleuvra.")
        open()

        speak("Quel temps fait-il ?")

        assertEquals("Il fait beau aujourd'hui. Demain il pleuvra.", answer)
        assertTrue(voice.said.isEmpty())
        assertEquals(Phase.IDLE, state.phase)
    }

    @Test
    fun `an answer ending with a question re-opens the mic once it has been read`() = runTest(dispatcher) {
        llm.answers("Pour quelle ville ?")
        open()

        speak("Quel temps fait-il ?")
        assertFalse(mic.isOpen)

        finishSpeaking()
        assertTrue(mic.isOpen)
        assertEquals(Phase.LISTENING, state.phase)
    }

    @Test
    fun `an answer ending with a question does not open the mic in keyboard mode`() = runTest(dispatcher) {
        llm.answers("Pour quelle ville ?")
        openOnKeyboard()

        type("Quel temps fait-il ?")
        finishSpeaking()

        assertFalse(mic.isOpen)
        assertEquals(Phase.IDLE, state.phase)
    }

    @Test
    fun `an answer ending with a question does not open the mic when voice replies are off`() = runTest(dispatcher) {
        settings = settings.copy(voiceReplies = false)
        llm.answers("Pour quelle ville ?")
        open()

        speak("Quel temps fait-il ?")

        assertFalse(mic.isOpen)
        assertEquals(Phase.IDLE, state.phase)
    }

    @Test
    fun `only the last three exchanges stay visible`() = runTest(dispatcher) {
        settings = settings.copy(voiceReplies = false)
        openOnKeyboard()

        listOf("un", "deux", "trois", "quatre").forEach {
            llm.answers("Réponse à $it.")
            type(it)
        }

        assertEquals(listOf("deux", "trois", "quatre"), state.exchanges.map { it.user })
    }

    // endregion

    // region Memory

    @Test
    fun `context carries over to the next request, even in a new window`() = runTest(dispatcher) {
        llm.answers("C'est allumé.")
        llm.answers("La cuisine aussi.")
        open()
        speak("Allume le salon")
        closeWindow()

        controller = newController()
        open()
        speak("Et la cuisine")

        assertEquals(
            listOf("Allume le salon", "C'est allumé.", "Et la cuisine"),
            llm.requests.last().messages.map { it.text },
        )
        assertEquals(listOf("Et la cuisine"), state.exchanges.map { it.user })
    }

    // endregion

    // region Tools

    @Test
    fun `a tool run shows a running then a done chip`() = runTest(dispatcher) {
        val done = gate()
        install(
            FakeTool("home_assist", label = "Salon : éteindre") {
                done.await()
                ToolOutput.ok("off")
            },
        )
        llm.callsTool("home_assist")
        llm.answers("C'est éteint.")
        open()

        speak("Éteins le salon")
        assertEquals(listOf("Salon : éteindre" to ToolActivity.Status.RUNNING), chips)
        assertEquals(Phase.THINKING, state.phase)

        release(done)
        assertEquals(listOf("Salon : éteindre" to ToolActivity.Status.DONE), chips)
        assertEquals("C'est éteint.", answer)
    }

    @Test
    fun `a failing tool shows a failed chip and the model explains`() = runTest(dispatcher) {
        install(FakeTool("home_assist", label = "Salon : éteindre") { error("Home Assistant injoignable") })
        llm.callsTool("home_assist")
        llm.answers("Home Assistant ne répond pas.")
        open()

        speak("Éteins le salon")

        assertEquals(listOf("Salon : éteindre" to ToolActivity.Status.FAILED), chips)
        assertEquals("Home Assistant ne répond pas.", answer)
        assertNull(state.error)
    }

    @Test
    fun `each action of a request gets its own chip`() = runTest(dispatcher) {
        install(FakeTool("home_assist", label = "Salon : éteindre"))
        install(FakeTool("open_app", label = "Spotify"))
        llm.callsTool("home_assist")
        llm.callsTool("open_app")
        llm.answers("C'est fait.")
        open()

        speak("Éteins le salon et ouvre Spotify")

        assertEquals(
            listOf("Salon : éteindre" to ToolActivity.Status.DONE, "Spotify" to ToolActivity.Status.DONE),
            chips,
        )
    }

    @Test
    fun `what is said before and after an action reads as one answer`() = runTest(dispatcher) {
        install(FakeTool("home_assist"))
        llm.callsTool("home_assist", saying = "Je m'en occupe.")
        llm.answers("C'est éteint.")
        open()

        speak("Éteins le salon")

        assertEquals("Je m'en occupe. C'est éteint.", answer)
        assertEquals(listOf("Je m'en occupe.", "C'est éteint."), voice.said)
    }

    @Test
    fun `the window is dismissed after an app was launched, once the answer has been read`() = runTest(dispatcher) {
        install(
            FakeTool("open_app") {
                host.launchedExternal = true
                ToolOutput.ok("opened")
            },
        )
        llm.callsTool("open_app")
        llm.answers("C'est parti.")
        open()

        speak("Ouvre Spotify")
        assertFalse(window.dismissed)

        finishSpeaking()
        assertTrue(window.dismissed)
    }

    @Test
    fun `the window stays open after an ordinary answer`() = runTest(dispatcher) {
        llm.answers("Il est midi.")
        open()

        speak("Quelle heure est-il ?")
        finishSpeaking()

        assertFalse(window.dismissed)
    }

    // endregion

    // region Confirmation

    @Test
    fun `a sensitive action waits for confirmation and runs once confirmed by button`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        openOnKeyboard()

        type("Dis à Marie que j'arrive")
        assertEquals(SMS, state.confirmation)
        assertEquals(0, sms.runs)
        assertEquals(listOf(SMS to ToolActivity.Status.RUNNING), chips)

        confirm(true)
        assertNull(state.confirmation)
        assertEquals(1, sms.runs)
        assertEquals(listOf(SMS to ToolActivity.Status.DONE), chips)
        assertEquals("C'est envoyé.", answer)
    }

    @Test
    fun `a declined action is not executed`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("D'accord, je n'envoie rien.")
        openOnKeyboard()
        type("Dis à Marie que j'arrive")

        confirm(false)

        assertEquals(0, sms.runs)
        assertNull(state.confirmation)
        assertEquals(listOf(SMS to ToolActivity.Status.FAILED), chips)
        assertEquals("D'accord, je n'envoie rien.", answer)
        val toldToTheModel = llm.requests.last().messages.last().content.single() as ContentBlock.ToolResult
        assertTrue(toldToTheModel.isError)
    }

    @Test
    fun `the confirmation is asked aloud and a spoken oui runs the action`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        open()

        speak("Dis à Marie que j'arrive")
        assertEquals(listOf("$SMS. Je confirme ?"), voice.said)
        assertFalse(mic.isOpen)

        finishSpeaking()
        assertTrue(mic.isOpen)
        assertEquals(Phase.LISTENING, state.phase)

        speak("Oui, vas-y.")
        assertEquals(1, sms.runs)
        assertNull(state.confirmation)
        assertEquals(listOf("Dis à Marie que j'arrive"), state.exchanges.map { it.user })
        assertEquals("C'est envoyé.", answer)
    }

    @Test
    fun `a spoken non declines the action`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("D'accord, je n'envoie rien.")
        open()
        speak("Dis à Marie que j'arrive")
        finishSpeaking()

        speak("non")

        assertEquals(0, sms.runs)
        assertNull(state.confirmation)
        assertEquals("D'accord, je n'envoie rien.", answer)
    }

    @Test
    fun `an unclear voice answer leaves the action pending for the buttons`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        open()
        speak("Dis à Marie que j'arrive")
        finishSpeaking()

        speak("euh je sais pas trop")
        assertEquals(SMS, state.confirmation)
        assertEquals(0, sms.runs)
        assertFalse(mic.isOpen)
        assertEquals(listOf("Dis à Marie que j'arrive"), state.exchanges.map { it.user })

        confirm(true)
        assertEquals(1, sms.runs)
    }

    @Test
    fun `after an unanswered confirmation, tapping the orb and saying oui runs the action`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        open()
        speak("Dis à Marie que j'arrive")
        finishSpeaking()
        mic.fail(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()
        assertEquals(SMS, state.confirmation)

        tapOrb()
        speak("oui")

        assertEquals(1, sms.runs)
        assertEquals(listOf("Dis à Marie que j'arrive"), state.exchanges.map { it.user })
        assertEquals("C'est envoyé.", answer)
    }

    @Test
    fun `confirming by button while the question is read aloud runs the action at once`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        open()
        speak("Dis à Marie que j'arrive")
        assertEquals(listOf("$SMS. Je confirme ?"), voice.said)

        confirm(true)

        assertEquals(1, sms.runs)
        assertFalse(mic.isOpen)
        assertEquals(listOf("$SMS. Je confirme ?", "C'est envoyé."), voice.said)
    }

    @Test
    fun `a typed oui confirms a pending action`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        openOnKeyboard()
        type("Dis à Marie que j'arrive")

        type("oui")

        assertEquals(1, sms.runs)
        assertEquals(listOf("Dis à Marie que j'arrive"), state.exchanges.map { it.user })
    }

    @Test
    fun `a typed answer that is neither yes nor no keeps the action pending and says what is expected`() =
        runTest(dispatcher) {
            val sms = sms()
            llm.callsTool("send_message")
            llm.answers("C'est envoyé.")
            openOnKeyboard()
            type("Dis à Marie que j'arrive")

            type("peut-être plus tard")
            assertEquals(SMS, state.confirmation)
            assertEquals(0, sms.runs)
            assertEquals(listOf("Dis à Marie que j'arrive"), state.exchanges.map { it.user })
            assertNotNull(state.error)

            confirm(true)
            assertEquals(1, sms.runs)
            assertNull(state.error)
        }

    @Test
    fun `what is said before an action is spoken before its confirmation question`() = runTest(dispatcher) {
        sms()
        llm.callsTool("send_message", saying = "Je prépare le message.")
        llm.answers("C'est envoyé.")
        open()

        speak("Dis à Marie que j'arrive")

        assertEquals(listOf("Je prépare le message.", "$SMS. Je confirme ?"), voice.said)
    }

    @Test
    fun `with auto-confirm a sensitive action runs without asking`() = runTest(dispatcher) {
        settings = settings.copy(autoConfirm = true)
        val sms = sms()
        llm.callsTool("send_message")
        llm.answers("C'est envoyé.")
        open()

        speak("Dis à Marie que j'arrive")

        assertEquals(1, sms.runs)
        assertEquals(listOf("C'est envoyé."), voice.said)
    }

    @Test
    fun `closing the window while a confirmation is pending does not run the action`() = runTest(dispatcher) {
        val sms = sms()
        llm.callsTool("send_message")
        open()
        speak("Dis à Marie que j'arrive")
        finishSpeaking()
        assertTrue(mic.isOpen)

        closeWindow()

        assertEquals(0, sms.runs)
        assertFalse(mic.isOpen)
        assertEquals(1, llm.requests.size)
    }

    // endregion

    // region Interruptions

    @Test
    fun `tapping the orb while thinking cancels the turn and leaves no error`() = runTest(dispatcher) {
        var cancelled = false
        llm.streams {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        open()
        speak("Raconte-moi une histoire")
        assertEquals(Phase.THINKING, state.phase)

        tapOrb()

        assertTrue(cancelled)
        assertEquals(Phase.IDLE, state.phase)
        assertNull(state.error)
        assertFalse(mic.isOpen)
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun `a new request replaces the one still in progress`() = runTest(dispatcher) {
        llm.streams { awaitCancellation() }
        llm.answers("Il est midi.")
        openOnKeyboard()
        type("Raconte-moi une histoire")

        type("Quelle heure est-il ?")

        assertEquals(
            listOf("Raconte-moi une histoire" to "", "Quelle heure est-il ?" to "Il est midi."),
            state.exchanges.map { it.user to it.assistant },
        )
        assertNull(state.error)
    }

    @Test
    fun `tapping the orb while the answer is still streaming silences the rest of it`() = runTest(dispatcher) {
        val more = gate()
        llm.streams {
            delta("Il était une fois un chat. ")
            more.await()
            delta("Il vivait à Grenoble. Il aimait la neige.")
        }
        open()
        speak("Raconte-moi une histoire")
        assertTrue(voice.speaking.value)

        tapOrb()
        assertFalse(voice.speaking.value)

        release(more)
        assertEquals(listOf("Il était une fois un chat."), voice.said)
        assertFalse(voice.speaking.value)
        assertEquals("Il était une fois un chat. Il vivait à Grenoble. Il aimait la neige.", answer)
        assertEquals(Phase.IDLE, state.phase)
    }

    @Test
    fun `silencing an answer does not silence the next one`() = runTest(dispatcher) {
        val more = gate()
        llm.streams {
            delta("Il était une fois un chat. ")
            more.await()
            delta("Il vivait à Grenoble.")
        }
        llm.answers("Il est midi.")
        open()
        speak("Raconte-moi une histoire")
        tapOrb()
        release(more)

        tapOrb()
        speak("Quelle heure est-il ?")

        assertEquals("Il est midi.", voice.said.last())
    }

    @Test
    fun `tapping the orb while a later answer is streaming silences it without cutting its text`() =
        runTest(dispatcher) {
            val more = gate()
            llm.answers("Il est midi.")
            llm.streams {
                delta("Il était une fois un chat. ")
                more.await()
                delta("Il vivait à Grenoble.")
            }
            open()
            speak("Quelle heure est-il ?")
            finishSpeaking()
            tapOrb()
            speak("Raconte-moi une histoire")

            tapOrb()
            release(more)

            assertFalse(mic.isOpen)
            assertEquals("Il était une fois un chat. Il vivait à Grenoble.", answer)
            assertEquals(listOf("Il est midi.", "Il était une fois un chat."), voice.said)
        }

    @Test
    fun `tapping the orb while the complete answer is read stops it and opens the mic`() = runTest(dispatcher) {
        llm.answers("Il fait beau aujourd'hui.")
        llm.answers("Demain il pleuvra.")
        open()
        speak("Quel temps fait-il ?")
        assertTrue(voice.speaking.value)

        tapOrb()
        assertFalse(voice.speaking.value)
        assertTrue(mic.isOpen)
        assertEquals(Phase.LISTENING, state.phase)

        speak("Et demain")
        assertEquals(
            listOf("Quel temps fait-il ?", "Il fait beau aujourd'hui.", "Et demain"),
            llm.requests.last().messages.map { it.text },
        )
        assertEquals("Demain il pleuvra.", answer)
    }

    @Test
    fun `a new typed request stops the reading of the previous answer`() = runTest(dispatcher) {
        val start = gate()
        llm.answers("Il était une fois un chat qui vivait à Grenoble.")
        llm.streams {
            start.await()
            delta("Il est midi.")
        }
        openOnKeyboard()
        type("Raconte-moi une histoire")
        assertTrue(voice.speaking.value)

        type("Quelle heure est-il ?")
        assertFalse(voice.speaking.value)

        release(start)
        assertEquals("Il est midi.", voice.said.last())
    }

    @Test
    fun `without mic permission, tapping the orb while the answer is read stops it and says why`() =
        runTest(dispatcher) {
            micAllowed = false
            llm.answers("Il fait beau aujourd'hui.")
            open()
            type("Quel temps fait-il ?")
            toggleKeyboard()
            assertEquals(Phase.SPEAKING, state.phase)

            tapOrb()

            assertFalse(voice.speaking.value)
            assertFalse(mic.isOpen)
            assertEquals(Phase.IDLE, state.phase)
            assertTrue(state.keyboard)
            assertTrue(state.error!!.contains("Micro"), state.error)
        }

    @Test
    fun `without mic permission, an answer ending with a question does not leave the orb speaking`() =
        runTest(dispatcher) {
            micAllowed = false
            llm.answers("Pour quelle ville ?")
            open()
            type("Quel temps fait-il ?")
            toggleKeyboard()

            finishSpeaking()

            assertFalse(mic.isOpen)
            assertEquals(Phase.IDLE, state.phase)
            assertTrue(state.keyboard)
        }

    @Test
    fun `closing the window while listening closes the mic`() = runTest(dispatcher) {
        open()

        closeWindow()

        assertFalse(mic.isOpen)
    }

    @Test
    fun `closing the window stops the answer where it is`() = runTest(dispatcher) {
        val more = gate()
        llm.streams {
            delta("Il était une fois un chat. ")
            more.await()
            delta("Il vivait à Grenoble.")
        }
        open()
        speak("Raconte-moi une histoire")

        closeWindow()
        release(more)

        assertFalse(voice.speaking.value)
        assertEquals(listOf("Il était une fois un chat."), voice.said)
        assertEquals("Il était une fois un chat. ", answer)
    }

    // endregion

    // region Errors

    @Test
    fun `a model error is shown and spoken`() = runTest(dispatcher) {
        llm.fails(LlmException("Clé Anthropic refusée."))
        open()

        speak("Quel temps fait-il ?")

        assertEquals("Clé Anthropic refusée.", state.error)
        assertEquals("Clé Anthropic refusée.", answer)
        assertEquals(listOf("Clé Anthropic refusée."), voice.said)
        assertEquals(Phase.IDLE, state.phase)
    }

    @Test
    fun `a network error is shown and spoken in French`() = runTest(dispatcher) {
        llm.fails(IOException("Connection reset by peer"))
        open()

        speak("Quel temps fait-il ?")

        assertEquals("Pas de connexion. Réessaie dans un instant.", state.error)
        assertEquals(listOf("Pas de connexion. Réessaie dans un instant."), voice.said)
    }

    @Test
    fun `an error is shown but not spoken when voice replies are off`() = runTest(dispatcher) {
        settings = settings.copy(voiceReplies = false)
        llm.fails(IOException("Connection reset by peer"))
        open()

        speak("Quel temps fait-il ?")

        assertNotNull(state.error)
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun `the next request clears the error`() = runTest(dispatcher) {
        llm.fails(IOException("Connection reset by peer"))
        llm.answers("Il fait beau.")
        open()
        speak("Quel temps fait-il ?")

        tapOrb()
        assertNull(state.error)
        assertFalse(voice.speaking.value)

        speak("Quel temps fait-il ?")
        assertEquals("Il fait beau.", answer)
        assertNull(state.error)
    }

    // endregion

    private companion object {
        const val SMS = "SMS à Marie : j'arrive"
        val NOW: ZonedDateTime = ZonedDateTime.parse("2026-01-05T09:00:00+01:00")
    }
}
