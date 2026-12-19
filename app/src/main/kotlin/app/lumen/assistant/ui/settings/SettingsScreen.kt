package app.lumen.assistant.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.lumen.assistant.data.AppSettings
import app.lumen.assistant.update.UpdateUiState
import app.lumen.core.update.AvailableUpdate

data class SetupStatus(
    val isDefaultAssistant: Boolean = false,
    val micGranted: Boolean = false,
    val contactsGranted: Boolean = false,
    val smsGranted: Boolean = false,
    val autoSendEnabled: Boolean = false,
)

@Composable
fun SettingsScreen(
    settings: AppSettings,
    status: SetupStatus,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onTry: () -> Unit,
    installedVersion: String,
    update: UpdateUiState,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onCancelUpdate: () -> Unit,
) {
    LazyColumn(
        Modifier
            .background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Text("Lumen", style = MaterialTheme.typography.displaySmall)
            Text(
                "Appui long sur la touche latérale, même verrouillé.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            Section("Mise en route") {
                Check("Assistant numérique par défaut", status.isDefaultAssistant) {
                    TextButton(onClick = onOpenAssistantSettings) { Text("Choisir") }
                }
                AnimatedVisibility(!status.isDefaultAssistant) {
                    Hint(
                        "Réglages › Applications › Choisir les applis par défaut › Assistant numérique › Lumen. " +
                            "Puis Fonctions avancées › Touche latérale › Appui prolongé › Assistant numérique.",
                    )
                }
                Check("Micro, contacts, SMS", status.micGranted && status.contactsGranted && status.smsGranted) {
                    TextButton(onClick = onRequestPermissions) { Text("Autoriser") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onTry) { Text("Essayer") }
                }
            }
        }

        item { UpdateSection(installedVersion, update, onCheckUpdate, onInstallUpdate, onCancelUpdate) }

        item {
            Section("Intelligence") {
                Field("URL Jeeves", settings.jeevesUrl, KeyboardType.Uri, "https://lumen-gateway.….ts.net") { v ->
                    onChange { it.copy(jeevesUrl = v) }
                }
                Secret("Jeton Jeeves", settings.jeevesToken) { v -> onChange { it.copy(jeevesToken = v) } }
                Hint(
                    "Avec l'URL et le jeton, c'est Claude Code sur Jeeves qui répond, avec ton abonnement Claude " +
                        "(Tailscale actif). La clé API ne sert alors que si Jeeves est injoignable.",
                )
                Secret("Clé API Anthropic", settings.anthropicKey) { v -> onChange { it.copy(anthropicKey = v) } }
                Field("Modèle", settings.model) { v -> onChange { it.copy(model = v) } }
                Secret("Clé Perplexity (recherche web, optionnel)", settings.perplexityKey) { v ->
                    onChange { it.copy(perplexityKey = v) }
                }
                Field("Ton prénom", settings.userName) { v -> onChange { it.copy(userName = v) } }
            }
        }

        item {
            Section("Maison") {
                Field("URL Home Assistant", settings.homeAssistantUrl, KeyboardType.Uri, "http://homeassistant.local:8123") { v ->
                    onChange { it.copy(homeAssistantUrl = v) }
                }
                Secret("Jeton longue durée", settings.homeAssistantToken) { v -> onChange { it.copy(homeAssistantToken = v) } }
                Hint("Profil HA › Sécurité › Jetons d'accès longue durée. Hors du Wi-Fi : URL Nabu Casa ou Tailscale.")
            }
        }

        item {
            Section("Code") {
                Secret("GitHub token (fine-grained)", settings.githubToken) { v -> onChange { it.copy(githubToken = v) } }
                Hint(
                    "Droits : Administration (créer des repos), Contents, Issues, Pull requests en écriture. " +
                        "« Claude Code » travaille sur Jeeves s'il est configuré ; sinon, installe l'app Claude " +
                        "GitHub (/install-github-app) sur le repo.",
                )
            }
        }

        item {
            Section("Messages & navigation") {
                Field("Indicatif pays", settings.countryCode, KeyboardType.Phone) { v ->
                    onChange { it.copy(countryCode = v.filter(Char::isDigit)) }
                }
                Toggle("Envoi automatique WhatsApp / Signal", settings.autoSend) { v -> onChange { it.copy(autoSend = v) } }
                AnimatedVisibility(settings.autoSend && !status.autoSendEnabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint("Active le service d'accessibilité « Lumen · envoi automatique ».", Modifier.weight(1f))
                        TextButton(onClick = onOpenAccessibility) { Text("Ouvrir") }
                    }
                }
                Toggle("Préférer Waze en voiture", settings.preferWaze) { v -> onChange { it.copy(preferWaze = v) } }
            }
        }

        item {
            Section("Comportement") {
                Toggle("Réponses vocales", settings.voiceReplies) { v -> onChange { it.copy(voiceReplies = v) } }
                Toggle("Écouter dès l'ouverture", settings.listenOnOpen) { v -> onChange { it.copy(listenOnOpen = v) } }
                Toggle("Exécuter sans confirmation", settings.autoConfirm) { v -> onChange { it.copy(autoConfirm = v) } }
                Hint("Sinon, messages et écritures GitHub demandent un « oui » (voix ou bouton).")
            }
        }
    }
}

@Composable
private fun UpdateSection(
    installedVersion: String,
    state: UpdateUiState,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    Section("Mise à jour") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val upToDate = if (state is UpdateUiState.UpToDate) " · à jour" else ""
            Text("Version $installedVersion$upToDate", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            when (state) {
                UpdateUiState.Checking -> Hint("Vérification…")
                is UpdateUiState.Downloading -> TextButton(onClick = onCancel) { Text("Annuler") }
                else -> TextButton(onClick = onCheck) { Text("Vérifier") }
            }
        }
        when (state) {
            UpdateUiState.Checking, UpdateUiState.UpToDate -> Unit
            is UpdateUiState.Unavailable -> Problem(state.message)
            is UpdateUiState.Available -> {
                ReleaseNotes(state.update)
                state.notice?.let { Problem(it) }
                Button(onClick = onInstall) { Text("Installer la ${state.update.version}") }
                if (LocalContext.current.packageName.endsWith(".debug")) {
                    Hint("Build debug : installe la version publiée, à côté de celle-ci.")
                }
            }
            is UpdateUiState.Downloading -> {
                ReleaseNotes(state.update)
                val progress = state.progress
                if (progress == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                Hint("Téléchargement de la ${state.update.version}… ${((progress ?: 0f) * 100).toInt()} %")
            }
        }
    }
}

@Composable
private fun ReleaseNotes(update: AvailableUpdate) {
    Text("Version ${update.version} disponible", style = MaterialTheme.typography.titleSmall)
    update.notes.forEach { section ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (section.title.isNotEmpty()) Text(section.title, style = MaterialTheme.typography.labelLarge)
            section.items.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun Problem(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(28.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun Check(label: String, ok: Boolean, action: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (!ok) action()
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    keyboard: KeyboardType = KeyboardType.Text,
    placeholder: String? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = if (placeholder != null) {
            { Text(placeholder) }
        } else {
            null
        },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Secret(label: String, value: String, onChange: (String) -> Unit) {
    var revealed by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.trim()) },
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { revealed = !revealed }) {
                Icon(if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Afficher")
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
