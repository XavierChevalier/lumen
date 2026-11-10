package app.lumen.assistant.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lumen.assistant.ui.ToolActivity

@Composable
fun ActionChip(activity: ToolActivity, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .background(scheme.surfaceContainerHighest.copy(alpha = 0.7f), CircleShape)
            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = activity.status,
            transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.6f)) togetherWith fadeOut() },
            label = "status",
        ) { status ->
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                when (status) {
                    ToolActivity.Status.RUNNING ->
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = scheme.primary)
                    ToolActivity.Status.DONE ->
                        Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = scheme.primary)
                    ToolActivity.Status.FAILED ->
                        Icon(Icons.Rounded.Close, null, Modifier.size(16.dp), tint = scheme.error)
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            activity.label,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
