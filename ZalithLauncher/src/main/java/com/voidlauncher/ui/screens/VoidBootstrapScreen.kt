package com.voidlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.movtery.zalithlauncher.components.InstallableItem
import com.voidlauncher.ui.components.VoidPanel
import com.voidlauncher.ui.components.VoidPrimaryButton
import com.voidlauncher.ui.theme.VoidDesign

/** First-run setup. Only rows whose state changed recompose; no full-screen scroll Column. */
@Composable
fun VoidBootstrapScreen(
    items: List<InstallableItem>,
    states: Map<String, InstallableItem.State>,
    messages: Map<String, String> = emptyMap(),
    progress: Map<String, Pair<Int, Int>> = emptyMap(),
    busy: Boolean,
    mobileGluesEnabled: Boolean = false,
    onInstall: () -> Unit,
    onUseMobileGlues: (() -> Unit)? = null,
) {
    val done = states.values.count { it == InstallableItem.State.FINISHED }
    val percent = if (items.isEmpty()) 1f else (done.toFloat() / items.size).coerceIn(0f, 1f)

    Box(Modifier.fillMaxSize().background(VoidDesign.Canvas)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            item(key = "header") {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 40.dp)) {
                    Text("VOID", style = VoidDesign.Display)
                    Spacer(Modifier.height(4.dp))
                    Text("ONE-TIME SETUP", style = VoidDesign.Label)
                    Spacer(Modifier.height(20.dp))
                    Text("Preparing Minecraft", style = VoidDesign.Headline)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "VOID needs a Java runtime and graphics libraries to run real Minecraft. This happens once.",
                        style = VoidDesign.Caption,
                    )
                    Spacer(Modifier.height(20.dp))
                    LinearProgressIndicator(
                        progress = { percent },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = VoidDesign.Ink,
                        trackColor = VoidDesign.Line,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("$done of ${items.size} components ready", style = VoidDesign.Caption)
                    Spacer(Modifier.height(16.dp))
                }
            }

            items(items, key = { it.name }) { item ->
                BootstrapRow(
                    item = item,
                    state = states[item.name] ?: InstallableItem.State.NOT_STARTED,
                    message = messages[item.name],
                    counts = progress[item.name],
                )
            }

            item(key = "mobileglues") {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    Spacer(Modifier.height(16.dp))
                    onUseMobileGlues?.let { action ->
                        val label = if (mobileGluesEnabled) "MobileGlues is enabled" else "Use MobileGlues"
                        VoidPanel(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = if (mobileGluesEnabled) null else action,
                        ) {
                            Text("OPTIONAL · GRAPHICS", style = VoidDesign.Label)
                            Spacer(Modifier.height(6.dp))
                            Text(label, style = VoidDesign.Title)
                            Spacer(Modifier.height(4.dp))
                            Text("Needed for rendering mods like", style = VoidDesign.Caption)
                            Text(
                                "SODIUM",
                                style = VoidDesign.Label.copy(
                                    color = Color(0xFF7CFF6B),
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (mobileGluesEnabled) "No extra app needed. You can change this in Settings → System."
                                else "Already bundled in VOID. No extra app needed. Tap to enable.",
                                style = VoidDesign.Caption,
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    VoidPrimaryButton(
                        text = if (busy) "Installing…" else "Install everything",
                        onClick = onInstall,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                    )
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
    }
}

@Composable
private fun BootstrapRow(
    item: InstallableItem,
    state: InstallableItem.State,
    message: String?,
    counts: Pair<Int, Int>?,
) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(item.name, style = VoidDesign.Body, modifier = Modifier.weight(1f))
            Text(
                when (state) {
                    InstallableItem.State.FINISHED -> "READY"
                    InstallableItem.State.RUNNING -> "INSTALLING"
                    InstallableItem.State.FAILED -> "RETRY"
                    InstallableItem.State.NOT_EXISTS -> "UNAVAILABLE"
                    else -> "NEEDED"
                },
                style = VoidDesign.Label,
                color = if (state == InstallableItem.State.RUNNING) VoidDesign.Ink else VoidDesign.Muted,
            )
        }
        if (state == InstallableItem.State.RUNNING) {
            val (done, total) = counts ?: 0 to 0
            val fraction = if (total > 0) done.toFloat() / total else 0f
            if (total > 0) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = VoidDesign.Ink,
                    trackColor = VoidDesign.Line,
                )
                Text("$done / $total files", style = VoidDesign.Caption)
            } else {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = VoidDesign.Ink,
                    trackColor = VoidDesign.Line,
                )
            }
            if (!message.isNullOrBlank()) {
                Text(message, style = VoidDesign.Caption, maxLines = 1)
            }
        } else if (state == InstallableItem.State.FAILED && !message.isNullOrBlank()) {
            Text(message, style = VoidDesign.Caption.copy(color = VoidDesign.Danger), maxLines = 2)
        }
        Spacer(Modifier.height(1.dp).background(VoidDesign.Line))
    }
}
