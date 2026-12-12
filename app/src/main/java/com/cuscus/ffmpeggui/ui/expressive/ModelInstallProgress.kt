@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.cuscus.ffmpeggui.ui.expressive

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cuscus.ffmpeggui.R
import com.cuscus.ffmpeggui.core.model.InstallWeights
import com.cuscus.ffmpeggui.core.model.ModelInstall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A model that comes down from inside the app, and where it has got: the bar
 * runs 0 to 100 across the whole job (down, unpacked, checked), the line under
 * it says how much has come and how much is coming, and the stage is named at
 * the moment it is happening rather than a spinner that says nothing.
 *
 * Every feature draws this same card, so a model is got the same way whichever
 * tool needs it.
 */
class ModelInstallUi(
    /** What is being installed, in words he would use ("Kokoro-82M, 54 voices"). */
    val title: String,
    /** What it costs, in words ("about 350 MB"), for the button that starts it. */
    val sizeText: String,
    /** Where it has got; null until it is started. */
    val state: StateFlow<ModelInstall?>,
    /** Starts the download. */
    val onStart: () -> Unit,
    /** Stops it, leaving the phone as it was. */
    val onCancel: () -> Unit,
    /** The share of the whole job each stage takes (see [InstallWeights]). */
    val weights: InstallWeights = InstallWeights.FILES,
    /** How many bytes are already down and waiting to be carried on with. */
    val partBytes: StateFlow<Long> = MutableStateFlow(0L),
    /** What the card says about carrying on from a part ("Resuming from 120 MB"), or null. */
    val note: StateFlow<String?> = MutableStateFlow(null),
    /** Deletes that part, at his request: nothing else clears it, so a download survives a lost connection. */
    val onDeletePart: (() -> Unit)? = null,
)

@Composable
fun ModelInstallProgress(ui: ModelInstallUi, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val install by ui.state.collectAsState()
    val part by ui.partBytes.collectAsState()
    val note by ui.note.collectAsState()
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val running = install?.running == true
    PanelCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                Text(
                    text = ui.title,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = scheme.onSurface,
                )
                Text(
                    text = when (install) {
                        null -> stringResource(R.string.smart_download_now, ui.sizeText)
                        is ModelInstall.Downloading -> stringResource(R.string.smart_model_downloading)
                        is ModelInstall.Unpacking -> stringResource(R.string.smart_model_importing)
                        is ModelInstall.Verifying -> stringResource(R.string.work_model_checking)
                        ModelInstall.Ready -> stringResource(R.string.work_model_ready_title)
                        is ModelInstall.Failed -> stringResource(R.string.work_model_failed_title)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        if (running) {
            val fraction = install?.fraction(ui.weights)
            if (fraction != null) {
                LinearWavyProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                // A server that will not say how big the file is: the bar moves, the words still count.
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            val done = install?.doneBytes
            val total = install?.totalBytes
            if (done != null && total != null && total > 0) {
                Text(
                    text = stringResource(
                        R.string.model_install_bytes,
                        Formatter.formatShortFileSize(context, done),
                        Formatter.formatShortFileSize(context, total),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
                // What is still to come, so the number is a wait he can weigh rather than a count.
                Text(
                    text = stringResource(R.string.model_install_left, Formatter.formatShortFileSize(context, (total - done).coerceAtLeast(0L))),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            } else if (done != null) {
                Text(
                    text = Formatter.formatShortFileSize(context, done),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        when {
            running -> OutlinedButton(
                onClick = ui.onCancel,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.smart_stop), style = MaterialTheme.typography.labelLargeEmphasized)
            }
            install is ModelInstall.Ready -> Unit
            else -> Button(
                onClick = ui.onStart,
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(R.string.smart_download_now, ui.sizeText),
                    style = MaterialTheme.typography.labelLargeEmphasized,
                )
            }
        }
        note?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        // What came down and was never installed stays, so the next download carries on from it.
        // Only he clears it, and the card says how much goes when he does.
        if (!running && part > 0 && ui.onDeletePart != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.model_install_partial_waiting, Formatter.formatShortFileSize(context, part)),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { ui.onDeletePart?.invoke() }) {
                    Text(stringResource(R.string.action_delete))
                }
            }
        }
        if (install is ModelInstall.Failed) {
            PanelHint(stringResource(R.string.smart_problem_download))
        }
    }
}
