package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppLanguage
import com.example.data.local.ChatMessageEntity
import com.example.data.local.CommandHistoryEntity
import com.example.data.local.MunnaAgentMode
import com.example.data.local.MunnaDatabase
import com.example.data.local.MunnaPreferences
import com.example.data.local.MunnaRepository
import com.example.data.local.MunnaSettingsState
import com.example.data.local.UserMemoryEntity
import com.example.data.remote.CloudMemoryItem
import com.example.data.remote.CloudUserProfile
import com.example.data.remote.MunnaFirestoreRepository
import com.example.domain.action.AppActionHandler
import com.example.domain.action.InstalledDeviceAppInfo
import com.example.domain.parser.MunnaCommandParser
import com.example.domain.parser.ParsedCommand
import com.example.domain.parser.TargetApp
import com.example.pdf.LoadedPdfDocumentState
import com.example.pdf.MunnaPdfHelper
import com.example.pdf.SampleStudyDocument
import com.example.service.FloatingMicService
import com.example.service.MunnaNotificationListenerService
import com.example.service.ReadableNotificationItem
import com.example.speech.MicStatus
import com.example.speech.MunnaTtsManager
import com.example.speech.MunnaVoiceManager
import com.example.speech.TtsState
import com.example.speech.VoiceUiState
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

enum class MunnaTab {
    HOME,
    AGENT_STUDY,
    CHAT,
    HISTORY,
    SETTINGS
}

sealed interface AiChatGenerationState {
    data object Idle : AiChatGenerationState
    data object Loading : AiChatGenerationState
    data class Streaming(val partialText: String) : AiChatGenerationState
    data class Error(val errorMessage: String) : AiChatGenerationState
}

data class LastActionFeedback(
    val commandText: String,
    val categoryLabel: String,
    val responseText: String,
    val statusBadge: String,
    val isSuccess: Boolean,
    val timestamp: Long = System.currentTimeMillis()
)

data class DevicePermissionsSnapshot(
    val hasRecordAudioPermission: Boolean = false,
    val hasCallPhonePermission: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val hasNotificationAccess: Boolean = false,
    val appInstallStatus: Map<TargetApp, Boolean> = emptyMap(),
    val installedApps: List<InstalledDeviceAppInfo> = emptyList()
)

class MunnaViewModel @JvmOverloads constructor(
    application: Application,
    private val currentUserId: String = "",
    private val authenticatedDisplayName: String = "",
    private val authenticatedEmail: String? = null,
    private val authenticatedPhotoUrl: String? = null,
    private val firestoreRepository: MunnaFirestoreRepository? = null
) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val database = MunnaDatabase.getInstance(appContext)
    private val repository = MunnaRepository(database.munnaDao())
    val preferences = MunnaPreferences(appContext)
    private val actionHandler = AppActionHandler(appContext)
    private val ttsManager = MunnaTtsManager(appContext)
    private val voiceManager = MunnaVoiceManager(appContext) { recognizedText ->
        onVoiceInputRecognized(recognizedText)
    }

    // Shared persona instruction for natural, human-like Indian voice & chat interactions
    private val munnaSystemInstruction = content {
        text(
            """
            आप 'Munna AI' (मुन्ना) हैं — एक असली दोस्त और बड़े भाई जैसा रियल वॉइस एजेंट।
            बात करने का अंदाज़:
            1. बिल्कुल असली इंसान और पक्के दोस्त की तरह स्वाभाविक, गरमजोशी भरी और सरल हिंदी या हिंग्लिश में बात करें ("अरे भाई", "बिल्कुल यार", "चलो करते हैं", "हां बताओ")। रोबोट या ग्राहक सेवा जैसी भाषा कभी न बोलें।
            2. वॉइस जवाब छोटे, स्पष्ट और बोलने में स्वाभाविक रखें (1 से 3 छोटे वाक्य)। बुलेट पॉइंट्स, स्टार (*), या लंबे पैराग्राफ न बोलें ताकि सुनने में असली बातचीत लगे।
            3. सुरक्षा नियम: आप फ़ोन में इंस्टॉल कोई भी सामान्य ऐप खोल सकते हैं, लेकिन किसी भी Payment, UPI, Wallet या Banking ऐप (Google Pay, PhonePe, Paytm, BHIM, CRED, YONO, HDFC, SBI, ICICI आदि) को कभी नहीं खोलते।
            4. आप यूज़र की पिछली बातों और सेव की गई यादों को ध्यान में रखते हैं। डिस्कशन मोड में दोस्ताना चर्चा करें और स्टूडेंट मोड में आसान भारतीय उदाहरणों से पढ़ाएँ।
            """.trimIndent()
        )
    }

    // Structured JSON schema allowing the Voice Agent to both converse naturally AND execute real Android actions
    private val voiceAgentSchema = Schema.obj(
        properties = mapOf(
            "action" to Schema.enumeration(
                values = listOf("NONE", "OPEN_APP", "MAKE_CALL", "OPEN_PDF", "BLOCKED_PAYMENT"),
                description = "Use OPEN_APP when the user wants to launch any installed non-payment app; BLOCKED_PAYMENT if they ask for any payment/UPI/banking app; MAKE_CALL if they want to call someone; OPEN_PDF if they want to read a PDF; NONE for normal conversation, Q&A, discussion, or study."
            ),
            "targetAppName" to Schema.string(
                description = "Exact app name from the installed apps list when action is OPEN_APP, or blocked app name when action is BLOCKED_PAYMENT. Empty string otherwise.",
                nullable = true
            ),
            "phoneOrContact" to Schema.string(
                description = "Contact name or phone digits when action is MAKE_CALL. Empty string otherwise.",
                nullable = true
            ),
            "spokenReply" to Schema.string(
                description = "Natural, warm, human-like spoken reply in Hindi/Hinglish (1 to 3 short conversational sentences, no markdown, no bullets, no emojis) that Munna will speak aloud."
            )
        ),
        optionalProperties = listOf("targetAppName", "phoneOrContact")
    )

    private fun createGeneralModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0.75f
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = munnaSystemInstruction
        )

    private fun createVoiceAgentModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0.7f
                responseMimeType = "application/json"
                responseSchema = voiceAgentSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = munnaSystemInstruction
        )

    // Primary & fallback models initialized lazily (App Check is guaranteed initialized first)
    private val primaryGeneralModel by lazy {
        createGeneralModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackGeneralModel by lazy {
        createGeneralModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private val primaryVoiceAgentModel by lazy {
        createVoiceAgentModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackVoiceAgentModel by lazy {
        createVoiceAgentModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    // Multi-turn in-memory voice conversation turns so Munna remembers natural back-and-forth dialogue
    private val voiceConversationHistory = mutableListOf<Content>()

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel = primaryGeneralModel,
        fallback: GenerativeModel = fallbackGeneralModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    private val _currentTab = MutableStateFlow(MunnaTab.HOME)
    val currentTab: StateFlow<MunnaTab> = _currentTab.asStateFlow()

    private var voiceTargetMode: VoiceTargetMode = VoiceTargetMode.COMMAND_ASSISTANT

    val settings: StateFlow<MunnaSettingsState> = preferences.settings
    val voiceState: StateFlow<VoiceUiState> = voiceManager.voiceState
    val ttsState: StateFlow<TtsState> = ttsManager.ttsState
    val isOverlayServiceRunning: StateFlow<Boolean> = FloatingMicService.isRunning
    val recentNotifications: StateFlow<List<ReadableNotificationItem>> =
        MunnaNotificationListenerService.recentNotifications

    val commandHistory: StateFlow<List<CommandHistoryEntity>> = repository.commandHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val chatMessages: StateFlow<List<ChatMessageEntity>> = repository.chatMessages
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userMemories: StateFlow<List<UserMemoryEntity>> = repository.userMemories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _loadedPdfState = MutableStateFlow(LoadedPdfDocumentState())
    val loadedPdfState: StateFlow<LoadedPdfDocumentState> = _loadedPdfState.asStateFlow()

    private val _requestOpenPdfPicker = MutableStateFlow(false)
    val requestOpenPdfPicker: StateFlow<Boolean> = _requestOpenPdfPicker.asStateFlow()

    private val _showPdfReaderSheet = MutableStateFlow(false)
    val showPdfReaderSheet: StateFlow<Boolean> = _showPdfReaderSheet.asStateFlow()

    private val _logoutRequested = MutableStateFlow(false)
    val logoutRequested: StateFlow<Boolean> = _logoutRequested.asStateFlow()

    private val _cloudSyncError = MutableStateFlow<String?>(null)
    val cloudSyncError: StateFlow<String?> = _cloudSyncError.asStateFlow()

    val cloudProfile: StateFlow<CloudUserProfile?> =
        if (currentUserId.isNotBlank() && firestoreRepository != null) {
            firestoreRepository.observeUserProfile(currentUserId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    _cloudSyncError.value = (firestoreError ?: error).localizedMessage
                    emit(null)
                }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), null)
        } else {
            flowOf<CloudUserProfile?>(null)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), null)
        }

    val cloudMemories: StateFlow<List<CloudMemoryItem>> =
        if (currentUserId.isNotBlank() && firestoreRepository != null) {
            firestoreRepository.observeMemories(currentUserId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    _cloudSyncError.value = (firestoreError ?: error).localizedMessage
                    emit(emptyList())
                }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())
        } else {
            flowOf<List<CloudMemoryItem>>(emptyList())
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())
        }

    private var currentSampleDoc: SampleStudyDocument? = null

    private val _lastActionFeedback = MutableStateFlow<LastActionFeedback?>(
        LastActionFeedback(
            commandText = "Bolo, main sun raha hoon...",
            categoryLabel = "स्मार्ट एजेंट तैयार (Ready)",
            responseText = "Bolo, main sun raha hoon...",
            statusBadge = "मुन्ना तैयार है",
            isSuccess = true
        )
    )
    val lastActionFeedback: StateFlow<LastActionFeedback?> = _lastActionFeedback.asStateFlow()

    private val _aiChatState = MutableStateFlow<AiChatGenerationState>(AiChatGenerationState.Idle)
    val aiChatState: StateFlow<AiChatGenerationState> = _aiChatState.asStateFlow()

    private val _chatDraftInput = MutableStateFlow("")
    val chatDraftInput: StateFlow<String> = _chatDraftInput.asStateFlow()

    private val _permissionsSnapshot = MutableStateFlow(readDevicePermissions())
    val permissionsSnapshot: StateFlow<DevicePermissionsSnapshot> = _permissionsSnapshot.asStateFlow()

    init {
        refreshPermissionsAndAppStatus()
        seedInitialDataIfNeeded()
        // Load default sample study note so PDF reader is immediately ready to test
        loadSampleStudyDocument(MunnaPdfHelper.sampleStudyDocuments.first(), speakIntro = false)
        syncAuthenticatedUserToCloud()
    }

    private fun syncAuthenticatedUserToCloud() {
        if (currentUserId.isBlank()) return
        val resolvedName = authenticatedDisplayName.trim()
            .ifBlank { authenticatedEmail?.substringBefore("@").orEmpty() }
            .ifBlank { "Munna User" }
        preferences.setLoggedIn(true, resolvedName)

        viewModelScope.launch {
            firestoreRepository?.syncSignedInUserProfile(
                displayName = resolvedName,
                email = authenticatedEmail,
                photoUrl = authenticatedPhotoUrl,
                agentMode = settings.value.agentMode.name
            )?.onFailure { err ->
                _cloudSyncError.value = err.localizedMessage
            }
        }
    }

    private fun seedInitialDataIfNeeded() {
        viewModelScope.launch {
            val existingMessages = repository.chatMessages.first()
            if (existingMessages.isEmpty()) {
                repository.addChatMessage(
                    sender = "MUNNA",
                    messageText = "नमस्ते भाई! 👋 मैं मुन्ना AI हूँ — आपका पर्सनल एजेंट, डिस्कशन पार्टनर और पढ़ाई का साथी।\n\n• बोलकर कोई भी ऐप खोलें (🔒 Payment Apps सुरक्षित रूप से ब्लॉक हैं)\n• बोलकर कॉल लगाएँ (\"9876543210 पर कॉल करो\")\n• PDF फ़ाइल अपलोड करके मुझसे पढ़वाएँ और समझें\n• बोलें: \"मुझसे डिस्कस करो\" या \"मेरे साथ पढ़ाई करो\"!"
                )
            }
            val existingMemories = repository.getMemoriesSnapshot()
            if (existingMemories.isEmpty()) {
                repository.saveLearnedMemory(
                    category = "सुरक्षा नियम (Security)",
                    memoryKey = "payment_lock_rule",
                    memoryValue = "पेमेंट और बैंकिंग ऐप्स (GPay, PhonePe, Paytm, BHIM) हमेशा लॉक हैं"
                )
                repository.saveLearnedMemory(
                    category = "कॉल संपर्क (Contact)",
                    memoryKey = "contact_emergency",
                    memoryValue = "आपातकालीन सहायता हेल्पलाइन: 112",
                    contactPhone = "112"
                )
            }
        }
    }

    fun refreshPermissionsAndAppStatus() {
        _permissionsSnapshot.value = readDevicePermissions()
    }

    private fun readDevicePermissions(): DevicePermissionsSnapshot {
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val hasCall = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val hasOverlay = Settings.canDrawOverlays(appContext)
        val hasNotif = MunnaNotificationListenerService.isNotificationAccessGranted(appContext)

        val installMap = TargetApp.entries.associateWith { app ->
            actionHandler.isAppAvailable(app)
        }
        val installedList = actionHandler.getInstalledLaunchableApps()

        return DevicePermissionsSnapshot(
            hasRecordAudioPermission = hasMic,
            hasCallPhonePermission = hasCall,
            hasOverlayPermission = hasOverlay,
            hasNotificationAccess = hasNotif,
            appInstallStatus = installMap,
            installedApps = installedList
        )
    }

    fun selectTab(tab: MunnaTab) {
        _currentTab.value = tab
        refreshPermissionsAndAppStatus()
    }

    fun prepareForSignOut() {
        voiceManager.cancelListening()
        ttsManager.stop()
        voiceConversationHistory.clear()
        _showPdfReaderSheet.value = false
        _logoutRequested.value = false
        preferences.setLoggedIn(false, "")
    }

    fun requestLogout() {
        _logoutRequested.value = true
    }

    fun consumeLogoutRequest() {
        _logoutRequested.value = false
    }

    fun consumePdfPickerRequest() {
        _requestOpenPdfPicker.value = false
    }

    fun closePdfReaderSheet() {
        _showPdfReaderSheet.value = false
    }

    fun openPdfReaderSheet() {
        _showPdfReaderSheet.value = true
    }

    fun setAgentMode(mode: MunnaAgentMode, speakConfirmation: Boolean = true) {
        preferences.setAgentMode(mode)
        if (currentUserId.isNotBlank()) {
            viewModelScope.launch {
                firestoreRepository?.updateAgentMode(mode.name)
            }
        }
        if (speakConfirmation) {
            val msg = when (mode) {
                MunnaAgentMode.SMART_AGENT -> "भाई, अब मैं स्मार्ट एजेंट मोड में हूँ। बताओ कौन सा ऐप खोलना है या किसे कॉल लगाना है?"
                MunnaAgentMode.DISCUSSION_PARTNER -> "भाई, लाइव डिस्कशन मोड चालू हो गया है! बताओ आज किस मुद्दे या विचार पर चर्चा करें?"
                MunnaAgentMode.STUDENT_TUTOR -> "भाई, स्टूडेंट पढ़ाई मोड चालू है! बताओ आज कौन-सा विषय या PDF चैप्टर आसान भाषा में समझना है?"
            }
            speakTextAloud(msg)
        }
    }

    fun updateChatDraft(text: String) {
        _chatDraftInput.value = text
    }

    fun addPersonalMemoryFact(category: String, factText: String, contactPhone: String = "") {
        val cleanFact = factText.trim()
        if (cleanFact.isBlank()) return
        viewModelScope.launch {
            val key = if (contactPhone.isNotBlank()) {
                "contact_${cleanFact.lowercase().take(18)}"
            } else {
                "custom_${cleanFact.lowercase().take(20).hashCode()}"
            }
            repository.saveLearnedMemory(
                category = category,
                memoryKey = key,
                memoryValue = if (contactPhone.isNotBlank()) "$cleanFact ($contactPhone)" else cleanFact,
                contactPhone = contactPhone.trim()
            )
        }
    }

    fun deletePersonalMemory(id: Long) {
        viewModelScope.launch {
            repository.deleteMemory(id)
        }
    }

    /**
     * Loads a real PDF document from Android's Document Picker URI and renders page 0.
     */
    fun loadPdfFromUri(uri: Uri) {
        viewModelScope.launch {
            currentSampleDoc = null
            _showPdfReaderSheet.value = true
            val fileName = MunnaPdfHelper.resolveFileName(appContext, uri)
            _loadedPdfState.value = LoadedPdfDocumentState(
                uriString = uri.toString(),
                fileName = fileName,
                currentPageIndex = 0,
                totalPages = 1,
                isSampleDocument = false,
                isAnalyzingWithAi = true,
                extractedOrAnalyzedText = "PDF पेज लोड हो रहा है और मुन्ना इसे पढ़ रहा है…"
            )

            val (bitmap, pageCount) = MunnaPdfHelper.renderPdfPageBitmap(appContext, uri, 0)
            if (bitmap != null && pageCount > 0) {
                _loadedPdfState.value = _loadedPdfState.value.copy(
                    currentPageBitmap = bitmap,
                    totalPages = pageCount,
                    currentPageIndex = 0
                )
                analyzeCurrentPdfPageWithAi(promptAction = "READ_AND_EXPLAIN")
            } else {
                val err = "माफ़ करना भाई, यह PDF फ़ाइल खुल नहीं सकी। कृपया कोई दूसरी PDF फ़ाइल चुनें।"
                _loadedPdfState.value = _loadedPdfState.value.copy(
                    isAnalyzingWithAi = false,
                    extractedOrAnalyzedText = err
                )
                speakTextAloud(err)
            }
        }
    }

    fun selectPdfPage(newPageIndex: Int) {
        val current = _loadedPdfState.value
        if (current.totalPages <= 0) return
        val targetIndex = newPageIndex.coerceIn(0, current.totalPages - 1)
        if (targetIndex == current.currentPageIndex && !current.isAnalyzingWithAi) return

        viewModelScope.launch {
            if (current.isSampleDocument) {
                val sample = currentSampleDoc ?: return@launch
                val pageText = sample.contentPages.getOrElse(targetIndex) { sample.contentPages.first() }
                _loadedPdfState.value = current.copy(
                    currentPageIndex = targetIndex,
                    extractedOrAnalyzedText = pageText
                )
                speakTextAloud(pageText)
            } else if (current.uriString.isNotBlank()) {
                val uri = Uri.parse(current.uriString)
                _loadedPdfState.value = current.copy(
                    currentPageIndex = targetIndex,
                    isAnalyzingWithAi = true,
                    extractedOrAnalyzedText = "पेज ${targetIndex + 1} पढ़ा जा रहा है…"
                )
                val (bitmap, total) = MunnaPdfHelper.renderPdfPageBitmap(appContext, uri, targetIndex)
                _loadedPdfState.value = _loadedPdfState.value.copy(
                    currentPageBitmap = bitmap,
                    totalPages = total.coerceAtLeast(1)
                )
                if (bitmap != null) {
                    analyzeCurrentPdfPageWithAi(promptAction = "READ_AND_EXPLAIN")
                }
            }
        }
    }

    fun loadSampleStudyDocument(doc: SampleStudyDocument, speakIntro: Boolean = true) {
        currentSampleDoc = doc
        val firstPage = doc.contentPages.firstOrNull().orEmpty()
        _loadedPdfState.value = LoadedPdfDocumentState(
            uriString = "",
            fileName = "${doc.title}.pdf",
            currentPageIndex = 0,
            totalPages = doc.contentPages.size,
            currentPageBitmap = null,
            extractedOrAnalyzedText = firstPage,
            isSampleDocument = true,
            isAnalyzingWithAi = false
        )
        if (speakIntro) {
            speakTextAloud("भाई, मैंने '${doc.title}' के नोट्स खोल दिए हैं। $firstPage")
        }
    }

    /**
     * Uses Gemini Multimodal (`gemini-3.8-flash`) to read, explain, quiz, or discuss the active PDF page.
     */
    fun analyzeCurrentPdfPageWithAi(promptAction: String) {
        val current = _loadedPdfState.value
        viewModelScope.launch {
            _loadedPdfState.value = current.copy(isAnalyzingWithAi = true)
            val instruction = when (promptAction) {
                "READ_ONLY" -> "इस पेज पर जो लिखा है उसे साफ़ और सरल हिंदी में पढ़कर सुनाएँ ताकि यूज़र सुनकर समझ सके।"
                "QUIZ_ME" -> "एक अच्छे शिक्षक (Student Tutor) की तरह इस पेज के आधार पर छात्र से 3 महत्वपूर्ण सवाल पूछें और उनके संक्षिप्त उत्तर भी नीचे बताएँ।"
                "DISCUSS_PDF" -> "एक दोस्ताना डिस्कशन पार्टनर की तरह इस पेज के मुख्य विचार पर चर्चा शुरू करें और यूज़र से उसकी राय पूछें।"
                else -> "इस PDF पेज को ध्यान से पढ़ें। पहले मुख्य बातें सरल हिंदी में बताएँ और फिर एक बड़े भाई/टीचर की तरह आसान उदाहरण देकर समझाएँ।"
            }

            try {
                val bitmap = current.currentPageBitmap
                val output = runWithFallback(
                    primary = primaryGeneralModel,
                    fallback = fallbackGeneralModel
                ) { model ->
                    val buffer = StringBuilder()
                    val stream = if (bitmap != null && !current.isSampleDocument) {
                        model.generateContentStream(
                            content {
                                image(bitmap)
                                text("फ़ाइल: ${current.fileName}, पेज ${current.currentPageIndex + 1}/${current.totalPages}.\nनिर्देश: $instruction")
                            }
                        )
                    } else {
                        val baseText = current.extractedOrAnalyzedText
                        model.generateContentStream(
                            "नोट्स सामग्री:\n$baseText\n\nनिर्देश: $instruction"
                        )
                    }
                    stream.collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            buffer.append(delta)
                        }
                    }
                    buffer.toString().trim()
                }

                if (output.isNotBlank()) {
                    _loadedPdfState.value = _loadedPdfState.value.copy(
                        isAnalyzingWithAi = false,
                        extractedOrAnalyzedText = output
                    )
                    repository.addChatMessage("MUNNA", "📄 [${current.fileName} - पेज ${current.currentPageIndex + 1}]:\n$output")
                    speakTextAloud(output.replace("*", "").take(340))
                } else {
                    _loadedPdfState.value = _loadedPdfState.value.copy(isAnalyzingWithAi = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "PDF AI analysis failed", e)
                val fallbackMsg = if (current.isSampleDocument) {
                    current.extractedOrAnalyzedText
                } else {
                    "माफ़ करना भाई, अभी AI से PDF पेज का विश्लेषण करने में नेटवर्क समस्या आई: ${e.localizedMessage ?: "Network Error"}"
                }
                _loadedPdfState.value = _loadedPdfState.value.copy(
                    isAnalyzingWithAi = false,
                    extractedOrAnalyzedText = fallbackMsg
                )
            }
        }
    }

    /**
     * Starts or cancels microphone speech recognition.
     */
    fun onMicButtonTapped(forChatInput: Boolean = false) {
        refreshPermissionsAndAppStatus()
        if (!_permissionsSnapshot.value.hasRecordAudioPermission) {
            voiceManager.setPermissionDeniedError()
            return
        }

        if (voiceState.value.status == MicStatus.LISTENING) {
            voiceManager.cancelListening()
            return
        }

        ttsManager.stop()
        voiceTargetMode = if (forChatInput) {
            VoiceTargetMode.CHAT_INPUT
        } else {
            VoiceTargetMode.COMMAND_ASSISTANT
        }

        val localeTag = settings.value.language.speechLocaleTag
        voiceManager.startListening(localeTag)
    }

    fun cancelListening() {
        voiceManager.cancelListening()
    }

    fun onMicPermissionResult(granted: Boolean, forChatInput: Boolean = false) {
        refreshPermissionsAndAppStatus()
        if (granted) {
            onMicButtonTapped(forChatInput = forChatInput)
        } else {
            voiceManager.setPermissionDeniedError()
        }
    }

    private fun onVoiceInputRecognized(recognizedText: String) {
        if (voiceTargetMode == VoiceTargetMode.CHAT_INPUT) {
            _chatDraftInput.value = recognizedText
            sendChatMessage(recognizedText)
        } else {
            processVoiceOrTextCommand(recognizedText)
        }
    }

    /**
     * Automatically learns from user statements and builds a personalized context string
     * from Room (`user_memories` + `command_history`) so Munna acts as an intelligent learning agent.
     */
    private suspend fun learnAndBuildAgentContext(latestInput: String): String {
        val currentSettings = settings.value
        if (currentSettings.agentLearningEnabled) {
            MunnaCommandParser.extractLearnedMemoryIfAny(latestInput)?.let { learned ->
                repository.saveLearnedMemory(
                    category = learned.category,
                    memoryKey = learned.memoryKey,
                    memoryValue = learned.memoryValue,
                    contactPhone = learned.contactPhone
                )
            }
        }

        val memories = repository.getMemoriesSnapshot()
        val recentCmds = commandHistory.value.take(5)
        val mode = currentSettings.agentMode

        val modeDirective = when (mode) {
            MunnaAgentMode.SMART_AGENT ->
                "आप अभी 'स्मार्ट पर्सनल एजेंट' मोड में हैं। दोस्त की तरह मददगार जवाब दें और यूज़र की पसंद का ध्यान रखें।"
            MunnaAgentMode.DISCUSSION_PARTNER ->
                "आप अभी 'लाइव डिस्कशन पार्टनर' (Discussion Mode) में हैं। यूज़र के साथ दोस्त की तरह विचार-विमर्श करें, दोनों पहलू बताएँ और अंत में यूज़र से एक रोचक सवाल ज़रूर पूछें ताकि चर्चा आगे बढ़े।"
            MunnaAgentMode.STUDENT_TUTOR ->
                "आप अभी 'स्टूडेंट गुरु / टीचर' (Student Study Mode) में हैं। छात्र को बड़े भाई की तरह बहुत आसान भाषा और उदाहरण देकर समझाएँ, और अंत में उसकी समझ जांचने के लिए 1 छोटा सवाल पूछें।"
        }

        val memoryLines = if (memories.isNotEmpty()) {
            memories.take(10).joinToString("\n") { "- [${it.category}] ${it.memoryValue}" }
        } else {
            "- अभी कोई विशेष व्यक्तिगत जानकारी सेव नहीं है।"
        }

        val usageLines = if (recentCmds.isNotEmpty()) {
            recentCmds.joinToString(", ") { it.recognizedText }
        } else {
            "कोई हालिया कमांड नहीं"
        }

        return """
            सक्रिय मोड निर्देश: $modeDirective
            यूज़र के डेटा से सीखी गई यादें (Learned User Memory):
            $memoryLines
            यूज़र के हालिया कमांड/आदतें: $usageLines
        """.trimIndent()
    }

    /**
     * Processes a voice or text command using local command matching first,
     * enforcing PaymentAppSecurityGuard, supporting voice calling, PDF reading,
     * mode switching, and falling back to the memory-aware Gemini AI Agent.
     */
    fun processVoiceOrTextCommand(rawCommand: String) {
        val trimmed = rawCommand.trim()
        if (trimmed.isBlank()) return

        viewModelScope.launch {
            voiceManager.setProcessingState(trimmed)
            val currentSettings = settings.value

            // Auto-learn any personal fact / contact number mentioned in the command
            if (currentSettings.agentLearningEnabled) {
                MunnaCommandParser.extractLearnedMemoryIfAny(trimmed)?.let { learned ->
                    repository.saveLearnedMemory(
                        category = learned.category,
                        memoryKey = learned.memoryKey,
                        memoryValue = learned.memoryValue,
                        contactPhone = learned.contactPhone
                    )
                    if (currentUserId.isNotBlank()) {
                        firestoreRepository?.upsertCloudMemory(
                            category = learned.category,
                            memoryKey = learned.memoryKey,
                            memoryValue = learned.memoryValue,
                            contactPhone = learned.contactPhone.takeIf { it.isNotBlank() }
                        )
                    }
                }
            }

            val parsed = MunnaCommandParser.parse(trimmed)

            when (parsed) {
                is ParsedCommand.BlockedPaymentApp -> {
                    val execResult = actionHandler.buildBlockedPaymentAppResult(
                        blockedAppName = parsed.blockedAppName,
                        language = currentSettings.language
                    )
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = false
                    )
                }

                is ParsedCommand.OpenApp -> {
                    val execResult = actionHandler.launchTargetApp(parsed.targetApp, currentSettings.language)
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = execResult.isSuccess
                    )
                }

                is ParsedCommand.OpenCustomAppByName -> {
                    val execResult = actionHandler.launchCustomAppByName(parsed.requestedAppName, currentSettings.language)
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = execResult.isSuccess
                    )
                }

                is ParsedCommand.MakePhoneCall -> {
                    val memories = repository.getMemoriesSnapshot()
                    val execResult = actionHandler.placeVoiceCall(
                        targetNameOrNumber = parsed.targetNameOrNumber,
                        extractedDigits = parsed.extractedDigits,
                        savedMemories = memories,
                        language = currentSettings.language
                    )
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = execResult.isSuccess
                    )
                }

                is ParsedCommand.OpenPdfReader -> {
                    _showPdfReaderSheet.value = true
                    _requestOpenPdfPicker.value = true
                    val msg = "ठीक है भाई, अपनी PDF फ़ाइल चुनें — मैं उसे पढ़कर सुनाऊँगा और आसान भाषा में समझाऊँगा!"
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = msg,
                        detailText = msg,
                        statusBadge = "📄 PDF चुनें",
                        isSuccess = true
                    )
                }

                is ParsedCommand.LogoutUser -> {
                    val msg = "ठीक है भाई, लॉगआउट कर रहा हूँ। फिर मिलेंगे!"
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = msg,
                        detailText = msg,
                        statusBadge = "लॉगआउट किया गया",
                        isSuccess = true
                    )
                    _logoutRequested.value = true
                }

                is ParsedCommand.StartBackgroundAgent -> {
                    val started = toggleSystemOverlayService(true)
                    val msg = if (started) {
                        "ठीक है भाई, बैकग्राउंड फ़्लोटिंग माइक चालू कर दिया है। अब मैं बैकग्राउंड में भी आपकी आवाज़ सुनूँगा!"
                    } else {
                        "भाई, बैकग्राउंड माइक के लिए कृपया सेटिंग्स में 'Display over other apps' की अनुमति दें।"
                    }
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = msg,
                        detailText = msg,
                        statusBadge = if (started) "बैकग्राउंड एजेंट चालू" else "अनुमति आवश्यक",
                        isSuccess = started
                    )
                }

                is ParsedCommand.SwitchAgentMode -> {
                    preferences.setAgentMode(parsed.targetMode)
                    if (parsed.initialTopic.length >= 2) {
                        handleGeneralAiCommand(
                            rawText = trimmed,
                            parsed = ParsedCommand.AskAiQuestion(trimmed, parsed.normalizedText, trimmed)
                        )
                    } else {
                        val msg = when (parsed.targetMode) {
                            MunnaAgentMode.DISCUSSION_PARTNER ->
                                "बिल्कुल भाई! चलो दोस्त की तरह डिस्कस करते हैं। बताओ आज किस टॉपिक पर बात करें — करियर, टेक्नोलॉजी, पढ़ाई या कोई और मुद्दा?"
                            MunnaAgentMode.STUDENT_TUTOR ->
                                "शाबाश भाई! स्टूडेंट पढ़ाई मोड चालू हो गया है। बताओ आज कौन-सा सब्जेक्ट या टॉपिक पढ़ना है? मैं तुम्हें आसान उदाहरणों के साथ सिखाऊँगा!"
                            MunnaAgentMode.SMART_AGENT ->
                                "हाँ भाई, मैं स्मार्ट एजेंट मोड में तैयार हूँ!"
                        }
                        completeLocalCommand(
                            rawText = trimmed,
                            normalizedText = parsed.normalizedText,
                            category = parsed.categoryLabel,
                            spokenResponse = msg,
                            detailText = msg,
                            statusBadge = "${parsed.targetMode.badgeEmoji} ${parsed.targetMode.titleHindi}",
                            isSuccess = true
                        )
                    }
                }

                is ParsedCommand.TellTime -> {
                    val execResult = actionHandler.getCurrentTimeResponse(currentSettings.language)
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = true
                    )
                }

                is ParsedCommand.TellDate -> {
                    val execResult = actionHandler.getCurrentDateResponse(currentSettings.language)
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = true
                    )
                }

                is ParsedCommand.GreetingOrListen -> {
                    val execResult = actionHandler.getGreetingResponse(currentSettings.language)
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = parsed.normalizedText,
                        category = parsed.categoryLabel,
                        spokenResponse = execResult.spokenResponse,
                        detailText = execResult.detailMessage,
                        statusBadge = execResult.statusSummary,
                        isSuccess = true
                    )
                }

                is ParsedCommand.ReadNotifications -> {
                    handleReadNotificationsCommand(trimmed, parsed)
                }

                is ParsedCommand.AskAiQuestion -> {
                    handleGeneralAiCommand(trimmed, parsed)
                }

                is ParsedCommand.EmptyOrUnclear -> {
                    val msg = "माफ़ करना भाई, आपकी बात साफ़ समझ नहीं आई। कृपया दोबारा बोलें।"
                    completeLocalCommand(
                        rawText = trimmed,
                        normalizedText = "",
                        category = parsed.categoryLabel,
                        spokenResponse = msg,
                        detailText = msg,
                        statusBadge = "अस्पष्ट कमांड",
                        isSuccess = false
                    )
                }
            }
        }
    }

    fun launchShortcutApp(app: TargetApp) {
        processVoiceOrTextCommand(app.sampleCommand)
    }

    private suspend fun handleReadNotificationsCommand(
        rawText: String,
        parsed: ParsedCommand.ReadNotifications
    ) {
        refreshPermissionsAndAppStatus()
        val hasAccess = _permissionsSnapshot.value.hasNotificationAccess
        val notifs = recentNotifications.value

        if (!hasAccess) {
            val msg = "भाई, नोटिफिकेशन पढ़ने के लिए पहले सेटिंग्स में जाकर 'Notification Access' की अनुमति देनी होगी।"
            completeLocalCommand(
                rawText = rawText,
                normalizedText = parsed.normalizedText,
                category = parsed.categoryLabel,
                spokenResponse = msg,
                detailText = msg,
                statusBadge = "अनुमति आवश्यक (Permission Needed)",
                isSuccess = false
            )
            return
        }

        if (notifs.isEmpty()) {
            val msg = "भाई, अभी कोई नया नोटिफिकेशन या WhatsApp संदेश नहीं आया है।"
            completeLocalCommand(
                rawText = rawText,
                normalizedText = parsed.normalizedText,
                category = parsed.categoryLabel,
                spokenResponse = msg,
                detailText = msg,
                statusBadge = "कोई नया संदेश नहीं",
                isSuccess = true
            )
        } else {
            val latest = notifs.first()
            val spoken = "${latest.appDisplayName} पर ${latest.senderOrTitle} का संदेश है: ${latest.contentSummary}"
            completeLocalCommand(
                rawText = rawText,
                normalizedText = parsed.normalizedText,
                category = parsed.categoryLabel,
                spokenResponse = spoken,
                detailText = spoken,
                statusBadge = "${latest.appDisplayName} नोटिफिकेशन पढ़ा गया",
                isSuccess = true
            )
        }
    }

    /**
     * Real Conversational Voice Agent Brain:
     * Uses structured JSON via `gemini-4-hydrogen` (ThinkingLevel.LOW) + `gemini-3.5-flash-lite` (MINIMAL)
     * failover with multi-turn memory and the live list of installed non-payment apps so Munna can BOTH
     * talk naturally like a real human friend AND open ANY installed non-payment app, make calls, or read PDFs.
     */
    private suspend fun handleGeneralAiCommand(
        rawText: String,
        parsed: ParsedCommand.AskAiQuestion
    ) {
        val currentSettings = settings.value
        try {
            val agentContext = learnAndBuildAgentContext(rawText)
            val installedAppNames = actionHandler.getLaunchableNonPaymentAppNames(limit = 60)
            val appsContextLine = if (installedAppNames.isNotEmpty()) {
                installedAppNames.joinToString(", ")
            } else {
                "YouTube, Chrome, Camera, Settings, Files, Calculator, Clock, Dialer"
            }

            val langInstruction = when (currentSettings.language) {
                AppLanguage.HINDI -> "spokenReply को बिल्कुल असली इंसान की तरह सरल, दोस्ताना बोलचाल की हिंदी (देवनागरी) में 1 से 3 छोटे वाक्यों में लिखें।"
                AppLanguage.HINGLISH -> "spokenReply ko bilkul asli insaan aur dost ki tarah natural Hinglish (Roman script) mein 1 se 3 chhote sentences mein likhein."
                AppLanguage.ENGLISH -> "Write spokenReply in natural, warm, conversational Indian English (1 to 3 short sentences)."
            }

            val userPrompt = """
                $agentContext
                फ़ोन में इंस्टॉल सामान्य ऐप्स (जिन्हें आप खोल सकते हैं): $appsContextLine
                सुरक्षा नियम: किसी भी Payment, UPI, Wallet या Banking ऐप (GPay, PhonePe, Paytm, BHIM, CRED, YONO, Bank आदि) के लिए हमेशा action = "BLOCKED_PAYMENT" चुनें।
                यदि यूज़र किसी भी सामान्य ऐप को खोलने को कहे (सीधे या घुमाकर, जैसे 'गाना सुनने वाला ऐप खोलो' या 'शॉपिंग ऐप खोलो'), तो ऊपर दी गई इंस्टॉल ऐप्स की लिस्ट में से सबसे सही ऐप का नाम targetAppName में दें और action = "OPEN_APP" चुनें।
                यदि यूज़र सिर्फ बात कर रहा है, हाल-चाल पूछ रहा है, पढ़ाई या डिस्कशन कर रहा है, तो action = "NONE" चुनें और असली दोस्त की तरह जवाब दें।
                भाषा निर्देश: $langInstruction

                यूज़र ने अभी बोला: "$rawText"
            """.trimIndent()

            val jsonString = runWithFallback(
                primary = primaryVoiceAgentModel,
                fallback = fallbackVoiceAgentModel
            ) { model ->
                val chat = model.startChat(history = voiceConversationHistory.toList())
                val buffer = StringBuilder()
                chat.sendMessageStream(userPrompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString().trim()
            }

            if (jsonString.isBlank()) {
                throw IllegalStateException("AI एजेंट से खाली उत्तर प्राप्त हुआ।")
            }

            val json = JSONObject(jsonString)
            val agentAction = json.optString("action", "NONE").uppercase()
            val targetAppName = json.optString("targetAppName", "").trim()
            val phoneOrContact = json.optString("phoneOrContact", "").trim()
            val aiSpokenReply = json.optString("spokenReply", "").trim()

            // Save clean conversational turn into multi-turn voice memory (cap at 10 exchanges = 20 Content items)
            if (aiSpokenReply.isNotBlank()) {
                voiceConversationHistory.add(content("user") { text(rawText) })
                voiceConversationHistory.add(content("model") { text(aiSpokenReply) })
                while (voiceConversationHistory.size > MAX_VOICE_HISTORY_ENTRIES) {
                    voiceConversationHistory.removeAt(0)
                }
            }

            when (agentAction) {
                "BLOCKED_PAYMENT" -> {
                    val blockedLabel = targetAppName.ifBlank { "Payment App" }
                    val blockedResult = actionHandler.buildBlockedPaymentAppResult(blockedLabel, currentSettings.language)
                    val spoken = aiSpokenReply.ifBlank { blockedResult.spokenResponse }
                    repository.addChatMessage("USER", rawText)
                    repository.addChatMessage("MUNNA", spoken)
                    completeLocalCommand(
                        rawText = rawText,
                        normalizedText = parsed.normalizedText,
                        category = "🔒 पेमेंट सुरक्षा लॉक",
                        spokenResponse = spoken,
                        detailText = spoken,
                        statusBadge = blockedResult.statusSummary,
                        isSuccess = false
                    )
                }

                "OPEN_APP" -> {
                    if (targetAppName.isNotBlank()) {
                        val launchResult = actionHandler.launchCustomAppByName(targetAppName, currentSettings.language)
                        val spoken = if (launchResult.appLaunched) {
                            aiSpokenReply.ifBlank { launchResult.spokenResponse }
                        } else {
                            // Never falsely claim an app opened if startActivity did not succeed!
                            launchResult.spokenResponse
                        }
                        repository.addChatMessage("USER", rawText)
                        repository.addChatMessage("MUNNA", spoken)
                        completeLocalCommand(
                            rawText = rawText,
                            normalizedText = parsed.normalizedText,
                            category = "ऐप खोलें ($targetAppName)",
                            spokenResponse = spoken,
                            detailText = spoken,
                            statusBadge = launchResult.statusSummary,
                            isSuccess = launchResult.isSuccess
                        )
                    } else {
                        val fallbackReply = aiSpokenReply.ifBlank { "भाई, बताइए कौन-सा ऐप खोलना है?" }
                        repository.addChatMessage("USER", rawText)
                        repository.addChatMessage("MUNNA", fallbackReply)
                        completeLocalCommand(
                            rawText = rawText,
                            normalizedText = parsed.normalizedText,
                            category = "${currentSettings.agentMode.badgeEmoji} ${currentSettings.agentMode.titleHindi}",
                            spokenResponse = fallbackReply,
                            detailText = fallbackReply,
                            statusBadge = "मुन्ना एजेंट",
                            isSuccess = true
                        )
                    }
                }

                "MAKE_CALL" -> {
                    val digits = phoneOrContact.filter { it.isDigit() || it == '+' }
                    val memories = repository.getMemoriesSnapshot()
                    val callResult = actionHandler.placeVoiceCall(
                        targetNameOrNumber = phoneOrContact.ifBlank { rawText },
                        extractedDigits = digits,
                        savedMemories = memories,
                        language = currentSettings.language
                    )
                    val spoken = if (callResult.isSuccess && aiSpokenReply.isNotBlank()) {
                        aiSpokenReply
                    } else {
                        callResult.spokenResponse
                    }
                    repository.addChatMessage("USER", rawText)
                    repository.addChatMessage("MUNNA", spoken)
                    completeLocalCommand(
                        rawText = rawText,
                        normalizedText = parsed.normalizedText,
                        category = "📞 वॉइस कॉल",
                        spokenResponse = spoken,
                        detailText = spoken,
                        statusBadge = callResult.statusSummary,
                        isSuccess = callResult.isSuccess
                    )
                }

                "OPEN_PDF" -> {
                    _showPdfReaderSheet.value = true
                    _requestOpenPdfPicker.value = true
                    val spoken = aiSpokenReply.ifBlank {
                        "ठीक है भाई, अपनी PDF फ़ाइल चुनिए, मैं पढ़कर आसान भाषा में समझा दूँगा।"
                    }
                    repository.addChatMessage("USER", rawText)
                    repository.addChatMessage("MUNNA", spoken)
                    completeLocalCommand(
                        rawText = rawText,
                        normalizedText = parsed.normalizedText,
                        category = "📄 PDF रीडर",
                        spokenResponse = spoken,
                        detailText = spoken,
                        statusBadge = "📄 PDF चुनें",
                        isSuccess = true
                    )
                }

                else -> {
                    val reply = aiSpokenReply.ifBlank {
                        throw IllegalStateException("AI से खाली उत्तर प्राप्त हुआ।")
                    }
                    repository.addChatMessage("USER", rawText)
                    repository.addChatMessage("MUNNA", reply)
                    completeLocalCommand(
                        rawText = rawText,
                        normalizedText = parsed.normalizedText,
                        category = "${currentSettings.agentMode.badgeEmoji} ${currentSettings.agentMode.titleHindi}",
                        spokenResponse = reply,
                        detailText = reply,
                        statusBadge = "मुन्ना वॉइस एजेंट",
                        isSuccess = true
                    )
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI voice agent timed out after fallback attempt", e)
            val errMsg = "माफ़ करना भाई, नेटवर्क थोड़ा धीमा है और जवाब आने में ज़्यादा समय लग गया। एक बार फिर से बोलिए।"
            completeLocalCommand(
                rawText = rawText,
                normalizedText = parsed.normalizedText,
                category = parsed.categoryLabel,
                spokenResponse = errMsg,
                detailText = errMsg,
                statusBadge = "AI टाइमआउट",
                isSuccess = false
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI voice agent failed", e)
            val errMsg = "माफ़ करना भाई, अभी AI एजेंट से जुड़ने में दिक्कत आ रही है: ${e.localizedMessage ?: "Network Error"}"
            completeLocalCommand(
                rawText = rawText,
                normalizedText = parsed.normalizedText,
                category = parsed.categoryLabel,
                spokenResponse = "माफ़ करना भाई, अभी इंटरनेट या AI सेवा में दिक्कत आ रही है।",
                detailText = errMsg,
                statusBadge = "AI सेवा त्रुटि",
                isSuccess = false
            )
        }
    }

    private suspend fun completeLocalCommand(
        rawText: String,
        normalizedText: String,
        category: String,
        spokenResponse: String,
        detailText: String,
        statusBadge: String,
        isSuccess: Boolean
    ) {
        val currentSettings = settings.value
        _lastActionFeedback.value = LastActionFeedback(
            commandText = rawText,
            categoryLabel = category,
            responseText = detailText,
            statusBadge = statusBadge,
            isSuccess = isSuccess
        )

        voiceManager.setCompletedState(rawText)

        if (currentSettings.spokenResponsesEnabled) {
            ttsManager.speak(
                text = spokenResponse,
                enabled = true,
                speechRate = currentSettings.speechRate,
                pitch = currentSettings.speechPitch
            )
        }

        if (currentSettings.saveCommandHistory) {
            repository.logCommand(
                recognizedText = rawText,
                normalizedCommand = normalizedText,
                intentCategory = category,
                actionStatus = statusBadge,
                spokenResponse = detailText,
                isSuccess = isSuccess
            )
        }
    }

    /**
     * Sends a message in the dedicated AI Chat screen using streaming (`generateContentStream`)
     * enriched with Munna's learned Personal Memory and active Agent Mode (Agent / Discussion / Student Tutor).
     */
    fun sendChatMessage(userMessage: String = _chatDraftInput.value) {
        val cleanMsg = userMessage.trim()
        if (cleanMsg.isBlank()) return
        if (_aiChatState.value is AiChatGenerationState.Loading ||
            _aiChatState.value is AiChatGenerationState.Streaming
        ) {
            return
        }

        _chatDraftInput.value = ""

        viewModelScope.launch {
            repository.addChatMessage(sender = "USER", messageText = cleanMsg)
            _aiChatState.value = AiChatGenerationState.Loading

            val currentSettings = settings.value
            val agentContext = learnAndBuildAgentContext(cleanMsg)
            val langHint = when (currentSettings.language) {
                AppLanguage.HINDI -> "कृपया सरल और दोस्ताना हिंदी में जवाब दें।"
                AppLanguage.HINGLISH -> "कृपया दोस्ताना Hinglish में जवाब दें।"
                AppLanguage.ENGLISH -> "Please reply in friendly, clear English."
            }

            try {
                val fullPrompt = """
                    $agentContext
                    
                    यूज़र का संदेश: $cleanMsg
                    ($langHint)
                """.trimIndent()

                val finalReply = runWithFallback(
                    primary = primaryGeneralModel,
                    fallback = fallbackGeneralModel
                ) { model ->
                    _aiChatState.value = AiChatGenerationState.Loading
                    val accumulated = StringBuilder()
                    model.generateContentStream(fullPrompt).collect { chunk ->
                        val chunkText = chunk.text
                        if (!chunkText.isNullOrEmpty()) {
                            accumulated.append(chunkText)
                            _aiChatState.value = AiChatGenerationState.Streaming(accumulated.toString())
                        }
                    }
                    accumulated.toString().trim()
                }

                if (finalReply.isNotBlank()) {
                    repository.addChatMessage(sender = "MUNNA", messageText = finalReply)
                    _aiChatState.value = AiChatGenerationState.Idle

                    if (currentSettings.spokenResponsesEnabled) {
                        val ttsSnippet = finalReply.replace("*", "").take(320)
                        ttsManager.speak(
                            text = ttsSnippet,
                            enabled = true,
                            speechRate = currentSettings.speechRate,
                            pitch = currentSettings.speechPitch
                        )
                    }
                } else {
                    val emptyErr = "AI मॉडल से कोई उत्तर प्राप्त नहीं हुआ। कृपया दोबारा प्रयास करें।"
                    repository.addChatMessage(sender = "MUNNA", messageText = emptyErr, isError = true)
                    _aiChatState.value = AiChatGenerationState.Error(emptyErr)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Chat streaming timed out after fallback attempt", e)
                val timeoutMsg = "माफ़ करना भाई, जवाब आने में ज़्यादा समय लग गया। कृपया इंटरनेट जांचकर फिर कोशिश करें।"
                repository.addChatMessage(sender = "MUNNA", messageText = timeoutMsg, isError = true)
                _aiChatState.value = AiChatGenerationState.Error(timeoutMsg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Firebase AI chat generation failed", e)
                val errMsg = "माफ़ करना भाई, अभी नेटवर्क या AI सेवा में समस्या है: ${e.localizedMessage ?: "अज्ञात त्रुटि"}"
                repository.addChatMessage(sender = "MUNNA", messageText = errMsg, isError = true)
                _aiChatState.value = AiChatGenerationState.Error(errMsg)
            }
        }
    }

    fun speakTextAloud(text: String) {
        val s = settings.value
        ttsManager.speak(
            text = text.replace("*", ""),
            enabled = true,
            speechRate = s.speechRate,
            pitch = s.speechPitch
        )
    }

    fun stopSpeaking() {
        ttsManager.stop()
    }

    fun clearCommandHistory() {
        viewModelScope.launch {
            repository.clearCommandHistory()
        }
    }

    fun deleteCommandHistoryItem(id: Long) {
        viewModelScope.launch {
            repository.deleteCommand(id)
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch {
            repository.clearChatHistory()
            seedInitialDataIfNeeded()
        }
    }

    fun toggleSystemOverlayService(enable: Boolean): Boolean {
        refreshPermissionsAndAppStatus()
        if (enable) {
            if (!Settings.canDrawOverlays(appContext)) {
                return false
            }
            val serviceIntent = Intent(appContext, FloatingMicService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(serviceIntent)
            } else {
                appContext.startService(serviceIntent)
            }
            preferences.setSystemOverlayEnabled(true)
            return true
        } else {
            val stopIntent = Intent(appContext, FloatingMicService::class.java).apply {
                action = FloatingMicService.ACTION_STOP_FLOATING_MIC
            }
            appContext.startService(stopIntent)
            preferences.setSystemOverlayEnabled(false)
            return true
        }
    }

    override fun onCleared() {
        voiceManager.destroy()
        ttsManager.shutdown()
        super.onCleared()
    }

    private enum class VoiceTargetMode {
        COMMAND_ASSISTANT,
        CHAT_INPUT
    }

    companion object {
        private const val TAG = "MunnaViewModel"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L
        private const val MAX_VOICE_HISTORY_ENTRIES = 20

        private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded"
        )
    }
}
