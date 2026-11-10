package app.lumen.assistant.system

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import app.lumen.assistant.container

class AssistantInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // We never read the screen: skip assist structure + screenshot capture → faster open, more private.
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }
}

class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistantSession(this, container)
}
