package app.lumen.assistant.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.lumen.assistant.ui.components.ActionChip
import app.lumen.assistant.ui.components.VoiceOrb
import app.lumen.assistant.ui.theme.LumenMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Bottom-anchored floating card over a dimmed scrim. Everything that changes size or appears
 * is spring-animated; nothing pops.
 */
@Composable
fun AssistantScreen(state: AssistantUiState, actions: AssistantActions, onDismiss: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { visible = true }
    val dismiss: () -> Unit = {
        visible = false
        scope.launch {
            delay(EXIT_MS)
            onDismiss()
        }
    }
    val scrim by animateFloatAsState(if (visible) 0.55f else 0f, tween(320), label = "scrim")

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = scrim))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = dismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(LumenMotion.offsetSpring) { it / 3 } +
                fadeIn(tween(220)) +
                scaleIn(LumenMotion.gentle(), initialScale = 0.94f),
            exit = slideOutVertically(tween(EXIT_MS.toInt())) { it / 4 } + fadeOut(tween(EXIT_MS.toInt())),
        ) {
            AssistantCard(state, actions)
        }
    }
}

@Composable
private fun AssistantCard(state: AssistantUiState, actions: AssistantActions) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .fillMaxWidth()
            .background(scheme.surfaceContainer.copy(alpha = 0.96f), RoundedCornerShape(32.dp))
            // Swallow taps so they don't reach the scrim.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(horizontal = 22.dp, vertical = 18.dp)
            .animateContentSize(LumenMotion.gentle()),
    ) {
        Conversation(state)

        AnimatedVisibility(
            visible = state.confirmation != null,
            enter = expandVertically(LumenMotion.gentle()) + fadeIn(),
            exit = shrinkVertically(LumenMotion.gentle()) + fadeOut(),
        ) {
            ConfirmationCard(state.confirmation.orEmpty(), actions)
        }

        AnimatedVisibility(visible = state.error != null, enter = fadeIn(), exit = fadeOut()) {
            Text(
                state.error.orEmpty(),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.error,
            )
        }

        Spacer(Modifier.size(14.dp))
        InputBar(state, actions)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Conversation(state: AssistantUiState) {
    val scheme = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    LaunchedEffect(state.exchanges.lastOrNull()?.assistant?.length, state.partial) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    Column(
        Modifier
            .heightIn(max = 420.dp)
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        state.exchanges.forEachIndexed { index, ex ->
            val isLast = index == state.exchanges.lastIndex
            Column(
                Modifier.alpha(if (isLast) 1f else 0.45f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(ex.user, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                if (ex.tools.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ex.tools.forEach { ActionChip(it) }
                    }
                }
                if (ex.assistant.isNotBlank()) {
                    Text(ex.assistant, style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
                } else if (isLast && state.phase == Phase.THINKING) {
                    ThinkingDots()
                }
            }
        }

        val listening = state.phase == Phase.LISTENING
        AnimatedVisibility(visible = listening, enter = fadeIn(tween(160)), exit = fadeOut(tween(120))) {
            AnimatedContent(
                targetState = state.partial.ifBlank { "Je t'écoute…" },
                transitionSpec = { fadeIn(tween(90)) togetherWith fadeOut(tween(90)) },
                label = "partial",
            ) { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (state.partial.isBlank()) scheme.onSurfaceVariant.copy(alpha = 0.6f) else scheme.onSurface,
                )
            }
        }

        if (state.exchanges.isEmpty() && !listening) {
            Text(
                "Dis-moi ce dont tu as besoin.",
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
        }
    }
}

@Composable
private fun ThinkingDots() {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 10.dp)) {
        repeat(3) { i ->
            val a by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                    tween(520, delayMillis = i * 140),
                    androidx.compose.animation.core.RepeatMode.Reverse,
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .size(7.dp)
                    .graphicsLayer { alpha = a; scaleX = 0.8f + 0.2f * a; scaleY = scaleX }
                    .background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(50)),
            )
        }
    }
}

@Composable
private fun ConfirmationCard(summary: String, actions: AssistantActions) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .padding(top = 14.dp)
            .fillMaxWidth()
            .background(scheme.secondaryContainer.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
            .padding(16.dp),
    ) {
        Text("Confirmer ?", style = MaterialTheme.typography.labelLarge, color = scheme.onSecondaryContainer)
        Spacer(Modifier.size(6.dp))
        Text(summary, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
        Spacer(Modifier.size(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { actions.onConfirm(false) }) { Text("Annuler") }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = { actions.onConfirm(true) }) { Text("Confirmer") }
        }
    }
}

@Composable
private fun InputBar(state: AssistantUiState, actions: AssistantActions) {
    AnimatedContent(
        targetState = state.keyboard,
        transitionSpec = {
            (fadeIn(tween(200)) + scaleIn(LumenMotion.gentle(), initialScale = 0.92f)) togetherWith
                (fadeOut(tween(120)) + scaleOut(targetScale = 0.96f))
        },
        label = "inputMode",
    ) { keyboard ->
        if (keyboard) {
            KeyboardInput(state, actions)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = actions::onToggleKeyboard) {
                    Icon(Icons.Rounded.Keyboard, "Clavier", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    VoiceOrb(state.phase, state.level, onClick = actions::onOrbTap)
                }
                Spacer(Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun KeyboardInput(state: AssistantUiState, actions: AssistantActions) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val send = {
        if (text.isNotBlank()) {
            actions.onSubmitText(text)
            text = ""
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        VoiceOrb(state.phase, state.level, size = 44.dp, onClick = actions::onToggleKeyboard)
        Spacer(Modifier.width(8.dp))
        TextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .weight(1f)
                .focusRequester(focus),
            placeholder = { Text("Écris à Lumen…") },
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        AnimatedVisibility(visible = text.isNotBlank(), enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
            IconButton(onClick = send) {
                Icon(Icons.AutoMirrored.Rounded.Send, "Envoyer", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (text.isBlank()) {
            IconButton(onClick = actions::onToggleKeyboard) {
                Icon(Icons.Rounded.Mic, "Voix", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private const val EXIT_MS = 200L
