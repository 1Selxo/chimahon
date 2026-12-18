package eu.kanade.tachiyomi.ui.dictionary

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun LiveReadingSetup(overlay: Boolean, onOverlay: () -> Unit, onStart: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by LiveReadingAccessibilityService.connected.collectAsState()
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        ready = runCatching { LiveReadingModels.ready(context) }.getOrDefault(false)
        busy = false
    }

    Surface {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.live_reading_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.live_reading_explanation))
            Text(stringResource(R.string.live_reading_accessibility))
            Text(stringResource(R.string.live_reading_instructions))
            if (error) Text(stringResource(R.string.live_reading_download_error), color = MaterialTheme.colorScheme.error)
            when {
                busy -> Text(stringResource(R.string.live_reading_downloading))
                !ready -> Button(
                    onClick = {
                        busy = true
                        error = false
                        scope.launch {
                            try {
                                LiveReadingModels.install(context)
                                ready = true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                error = true
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(stringResource(R.string.live_reading_models)) }
                !overlay -> Button(onClick = onOverlay) { Text(stringResource(R.string.live_reading_overlay_settings)) }
                connected == null -> Button(
                    onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            .onFailure { Toast.makeText(context, R.string.live_reading_stopped, Toast.LENGTH_LONG).show() }
                    },
                ) { Text(stringResource(R.string.live_reading_accessibility_settings)) }
                else -> Button(onClick = onStart) { Text(stringResource(R.string.live_reading_start)) }
            }
            OutlinedButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
        }
    }
}
