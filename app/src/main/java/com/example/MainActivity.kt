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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.signOutUser
import com.example.data.remote.MunnaFirestoreRepository
import com.example.security.configureAppCheck
import com.example.service.FloatingMicService
import com.example.ui.MunnaViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MunnaLoginScreen
import com.example.ui.theme.MunnaAITheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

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
    auth: FirebaseAuth = Firebase.auth
) {
    var currentUser by remember(auth) { mutableStateOf(auth.currentUser) }

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            currentUser = firebaseAuth.currentUser
        }
        auth.addAuthStateListener(listener)
        onDispose {
            auth.removeAuthStateListener(listener)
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
            val signedInUser = currentUser
            if (signedInUser == null) {
                // Unauthenticated session: Render real Google Sign-In screen only.
                // Authenticated ViewModel & Firestore listeners are NOT instantiated here.
                MunnaLoginScreen(
                    onAuthSuccess = {
                        currentUser = auth.currentUser
                    }
                )
            } else {
                // Authenticated session: Key composition & ViewModel by uid so signing out
                // or switching Google accounts cleanly disposes and recreates all state.
                key(signedInUser.uid) {
                    AuthenticatedMunnaVoiceHost(
                        user = signedInUser,
                        externalVoiceQuery = externalVoiceQuery,
                        onConsumeExternalQuery = onConsumeExternalQuery
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedMunnaVoiceHost(
    user: FirebaseUser,
    externalVoiceQuery: String?,
    onConsumeExternalQuery: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    var isSigningOut by remember { mutableStateOf(false) }

    val resolvedDisplayName = remember(user.uid, user.displayName, user.email) {
        user.displayName?.trim()?.takeIf { it.isNotBlank() }
            ?: user.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
            ?: "Munna User"
    }

    // Instantiate MunnaViewModel keyed by user.uid with R.string.firestore_database_id at DI boundary
    val viewModel: MunnaViewModel = viewModel(
        key = user.uid,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                MunnaViewModel(
                    application = app,
                    currentUserId = user.uid,
                    authenticatedDisplayName = resolvedDisplayName,
                    authenticatedEmail = user.email,
                    authenticatedPhotoUrl = user.photoUrl?.toString(),
                    firestoreRepository = MunnaFirestoreRepository(db)
                )
            }
        }
    )

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()
    val permissions by viewModel.permissionsSnapshot.collectAsStateWithLifecycle()
    val lastFeedback by viewModel.lastActionFeedback.collectAsStateWithLifecycle()
    val commandHistory by viewModel.commandHistory.collectAsStateWithLifecycle()
    val loadedPdfState by viewModel.loadedPdfState.collectAsStateWithLifecycle()
    val requestOpenPdfPicker by viewModel.requestOpenPdfPicker.collectAsStateWithLifecycle()
    val showPdfReaderSheet by viewModel.showPdfReaderSheet.collectAsStateWithLifecycle()
    val logoutRequested by viewModel.logoutRequested.collectAsStateWithLifecycle()

    val performRealLogout: () -> Unit = {
        if (!isSigningOut) {
            isSigningOut = true
            signOutUser(
                credentialManager = credentialManager,
                scope = scope,
                onBeforeSignOut = { viewModel.prepareForSignOut() },
                onSignOutComplete = { isSigningOut = false }
            )
        }
    }

    // Handle voice-triggered logout ("Logout karo") via real Firebase Auth + Credential Manager signOut
    LaunchedEffect(logoutRequested) {
        if (logoutRequested) {
            viewModel.consumeLogoutRequest()
            performRealLogout()
        }
    }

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
        authenticatedUserName = resolvedDisplayName,
        isSigningOut = isSigningOut,
        onLogoutClick = performRealLogout,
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
