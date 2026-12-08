package com.example

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.security.configureAppCheck
import com.example.service.FloatingMicService
import com.example.ui.MunnaViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MunnaLoginScreen
import com.example.ui.theme.MunnaAITheme

class MainActivity : ComponentActivity() {

    private var pendingVoiceQuery by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent BEFORE UI or ViewModels
        configureAppCheck(this, intent)

        pendingVoiceQuery = intent?.getStringExtra(FloatingMicService.EXTRA_VOICE_QUERY)

        enableEdgeToEdge()

        setContent {
            MunnaAITheme {
                MunnaAppRoot(
                    externalVoiceQuery = pendingVoiceQuery,
                    onConsumeExternalQuery = { pendingVoiceQuery = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val query = intent.getStringExtra(FloatingMicService.EXTRA_VOICE_QUERY)
        if (!query.isNullOrBlank()) {
            pendingVoiceQuery = query
        }
    }
}

@Composable
fun MunnaAppRoot(
    externalVoiceQuery: String? = null,
    onConsumeExternalQuery: () -> Unit = {},
    viewModel: MunnaViewModel = viewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()
    val permissions by viewModel.permissionsSnapshot.collectAsStateWithLifecycle()
    val lastFeedback by viewModel.lastActionFeedback.collectAsStateWithLifecycle()
    val commandHistory by viewModel.commandHistory.collectAsStateWithLifecycle()
    val loadedPdfState by viewModel.loadedPdfState.collectAsStateWithLifecycle()
    val requestOpenPdfPicker by viewModel.requestOpenPdfPicker.collectAsStateWithLifecycle()
    val showPdfReaderSheet by viewModel.showPdfReaderSheet.collectAsStateWithLifecycle()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.onMicPermissionResult(isGranted, forChatInput = false)
    }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadPdfFromUri(uri)
        }
    }

    // Automatically launch PDF picker when user says "PDF padho" / "PDF kholo" by voice
    LaunchedEffect(requestOpenPdfPicker) {
        if (requestOpenPdfPicker) {
            viewModel.consumePdfPickerRequest()
            pdfPickerLauncher.launch(arrayOf("application/pdf"))
        }
    }

    // Refresh permissions when returning from Android Settings
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionsAndAppStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Consume voice query forwarded from FloatingMicService
    LaunchedEffect(externalVoiceQuery) {
        if (!externalVoiceQuery.isNullOrBlank()) {
            if (!settings.isLoggedIn) {
                viewModel.loginUser("Google User")
            }
            viewModel.processVoiceOrTextCommand(externalVoiceQuery)
            onConsumeExternalQuery()
        }
    }

    val handleMicTap: () -> Unit = {
        viewModel.refreshPermissionsAndAppStatus()
        if (viewModel.permissionsSnapshot.value.hasRecordAudioPermission) {
            viewModel.onMicButtonTapped(forChatInput = false)
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = Color(0xFF01081B)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!settings.isLoggedIn) {
                MunnaLoginScreen(
                    onContinueWithGoogle = { userName ->
                        viewModel.loginUser(userName)
                    },
                    onLoginWithUsername = { userName ->
                        viewModel.loginUser(userName)
                    }
                )
            } else {
                HomeScreen(
                    voiceState = voiceState,
                    ttsState = ttsState,
                    settings = settings,
                    permissions = permissions,
                    lastFeedback = lastFeedback,
                    recentCommands = commandHistory,
                    loadedPdf = loadedPdfState,
                    showPdfReaderSheet = showPdfReaderSheet,
                    onClosePdfReaderSheet = { viewModel.closePdfReaderSheet() },
                    onPickNewPdfFile = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                    onSelectPdfPage = { pageIdx -> viewModel.selectPdfPage(pageIdx) },
                    onAnalyzePdfWithAi = { action -> viewModel.analyzeCurrentPdfPageWithAi(action) },
                    onLogoutClick = { viewModel.logoutUser() },
                    onMicClick = handleMicTap,
                    onCancelListening = { viewModel.cancelListening() },
                    onRequestMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onStartOverlayService = {
                        viewModel.toggleSystemOverlayService(true)
                    },
                    onExecuteTextCommand = { cmd -> viewModel.processVoiceOrTextCommand(cmd) },
                    onShortcutClick = { app -> viewModel.launchShortcutApp(app) },
                    onSpeakResponse = { text -> viewModel.speakTextAloud(text) },
                    onStopSpeaking = { viewModel.stopSpeaking() }
                )
            }
        }
    }
}
