package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.ActiveSpeechEngine
import com.example.model.VoiceOrbState
import com.example.ui.components.ActiveTimersStrip
import com.example.ui.components.EmptyAssistantHero
import com.example.ui.components.EngineSettingsSheet
import com.example.ui.components.MessageBubbleCard
import com.example.ui.components.VoiceOrb

@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val timers by viewModel.timers.collectAsStateWithLifecycle()
    val notesState by viewModel.notesState.collectAsStateWithLifecycle()
    val orbState by viewModel.orbState.collectAsStateWithLifecycle()
    val rmsLevel by viewModel.rmsLevel.collectAsStateWithLifecycle()
    val partialTranscript by viewModel.partialTranscript.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val statusError by viewModel.statusBannerError.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val selectedPreference by viewModel.speechEnginePreference.collectAsStateWithLifecycle()
    val autoSpeakReplies by viewModel.autoSpeakReplies.collectAsStateWithLifecycle()
    val darkTheme by viewModel.darkTheme.collectAsStateWithLifecycle()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var micPermissionDenied by rememberSaveable { mutableStateOf(false) }
    var showEngineSheet by rememberSaveable { mutableStateOf(false) }
    var typedQuery by rememberSaveable { mutableStateOf("") }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        micPermissionDenied = !granted
        if (granted) {
            viewModel.onMicOrbTapped()
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, messages.lastOrNull()?.text) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
            ) {
                AssistantTopBar(
                    activeEngine = diagnostics.activeEngine,
                    voskReady = diagnostics.voskModelReady,
                    hasMessages = messages.isNotEmpty(),
                    onOpenEngineSheet = { showEngineSheet = true },
                    onClearSession = { viewModel.clearConversation() }
                )

                ActiveTimersStrip(
                    timers = timers,
                    onTogglePause = { viewModel.toggleTimerPause(it) },
                    onDismiss = { viewModel.dismissTimer(it) }
                )

                AnimatedVisibility(visible = statusError != null) {
                    statusError?.let { errorText ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = errorText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { viewModel.clearErrorBanner() },
                                    modifier = Modifier.testTag("dismiss_error_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = !hasMicPermission) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MicOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.mic_permission_title),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = if (micPermissionDenied) {
                                        "Microphone permission was denied. Grant access to speak, or type commands below."
                                    } else {
                                        stringResource(R.string.mic_permission_body)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                modifier = Modifier.testTag("grant_mic_permission_button")
                            ) {
                                Text(text = stringResource(R.string.grant_mic_permission))
                            }
                        }
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (messages.isEmpty()) {
                        item(key = "empty_hero") {
                            EmptyAssistantHero(
                                isOfflineSpeechReady = diagnostics.voskModelReady || diagnostics.androidOnDeviceSupported,
                                onSuggestionClick = { viewModel.submitTypedQuery(it) },
                                onOpenEngineSettings = { showEngineSheet = true }
                            )
                        }
                    } else {
                        items(messages, key = { it.id }) { msg ->
                            MessageBubbleCard(
                                message = msg,
                                onSpeakClick = { viewModel.speakText(it) },
                                onLaunchIntent = { viewModel.launchExternalIntent(it) }
                            )
                        }
                    }
                }

                VoiceControlDock(
                    orbState = orbState,
                    rmsLevel = rmsLevel,
                    partialTranscript = partialTranscript,
                    isSpeaking = isSpeaking,
                    typedQuery = typedQuery,
                    onTypedQueryChange = { typedQuery = it },
                    onSendTyped = {
                        viewModel.submitTypedQuery(typedQuery)
                        typedQuery = ""
                    },
                    onMicTapped = {
                        if (hasMicPermission) {
                            viewModel.onMicOrbTapped()
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onStopSpeaking = { viewModel.stopSpeaking() }
                )
            }
        }
    }

    if (showEngineSheet) {
        EngineSettingsSheet(
            userDisplayName = viewModel.userDisplayName,
            userEmail = viewModel.userEmail,
            diagnostics = diagnostics,
            selectedPreference = selectedPreference,
            autoSpeakReplies = autoSpeakReplies,
            darkTheme = darkTheme,
            notesState = notesState,
            onSelectPreference = { viewModel.setSpeechEnginePreference(it) },
            onToggleAutoSpeak = { viewModel.setAutoSpeakReplies(it) },
            onToggleDarkTheme = { viewModel.setDarkTheme(it) },
            onDownloadVosk = { viewModel.downloadVoskModel() },
            onDeleteVosk = { viewModel.deleteVoskModel() },
            onToggleNoteCompleted = { viewModel.toggleNoteCompleted(it) },
            onDeleteNote = { viewModel.deleteNote(it) },
            onSignOut = {
                showEngineSheet = false
                onSignOut()
            },
            onDismiss = { showEngineSheet = false }
        )
    }
}

@Composable
private fun AssistantTopBar(
    activeEngine: ActiveSpeechEngine,
    voskReady: Boolean,
    hasMessages: Boolean,
    onOpenEngineSheet: () -> Unit,
    onClearSession: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.subtitle_offline_assistant),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        val engineColor = when {
            voskReady || activeEngine == ActiveSpeechEngine.ANDROID_ON_DEVICE -> MaterialTheme.colorScheme.primary
            activeEngine == ActiveSpeechEngine.ANDROID_LEGACY_OFFLINE -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.error
        }

        Surface(
            onClick = onOpenEngineSheet,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, engineColor.copy(alpha = 0.5f)),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .height(48.dp)
                .testTag("engine_settings_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = stringResource(R.string.engine_settings_cd),
                    tint = engineColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = activeEngine.badgeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = engineColor
                )
            }
        }

        if (hasMessages) {
            IconButton(
                onClick = onClearSession,
                modifier = Modifier.testTag("clear_session_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = stringResource(R.string.clear_session_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            IconButton(
                onClick = onOpenEngineSheet,
                modifier = Modifier.testTag("settings_icon_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.engine_settings_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun VoiceControlDock(
    orbState: VoiceOrbState,
    rmsLevel: Float,
    partialTranscript: String,
    isSpeaking: Boolean,
    typedQuery: String,
    onTypedQueryChange: (String) -> Unit,
    onSendTyped: () -> Unit,
    onMicTapped: () -> Unit,
    onStopSpeaking: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
                            MaterialTheme.colorScheme.surface
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedVisibility(visible = partialTranscript.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = partialTranscript,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                VoiceOrb(
                    orbState = orbState,
                    rmsLevel = rmsLevel,
                    onClick = onMicTapped
                )

                if (isSpeaking) {
                    Spacer(modifier = Modifier.width(12.dp))
                    TextButton(
                        onClick = onStopSpeaking,
                        modifier = Modifier.testTag("stop_speaking_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.StopCircle,
                            contentDescription = stringResource(R.string.stop_speaking_cd),
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Mute",
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            val statusLabel = when (orbState) {
                VoiceOrbState.LISTENING -> stringResource(R.string.listening_now)
                VoiceOrbState.THINKING -> stringResource(R.string.processing_query)
                VoiceOrbState.SPEAKING -> stringResource(R.string.speaking_reply)
                else -> stringResource(R.string.tap_to_speak)
            }
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = typedQuery,
                onValueChange = onTypedQueryChange,
                placeholder = {
                    Text(
                        text = stringResource(R.string.type_command_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (typedQuery.isNotBlank()) onSendTyped()
                    }
                ),
                trailingIcon = {
                    IconButton(
                        onClick = onSendTyped,
                        enabled = typedQuery.isNotBlank(),
                        modifier = Modifier.testTag("send_query_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = stringResource(R.string.send_command_cd),
                            tint = if (typedQuery.isNotBlank()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            }
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("command_input_field")
            )
        }
    }
}
