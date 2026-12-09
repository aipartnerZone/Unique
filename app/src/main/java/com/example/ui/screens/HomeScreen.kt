package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.MunnaAgentMode
import com.example.data.local.MunnaSettingsState
import com.example.domain.parser.TargetApp
import com.example.pdf.LoadedPdfDocumentState
import com.example.speech.MicStatus
import com.example.speech.TtsState
import com.example.speech.VoiceUiState
import com.example.ui.DevicePermissionsSnapshot
import com.example.ui.LastActionFeedback

import androidx.credentials.CredentialManager
import com.example.auth.attemptAutoSignIn
import com.example.auth.onGoogleSignInClicked
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext

private val DeepMidnightBg = Color(0xFF01081B)
private val NeonCyanBright = Color(0xFF00E5FF)
private val NeonElectricBlue = Color(0xFF0066FF)
private val NeonCoreBlue = Color(0xFF042268)
private val SpeechBubbleWhite = Color(0xFFF6F9FF)
private val SpeechBubbleTextDark = Color(0xFF0A1229)

/**
 * Screen 1 (Left side of reference image):
 * Deep midnight-blue background, Munna AI Fedora + Sunglasses + Glowing Headphones + Crown + "Munna AI" artwork,
 * "— Your Voice Assistant —" subtitle, "Continue with Google" white pill button, and cyan-outlined "Login" button.
 * Both buttons trigger real Google Sign-In via Jetpack Credential Manager + Firebase Authentication.
 */
@Composable
fun MunnaLoginScreen(
    onAuthSuccess: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var isLoading by remember { mutableStateOf(false) }
    var authErrorMessage by remember { mutableStateOf<String?>(null) }
    var autoSignInJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // Attempt silent Google auto-sign-in on startup if previously authorized
    LaunchedEffect(Unit) {
        autoSignInJob = attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = onAuthSuccess,
            onUnauthenticated = { /* Stay on Login screen for interactive Google Sign-In */ },
            scope = scope
        )
    }

    val triggerInteractiveGoogleSignIn: () -> Unit = {
        if (!isLoading) {
            autoSignInJob?.cancel()
            autoSignInJob = null
            isLoading = true
            authErrorMessage = null
            onGoogleSignInClicked(
                context = context,
                credentialManager = credentialManager,
                onAuthSuccess = {
                    isLoading = false
                    authErrorMessage = null
                    onAuthSuccess()
                },
                onAuthError = { message ->
                    isLoading = false
                    authErrorMessage = message
                },
                scope = scope,
                onAuthCancelled = {
                    isLoading = false
                }
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DeepMidnightBg)
            .testTag("munna_login_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 500.dp)
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Hero Artwork: Crown + Munna Fedora Character + "Munna AI" brush logo
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.munna_login_hero),
                    contentDescription = "Munna AI Voice Assistant Hero",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("munna_login_hero_image")
                )
            }

            // Bottom Section: Subtitle + Error Banner (if any) + Continue with Google + Login buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // "— Your Voice Assistant —"
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 18.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(1.5.dp)
                            .background(Color.White.copy(alpha = 0.78f))
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Your Voice Assistant",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontStyle = FontStyle.Italic,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.4.sp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(1.5.dp)
                            .background(Color.White.copy(alpha = 0.78f))
                    )
                }

                if (!authErrorMessage.isNullOrBlank()) {
                    Surface(
                        color = Color(0xFF3B1020),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color(0xFFFF6B8A).copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp)
                            .testTag("auth_error_banner")
                    ) {
                        Text(
                            text = authErrorMessage.orEmpty(),
                            color = Color(0xFFFFD6DF),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }

                // White Pill Button: "Continue with Google" (Real Credential Manager Google Sign-In)
                Button(
                    onClick = triggerInteractiveGoogleSignIn,
                    enabled = !isLoading,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFF3F6FC),
                        contentColor = Color(0xFF111827),
                        disabledContainerColor = Color(0xFFD6DEEE),
                        disabledContentColor = Color(0xFF475569)
                    ),
                    contentPadding = PaddingValues(vertical = 15.dp, horizontal = 20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .shadow(12.dp, RoundedCornerShape(50))
                        .testTag("google_login_button")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            color = NeonElectricBlue,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Signing in...",
                            color = Color(0xFF111827),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            GoogleGLogoIcon(modifier = Modifier.size(24.dp))
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "Continue with Google",
                                color = Color(0xFF111827),
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Dark Cyan-Bordered Pill Button: "Login" (Triggers real Google account chooser)
                OutlinedButton(
                    onClick = triggerInteractiveGoogleSignIn,
                    enabled = !isLoading,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(
                        width = 2.dp,
                        brush = Brush.horizontalGradient(
                            colors = listOf(NeonCyanBright, NeonElectricBlue, NeonCyanBright)
                        )
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color(0xFF030D26),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .testTag("login_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Person,
                            contentDescription = "Login",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Login",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Screen 2 (Right side of reference image):
 * Pure Voice Assistant UI matching the uploaded image 100%:
 * - Top-left sleek Logout pill button (so user can logout anytime)
 * - Top-right comic white speech bubble: "Bolo, main sun raha hoon..." (updates live with Munna's voice reply)
 * - Center Munna AI Fedora + Sunglasses + Finger-on-lips listening pose illustration
 * - Bottom glowing neon-blue circular microphone button flanked by 5 vertical sound-wave bars on each side
 * - "Tap to Speak" italic label with cyan brush underline
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    voiceState: VoiceUiState,
    ttsState: TtsState,
    settings: MunnaSettingsState,
    permissions: DevicePermissionsSnapshot,
    lastFeedback: LastActionFeedback?,
    recentCommands: List<Any> = emptyList(),
    loadedPdf: LoadedPdfDocumentState = LoadedPdfDocumentState(),
    showPdfReaderSheet: Boolean = false,
    onClosePdfReaderSheet: () -> Unit = {},
    onPickNewPdfFile: () -> Unit = {},
    onSelectPdfPage: (Int) -> Unit = {},
    onAnalyzePdfWithAi: (String) -> Unit = {},
    authenticatedUserName: String = "",
    isSigningOut: Boolean = false,
    onLogoutClick: () -> Unit = {},
    onMicClick: () -> Unit,
    onCancelListening: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onStartOverlayService: () -> Unit = {},
    onExecuteTextCommand: (String) -> Unit = {},
    onShortcutClick: (TargetApp) -> Unit = {},
    onSpeakResponse: (String) -> Unit = {},
    onStopSpeaking: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onNavigateToChat: () -> Unit = {},
    onNavigateToAgentStudy: () -> Unit = {}
) {
    val isListening = voiceState.status == MicStatus.LISTENING
    val isProcessing = voiceState.status == MicStatus.PROCESSING
    val isGeneratingVoice = ttsState.isGeneratingVoice
    val isSpeaking = ttsState.isSpeaking

    // Determine text inside the white speech bubble
    val speechBubbleText = when {
        isListening && voiceState.partialTranscript.isNotBlank() -> voiceState.partialTranscript
        isListening -> "Bolo, main sun raha hoon..."
        isProcessing -> "Samajh raha hoon bhai..."
        voiceState.status == MicStatus.ERROR && !voiceState.errorMessage.isNullOrBlank() ->
            voiceState.errorMessage
        lastFeedback != null && lastFeedback.responseText.isNotBlank() ->
            lastFeedback.responseText
        else -> "Bolo, main sun raha hoon..."
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DeepMidnightBg)
            .testTag("munna_voice_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 500.dp)
                .align(Alignment.Center)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Bar: Discreet Logout Button on Left + Active Mode Indicator
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Active Agent Mode / User Pill
                Surface(
                    color = Color(0xFF07163B).copy(alpha = 0.85f),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, NeonCyanBright.copy(alpha = 0.35f))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = when (settings.agentMode) {
                                MunnaAgentMode.SMART_AGENT -> "🤖"
                                MunnaAgentMode.DISCUSSION_PARTNER -> "🗣️"
                                MunnaAgentMode.STUDENT_TUTOR -> "🎓"
                            },
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = authenticatedUserName.ifBlank { settings.loggedInUserName.ifBlank { "Munna AI" } },
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Real Firebase Auth + Credential Manager Logout Button
                Surface(
                    color = Color(0xFF07163B).copy(alpha = 0.9f),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, NeonCyanBright.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = !isSigningOut) { onLogoutClick() }
                        .testTag("logout_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        if (isSigningOut) {
                            CircularProgressIndicator(
                                color = NeonCyanBright,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Logout,
                                contentDescription = "Logout",
                                tint = NeonCyanBright,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isSigningOut) "Logging out..." else "Logout",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Center Area: Munna Listening Hero Illustration + Top-Right Speech Bubble Overlay
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                // Munna AI Listening Pose Illustration (Fedora + Sunglasses + Finger on lips)
                Image(
                    painter = painterResource(id = R.drawable.munna_voice_hero),
                    contentDescription = "Munna AI Listening Character",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 36.dp)
                        .testTag("munna_voice_hero_image")
                )

                // Top-Right White Comic Speech Bubble ("Bolo, main sun raha hoon...")
                Column(
                    horizontalAlignment = Alignment.End,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 2.dp, end = 4.dp)
                        .widthIn(min = 190.dp, max = 275.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .shadow(16.dp, RoundedCornerShape(36.dp))
                            .clip(RoundedCornerShape(36.dp))
                            .background(SpeechBubbleWhite)
                            .clickable {
                                if (isSpeaking) {
                                    onStopSpeaking()
                                } else {
                                    onSpeakResponse(speechBubbleText)
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                            .testTag("speech_bubble_card")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = speechBubbleText,
                                color = SpeechBubbleTextDark,
                                fontSize = if (speechBubbleText.length > 55) 13.sp else 16.sp,
                                fontStyle = FontStyle.Italic,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 20.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            // Blue curved brush underline inside the speech bubble
                            Canvas(
                                modifier = Modifier
                                    .width(120.dp)
                                    .height(6.dp)
                            ) {
                                val path = Path().apply {
                                    moveTo(0f, size.height)
                                    quadraticTo(
                                        size.width * 0.5f,
                                        -2f,
                                        size.width,
                                        size.height * 0.7f
                                    )
                                }
                                drawPath(
                                    path = path,
                                    color = NeonElectricBlue,
                                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                        }
                    }

                    // Speech Bubble Pointer Tail + 3 Cyan Sound Rays (matching right image)
                    Canvas(
                        modifier = Modifier
                            .width(120.dp)
                            .height(34.dp)
                            .offset(x = (-22).dp, y = (-3).dp)
                    ) {
                        // White pointer triangle pointing down-left toward Munna's head
                        val tailPath = Path().apply {
                            moveTo(size.width * 0.28f, 0f)
                            lineTo(size.width * 0.44f, 0f)
                            lineTo(size.width * 0.14f, size.height * 0.68f)
                            close()
                        }
                        drawPath(path = tailPath, color = SpeechBubbleWhite)

                        // 3 Cyan Rays below-right of speech bubble
                        val rayColor = NeonCyanBright
                        drawLine(
                            color = rayColor,
                            start = Offset(size.width * 0.60f, size.height * 0.55f),
                            end = Offset(size.width * 0.66f, size.height * 0.22f),
                            strokeWidth = 4.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = rayColor,
                            start = Offset(size.width * 0.72f, size.height * 0.72f),
                            end = Offset(size.width * 0.85f, size.height * 0.42f),
                            strokeWidth = 4.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = rayColor,
                            start = Offset(size.width * 0.78f, size.height * 0.92f),
                            end = Offset(size.width * 0.95f, size.height * 0.80f),
                            strokeWidth = 4.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }

            // Bottom Voice Control Section:
            // 5 Left Sound Bars + Glowing Neon Circular Mic Button + 5 Right Sound Bars + "Tap to Speak"
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
            ) {
                GlowingNeonMicWithWaveBars(
                    isActive = isListening || isSpeaking || isProcessing || isGeneratingVoice,
                    isListening = isListening,
                    rmsDb = voiceState.rmsDb,
                    onMicClick = {
                        if (!permissions.hasRecordAudioPermission) {
                            onRequestMicPermission()
                        } else if (isListening) {
                            onCancelListening()
                        } else {
                            onMicClick()
                        }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // "Tap to Speak" italic brush text + curved cyan underline
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clickable {
                            if (!permissions.hasRecordAudioPermission) {
                                onRequestMicPermission()
                            } else if (isListening) {
                                onCancelListening()
                            } else {
                                onMicClick()
                            }
                        }
                        .testTag("tap_to_speak_label")
                ) {
                    Text(
                        text = when {
                            isListening -> "Bolo, sun raha hoon..."
                            isProcessing -> "Soch raha hoon..."
                            isGeneratingVoice -> "Awaaz taiyar hai..."
                            isSpeaking -> "Bol raha hoon..."
                            else -> "Tap to Speak"
                        },
                        color = Color.White,
                        fontSize = 24.sp,
                        fontStyle = FontStyle.Italic,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.SansSerif,
                        letterSpacing = 0.5.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Canvas(
                        modifier = Modifier
                            .width(155.dp)
                            .height(10.dp)
                    ) {
                        val underlinePath = Path().apply {
                            moveTo(0f, size.height * 0.85f)
                            quadraticTo(
                                size.width * 0.52f,
                                -3f,
                                size.width,
                                size.height * 0.55f
                            )
                        }
                        drawPath(
                            path = underlinePath,
                            brush = Brush.horizontalGradient(
                                colors = listOf(NeonElectricBlue, NeonCyanBright, NeonElectricBlue)
                            ),
                            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }
            }
        }

        // Voice-triggered PDF Reader Modal Sheet (only opens when user says "PDF padho" / "PDF kholo")
        if (showPdfReaderSheet) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onClosePdfReaderSheet,
                sheetState = sheetState,
                containerColor = Color(0xFF061230),
                contentColor = Color.White
            ) {
                VoicePdfReaderSheetContent(
                    loadedPdf = loadedPdf,
                    isSpeaking = isSpeaking,
                    onPickNewPdfFile = onPickNewPdfFile,
                    onSelectPdfPage = onSelectPdfPage,
                    onAnalyzePdfWithAi = onAnalyzePdfWithAi,
                    onSpeakText = onSpeakResponse,
                    onStopSpeaking = onStopSpeaking,
                    onClose = onClosePdfReaderSheet
                )
            }
        }
    }
}

/**
 * Draws the exact glowing neon-blue circular microphone button flanked by 5 vertical
 * sound-wave bars on the left and 5 vertical sound-wave bars on the right, matching the reference image.
 */
@Composable
private fun GlowingNeonMicWithWaveBars(
    isActive: Boolean,
    isListening: Boolean,
    rmsDb: Float,
    onMicClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "neon_mic_wave")

    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isActive) 1.09f else 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isActive) 650 else 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "mic_pulse"
    )

    val waveAnim by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isActive) 420 else 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "wave_bars"
    )

    // Normalize Android SpeechRecognizer rmsDb (typically -2f..10f) into 0.35f..1.0f for reactive live voice bars
    val liveVoiceFactor = if (isListening) {
        val normalizedRms = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
        (0.35f + normalizedRms * 0.65f).coerceIn(0.35f, 1f)
    } else if (isActive) {
        waveAnim
    } else {
        0.78f
    }

    // Relative heights of the 5 vertical bars on each side (matching reference artwork)
    val leftBarBaseHeights = listOf(0.28f, 0.58f, 0.42f, 0.95f, 0.55f)
    val rightBarBaseHeights = listOf(0.55f, 0.95f, 0.42f, 0.58f, 0.28f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth()
    ) {
        // Left 5 glowing vertical sound-wave bars
        NeonSoundWaveBars(
            baseHeights = leftBarBaseHeights,
            animFactor = liveVoiceFactor
        )

        Spacer(modifier = Modifier.width(14.dp))

        // Center Glowing Neon-Blue Circular Microphone Button
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(164.dp)
                .scale(pulseScale)
                .clip(CircleShape)
                .clickable(onClick = onMicClick)
                .testTag("main_mic_button")
        ) {
            // Outer multi-layer neon glow canvas
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxRadius = size.minDimension / 2f

                // Soft outer ambient cyan/blue halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            NeonCyanBright.copy(alpha = 0.55f),
                            NeonElectricBlue.copy(alpha = 0.32f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = maxRadius
                    ),
                    radius = maxRadius,
                    center = center
                )

                // Deep royal-blue inner sphere
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF0A389E),
                            NeonCoreBlue,
                            Color(0xFF021038)
                        ),
                        center = center,
                        radius = maxRadius * 0.78f
                    ),
                    radius = maxRadius * 0.78f,
                    center = center
                )

                // Outer electric blue glow stroke
                drawCircle(
                    color = NeonElectricBlue.copy(alpha = 0.85f),
                    radius = maxRadius * 0.81f,
                    center = center,
                    style = Stroke(width = 7.dp.toPx())
                )

                // Bright white-cyan neon ring (exact match to reference image)
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.White,
                            NeonCyanBright,
                            Color.White,
                            NeonCyanBright,
                            Color.White
                        )
                    ),
                    radius = maxRadius * 0.78f,
                    center = center,
                    style = Stroke(width = 3.8.dp.toPx())
                )
            }

            // Crisp White Microphone Icon in Center
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = if (isListening) "Listening" else "Tap to Speak",
                tint = Color.White,
                modifier = Modifier.size(68.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        // Right 5 glowing vertical sound-wave bars
        NeonSoundWaveBars(
            baseHeights = rightBarBaseHeights,
            animFactor = liveVoiceFactor
        )
    }
}

@Composable
private fun NeonSoundWaveBars(
    baseHeights: List<Float>,
    animFactor: Float
) {
    Canvas(
        modifier = Modifier
            .width(68.dp)
            .height(78.dp)
    ) {
        val barCount = baseHeights.size
        val barWidth = 6.dp.toPx()
        val totalBarsWidth = barCount * barWidth
        val gap = (size.width - totalBarsWidth) / (barCount - 1).coerceAtLeast(1)

        baseHeights.forEachIndexed { index, baseRatio ->
            val dynamicRatio = if (index % 2 == 0) {
                (baseRatio * (0.65f + 0.35f * animFactor)).coerceIn(0.2f, 1.0f)
            } else {
                (baseRatio * (1.15f - 0.35f * animFactor)).coerceIn(0.2f, 1.0f)
            }
            val barHeight = size.height * dynamicRatio
            val left = index * (barWidth + gap)
            val top = (size.height - barHeight) / 2f

            // Outer cyan glow
            drawRoundRect(
                color = NeonElectricBlue.copy(alpha = 0.55f),
                topLeft = Offset(left - 2.dp.toPx(), top - 2.dp.toPx()),
                size = Size(barWidth + 4.dp.toPx(), barHeight + 4.dp.toPx()),
                cornerRadius = CornerRadius(barWidth, barWidth)
            )

            // Inner bright neon cyan bar
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(NeonCyanBright, Color(0xFF40C4FF), NeonElectricBlue)
                ),
                topLeft = Offset(left, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/**
 * Draws the 4-color Google "G" icon on the "Continue with Google" button.
 */
@Composable
private fun GoogleGLogoIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.22f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)

        // Red top arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
        )
        // Yellow left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 45f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
        )
        // Blue right arc + crossbar
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -15f,
            sweepAngle = 60f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
        )
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.52f, size.height * 0.5f),
            end = Offset(size.width * 0.92f, size.height * 0.5f),
            strokeWidth = strokeWidth
        )
    }
}

@Composable
private fun VoicePdfReaderSheetContent(
    loadedPdf: LoadedPdfDocumentState,
    isSpeaking: Boolean,
    onPickNewPdfFile: () -> Unit,
    onSelectPdfPage: (Int) -> Unit,
    onAnalyzePdfWithAi: (String) -> Unit,
    onSpeakText: (String) -> Unit,
    onStopSpeaking: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.PictureAsPdf,
                    contentDescription = "PDF Reader",
                    tint = NeonCyanBright
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = loadedPdf.fileName.ifBlank { "Munna PDF Reader" },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close",
                    tint = Color.White
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onPickNewPdfFile,
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonCyanBright,
                    contentColor = DeepMidnightBg
                ),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("PDF चुनें", fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = {
                    if (isSpeaking) onStopSpeaking() else onSpeakText(loadedPdf.extractedOrAnalyzedText)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonElectricBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isSpeaking) "रोकें" else "पढ़कर सुनाओ", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        loadedPdf.currentPageBitmap?.let { bmp ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
            ) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "PDF Page",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (loadedPdf.totalPages > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onSelectPdfPage(loadedPdf.currentPageIndex - 1) },
                    enabled = loadedPdf.currentPageIndex > 0
                ) {
                    Text("◀ पिछला पेज", color = Color.White)
                }
                Text(
                    text = "पेज ${loadedPdf.currentPageIndex + 1} / ${loadedPdf.totalPages}",
                    color = NeonCyanBright,
                    fontWeight = FontWeight.Bold
                )
                OutlinedButton(
                    onClick = { onSelectPdfPage(loadedPdf.currentPageIndex + 1) },
                    enabled = loadedPdf.currentPageIndex < loadedPdf.totalPages - 1
                ) {
                    Text("अगला पेज ▶", color = Color.White)
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (loadedPdf.isAnalyzingWithAi) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                CircularProgressIndicator(
                    color = NeonCyanBright,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text("मुन्ना PDF पढ़ और समझ रहा है...", color = NeonCyanBright)
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0A1D4A)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, NeonCyanBright.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
        ) {
            Text(
                text = loadedPdf.extractedOrAnalyzedText.ifBlank {
                    "कोई भी PDF फ़ाइल चुनें या बोलें 'PDF पढ़ो' — मुन्ना उसे हिंदी में पढ़कर सुनाएगा और समझाएगा।"
                },
                color = Color.White,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                modifier = Modifier.padding(16.dp)
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}
