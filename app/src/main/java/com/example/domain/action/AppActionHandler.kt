package com.example.domain.action

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.local.AppLanguage
import com.example.data.local.UserMemoryEntity
import com.example.domain.parser.PaymentAppSecurityGuard
import com.example.domain.parser.TargetApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ActionExecutionResult(
    val isSuccess: Boolean,
    val appLaunched: Boolean = false,
    val spokenResponse: String,
    val statusSummary: String,
    val detailMessage: String
)

data class InstalledDeviceAppInfo(
    val label: String,
    val packageName: String,
    val isBlockedPaymentApp: Boolean
)

class AppActionHandler(private val context: Context) {

    private val packageManager: PackageManager = context.packageManager

    /**
     * Checks if a supported TargetApp or its corresponding Android System Action can be resolved.
     */
    fun isAppAvailable(app: TargetApp): Boolean {
        for (pkg in app.primaryPackages) {
            if (packageManager.getLaunchIntentForPackage(pkg) != null) {
                return true
            }
        }
        val fallbackIntent = buildSystemFallbackIntent(app)
        if (fallbackIntent != null && fallbackIntent.resolveActivity(packageManager) != null) {
            return true
        }
        return false
    }

    /**
     * Returns all launchable apps visible on the user's device, marking any payment/banking apps as blocked.
     */
    fun getInstalledLaunchableApps(): List<InstalledDeviceAppInfo> {
        val result = mutableListOf<InstalledDeviceAppInfo>()
        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = packageManager.queryIntentActivities(mainIntent, 0)
            val seenPackages = mutableSetOf<String>()
            for (info in resolveInfos) {
                val pkg = info.activityInfo?.packageName.orEmpty()
                if (pkg.isBlank() || pkg == context.packageName || !seenPackages.add(pkg)) continue
                val label = info.loadLabel(packageManager)?.toString()?.trim().orEmpty().ifBlank { pkg }
                val isPayment = PaymentAppSecurityGuard.isPaymentOrBankingApp(label, pkg)
                result.add(
                    InstalledDeviceAppInfo(
                        label = label,
                        packageName = pkg,
                        isBlockedPaymentApp = isPayment
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error querying installed launcher apps", e)
        }
        return result.sortedBy { it.label.lowercase() }
    }

    /**
     * Returns a clean list of installed non-payment app labels so the AI Voice Agent
     * knows every real app it can open on this device.
     */
    fun getLaunchableNonPaymentAppNames(limit: Int = 60): List<String> {
        return getInstalledLaunchableApps()
            .filter { !it.isBlockedPaymentApp }
            .map { it.label }
            .distinct()
            .take(limit)
    }

    /**
     * Strictly blocks launching any Payment, UPI, Wallet, or Banking application.
     */
    fun buildBlockedPaymentAppResult(
        blockedAppName: String,
        language: AppLanguage = AppLanguage.HINDI
    ): ActionExecutionResult {
        val spoken = when (language) {
            AppLanguage.HINDI -> "भाई, आपके पैसों की सुरक्षा के लिए मैं $blockedAppName जैसा कोई भी पेमेंट या बैंकिंग ऐप नहीं खोलता। इसे आप खुद ही खोलिए।"
            AppLanguage.HINGLISH -> "Bhai, aapke paison ki suraksha ke liye main $blockedAppName jaisa koi bhi payment ya banking app nahi kholta. Ise aap khud kholiye."
            AppLanguage.ENGLISH -> "For your financial safety, I never open payment or banking apps like $blockedAppName. Please open it yourself."
        }
        return ActionExecutionResult(
            isSuccess = false,
            appLaunched = false,
            spokenResponse = spoken,
            statusSummary = "🔒 पेमेंट ऐप लॉक ($blockedAppName सुरक्षित ब्लॉक)",
            detailMessage = spoken
        )
    }

    /**
     * Attempts to launch the requested installed Android application or system utility.
     * NEVER reports that an app opened unless startActivity() actually succeeded.
     */
    fun launchTargetApp(app: TargetApp, language: AppLanguage = AppLanguage.HINDI): ActionExecutionResult {
        for (pkg in app.primaryPackages) {
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(launchIntent)
                    return buildLaunchSuccessResult(app.displayName, language)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to start package $pkg for ${app.displayName}", e)
                }
            }
        }

        val fallbackIntent = buildSystemFallbackIntent(app)
        if (fallbackIntent != null) {
            fallbackIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(fallbackIntent)
                return buildLaunchSuccessResult(app.displayName, language)
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "System fallback intent not found for ${app.displayName}", e)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start system fallback intent for ${app.displayName}", e)
            }
        }

        return buildAppUnavailableResult(app.displayName, language)
    }

    /**
     * Attempts to launch ANY installed non-payment app by spoken name, Hindi phonetic name,
     * fuzzy match, or package name. Strictly enforces PaymentAppSecurityGuard before launching.
     */
    fun launchCustomAppByName(
        requestedAppName: String,
        language: AppLanguage = AppLanguage.HINDI
    ): ActionExecutionResult {
        val rawClean = requestedAppName.trim().lowercase()
        if (rawClean.isBlank()) {
            return buildAppUnavailableResult("App", language)
        }

        // 1. Security Check on spoken name FIRST: Never open any Payment or Banking app!
        if (PaymentAppSecurityGuard.isPaymentOrBankingApp(rawClean)) {
            return buildBlockedPaymentAppResult(requestedAppName.uppercase(), language)
        }

        // Expand Hindi/Hinglish phonetic aliases to canonical searchable queries
        val searchCandidates = buildSearchCandidates(rawClean)

        // 2. Check if any candidate matches our curated TargetApp entries
        for (candidate in searchCandidates) {
            val matchedTarget = TargetApp.entries.find { target ->
                target.displayName.lowercase() == candidate ||
                    target.aliases.any { alias -> alias == candidate || (alias.length >= 4 && candidate.contains(alias)) }
            }
            if (matchedTarget != null) {
                return launchTargetApp(matchedTarget, language)
            }
        }

        // 3. Dynamically search ALL installed launcher activities with ranked exact + fuzzy matching
        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = packageManager.queryIntentActivities(mainIntent, 0)

            var bestScore = 0
            var bestResolveInfo: android.content.pm.ResolveInfo? = null

            for (info in resolveInfos) {
                val pkg = info.activityInfo?.packageName.orEmpty()
                if (pkg.isBlank() || pkg == context.packageName) continue
                val label = info.loadLabel(packageManager)?.toString()?.trim().orEmpty()
                val labelLower = label.lowercase()
                val pkgLower = pkg.lowercase()

                for (candidate in searchCandidates) {
                    val score = scoreAppMatch(candidate, labelLower, pkgLower)
                    if (score > bestScore) {
                        bestScore = score
                        bestResolveInfo = info
                    }
                }
            }

            if (bestResolveInfo != null && bestScore >= MIN_FUZZY_MATCH_SCORE) {
                val label = bestResolveInfo.loadLabel(packageManager)?.toString()?.trim().orEmpty()
                val pkg = bestResolveInfo.activityInfo?.packageName.orEmpty()
                val activityName = bestResolveInfo.activityInfo?.name.orEmpty()

                // 4. Security Check on RESOLVED package and label!
                if (PaymentAppSecurityGuard.isPaymentOrBankingApp(label, pkg)) {
                    return buildBlockedPaymentAppResult(label.ifBlank { requestedAppName }, language)
                }

                val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
                    ?: if (pkg.isNotBlank() && activityName.isNotBlank()) {
                        Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_LAUNCHER)
                            component = ComponentName(pkg, activityName)
                        }
                    } else null

                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                    return buildLaunchSuccessResult(label.ifBlank { requestedAppName }, language)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error searching custom app '$requestedAppName'", e)
        }

        return buildAppUnavailableResult(requestedAppName.replaceFirstChar { it.uppercase() }, language)
    }

    private fun buildSearchCandidates(rawQuery: String): List<String> {
        val candidates = linkedSetOf<String>()
        val normalized = rawQuery
            .replace(Regex("[।.,!?\"'`]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (normalized.isNotBlank()) {
            candidates.add(normalized)
        }

        // Map popular Hindi/Hinglish app names to their English Android launcher names
        for ((canonical, aliases) in EXTRA_PHONETIC_APP_ALIASES) {
            if (aliases.any { alias ->
                    normalized == alias ||
                        normalized.contains(alias) && alias.length >= 4
                }
            ) {
                candidates.add(canonical)
            }
        }
        return candidates.toList()
    }

    private fun scoreAppMatch(query: String, labelLower: String, pkgLower: String): Int {
        if (query.isBlank() || labelLower.isBlank()) return 0

        val compactQuery = query.replace(" ", "")
        val compactLabel = labelLower.replace(" ", "")

        if (labelLower == query || compactLabel == compactQuery) return 100
        if (labelLower.startsWith(query) || compactLabel.startsWith(compactQuery)) return 90

        val labelWords = labelLower.split(Regex("[\\s\\-_]+")).filter { it.isNotBlank() }
        val queryWords = query.split(Regex("[\\s\\-_]+")).filter { it.isNotBlank() }

        if (labelWords.any { it == query } || queryWords.any { it == labelLower }) return 86
        if (query.length >= 3 && labelLower.contains(query)) return 80
        if (labelLower.length >= 3 && query.contains(labelLower)) return 76
        if (compactQuery.length >= 4 && pkgLower.contains(compactQuery)) return 72

        // Fuzzy edit distance match for Indian speech-to-text typos (e.g., "filipkart" -> "flipkart")
        if (compactQuery.length >= 4 && compactLabel.length >= 4) {
            val distance = levenshteinDistance(compactQuery, compactLabel)
            val maxAllowed = when {
                compactQuery.length >= 7 -> 2
                else -> 1
            }
            if (distance <= maxAllowed) {
                return 75 - (distance * 8)
            }
        }

        // Word-level fuzzy check against multi-word app names (e.g., "Disney+ Hotstar", "Google Drive")
        if (compactQuery.length >= 4) {
            for (word in labelWords) {
                if (word.length >= 4 && levenshteinDistance(compactQuery, word) <= 1) {
                    return 68
                }
            }
        }

        return 0
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (kotlin.math.abs(m - n) > 3) return 99
        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            curr.copyInto(prev)
        }
        return prev[n]
    }

    /**
     * Places a phone call using either direct CALL_PHONE (when permission granted) or Dialer (ACTION_DIAL).
     * Can match saved contact names from Munna's learned memory!
     */
    fun placeVoiceCall(
        targetNameOrNumber: String,
        extractedDigits: String,
        savedMemories: List<UserMemoryEntity>,
        language: AppLanguage = AppLanguage.HINDI
    ): ActionExecutionResult {
        val cleanTarget = targetNameOrNumber.trim()
        var resolvedDigits = extractedDigits

        if (resolvedDigits.length < 3 && cleanTarget.isNotBlank()) {
            val matchedContact = savedMemories.firstOrNull { mem ->
                mem.contactPhone.isNotBlank() && (
                    mem.memoryKey.lowercase().contains(cleanTarget.lowercase()) ||
                        mem.memoryValue.lowercase().contains(cleanTarget.lowercase())
                    )
            }
            if (matchedContact != null) {
                resolvedDigits = matchedContact.contactPhone
            }
        }

        val hasDirectCallPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        if (resolvedDigits.length >= 3) {
            val telUri = Uri.parse("tel:$resolvedDigits")
            if (hasDirectCallPermission) {
                try {
                    val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(callIntent)
                    val spoken = when (language) {
                        AppLanguage.HINDI -> "ठीक है भाई, $cleanTarget पर कॉल लगा रहा हूँ।"
                        AppLanguage.HINGLISH -> "Theek hai bhai, $cleanTarget par direct call laga raha hoon."
                        AppLanguage.ENGLISH -> "Calling $cleanTarget now."
                    }
                    return ActionExecutionResult(
                        isSuccess = true,
                        appLaunched = true,
                        spokenResponse = spoken,
                        statusSummary = "📞 कॉल लगाया गया ($resolvedDigits)",
                        detailMessage = spoken
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Direct ACTION_CALL failed, falling back to ACTION_DIAL", e)
                }
            }

            return try {
                val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(dialIntent)
                val spoken = when (language) {
                    AppLanguage.HINDI -> "ठीक है भाई, $cleanTarget का नंबर डायलर में लगा दिया है।"
                    AppLanguage.HINGLISH -> "Theek hai bhai, $cleanTarget ka number dialer mein laga diya hai."
                    AppLanguage.ENGLISH -> "Opened dialer with $resolvedDigits ready to call."
                }
                ActionExecutionResult(
                    isSuccess = true,
                    appLaunched = true,
                    spokenResponse = spoken,
                    statusSummary = "📞 डायलर खोला गया ($resolvedDigits)",
                    detailMessage = spoken
                )
            } catch (e: Exception) {
                ActionExecutionResult(
                    isSuccess = false,
                    spokenResponse = "माफ़ करना भाई, इस फ़ोन पर कॉल डायलर नहीं मिला।",
                    statusSummary = "कॉल सुविधा अनुपलब्ध",
                    detailMessage = "इस डिवाइस पर फ़ोन डायलर नहीं मिला।"
                )
            }
        } else {
            return try {
                val dialIntent = Intent(Intent.ACTION_DIAL).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(dialIntent)
                val spoken = "भाई, डायलर खोल दिया है। अगली बार बस बोल देना कि '$cleanTarget का नंबर ये है', फिर मैं नाम लेते ही कॉल लगा दूँगा।"
                ActionExecutionResult(
                    isSuccess = true,
                    appLaunched = true,
                    spokenResponse = spoken,
                    statusSummary = "📞 डायलर खोला गया",
                    detailMessage = spoken
                )
            } catch (e: Exception) {
                ActionExecutionResult(
                    isSuccess = false,
                    spokenResponse = "भाई, कॉल करने के लिए कृपया फ़ोन नंबर बोलें।",
                    statusSummary = "नंबर आवश्यक है",
                    detailMessage = "कृपया नंबर बोलें या संपर्क नंबर सेव करें।"
                )
            }
        }
    }

    private fun buildSystemFallbackIntent(app: TargetApp): Intent? {
        return when (app) {
            TargetApp.FILES -> Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            TargetApp.CAMERA -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            TargetApp.SETTINGS -> Intent(Settings.ACTION_SETTINGS)
            TargetApp.DIALER -> Intent(Intent.ACTION_DIAL)
            TargetApp.CALCULATOR -> Intent.makeMainSelectorActivity(
                Intent.ACTION_MAIN,
                Intent.CATEGORY_APP_CALCULATOR
            )
            TargetApp.MAPS -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))
            TargetApp.GALLERY -> Intent.makeMainSelectorActivity(
                Intent.ACTION_MAIN,
                Intent.CATEGORY_APP_GALLERY
            )
            TargetApp.CLOCK -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            TargetApp.PLAY_STORE -> Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store")
            )
            TargetApp.GMAIL -> Intent.makeMainSelectorActivity(
                Intent.ACTION_MAIN,
                Intent.CATEGORY_APP_EMAIL
            )
            else -> null
        }
    }

    private fun buildLaunchSuccessResult(appName: String, language: AppLanguage): ActionExecutionResult {
        val spoken = when (language) {
            AppLanguage.HINDI -> "जी भाई, $appName खोल रहा हूँ।"
            AppLanguage.HINGLISH -> "Haan bhai, $appName khol raha hoon."
            AppLanguage.ENGLISH -> "Sure, opening $appName right now."
        }
        return ActionExecutionResult(
            isSuccess = true,
            appLaunched = true,
            spokenResponse = spoken,
            statusSummary = "$appName खोला गया (Opened)",
            detailMessage = spoken
        )
    }

    private fun buildAppUnavailableResult(appName: String, language: AppLanguage): ActionExecutionResult {
        val spoken = when (language) {
            AppLanguage.HINDI -> "अरे भाई, आपके फ़ोन में $appName ऐप इंस्टॉल नहीं मिला।"
            AppLanguage.HINGLISH -> "Are bhai, aapke phone mein $appName app installed nahi mila."
            AppLanguage.ENGLISH -> "Sorry, I couldn't find $appName installed on your phone."
        }
        return ActionExecutionResult(
            isSuccess = false,
            appLaunched = false,
            spokenResponse = spoken,
            statusSummary = "$appName फ़ोन में उपलब्ध नहीं है",
            detailMessage = spoken
        )
    }

    fun getCurrentTimeResponse(language: AppLanguage = AppLanguage.HINDI): ActionExecutionResult {
        val now = Date()
        val timeFormatter = SimpleDateFormat("hh:mm a", Locale.forLanguageTag("hi-IN"))
        val formattedTime = timeFormatter.format(now)

        val spoken = when (language) {
            AppLanguage.HINDI -> "भाई, अभी $formattedTime बज रहे हैं।"
            AppLanguage.HINGLISH -> "Bhai, abhi $formattedTime baj rahe hain."
            AppLanguage.ENGLISH -> "Right now, it is $formattedTime."
        }
        return ActionExecutionResult(
            isSuccess = true,
            spokenResponse = spoken,
            statusSummary = "समय: $formattedTime",
            detailMessage = spoken
        )
    }

    fun getCurrentDateResponse(language: AppLanguage = AppLanguage.HINDI): ActionExecutionResult {
        val now = Date()
        val dateFormatter = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.forLanguageTag("hi-IN"))
        val formattedDate = dateFormatter.format(now)

        val spoken = when (language) {
            AppLanguage.HINDI -> "भाई, आज $formattedDate है।"
            AppLanguage.HINGLISH -> "Bhai, aaj $formattedDate hai."
            AppLanguage.ENGLISH -> "Today is $formattedDate."
        }
        return ActionExecutionResult(
            isSuccess = true,
            spokenResponse = spoken,
            statusSummary = "तारीख: $formattedDate",
            detailMessage = spoken
        )
    }

    fun getGreetingResponse(language: AppLanguage = AppLanguage.HINDI): ActionExecutionResult {
        val spoken = when (language) {
            AppLanguage.HINDI -> "हाँ भाई, बोलो! मैं मुन्ना सुन रहा हूँ, क्या करना है?"
            AppLanguage.HINGLISH -> "Haan bhai, bolo! Main Munna sun raha hoon, kya karna hai?"
            AppLanguage.ENGLISH -> "Hey! I'm Munna, listening to you. What would you like to do?"
        }
        return ActionExecutionResult(
            isSuccess = true,
            spokenResponse = spoken,
            statusSummary = "मुन्ना तैयार है",
            detailMessage = spoken
        )
    }

    companion object {
        private const val TAG = "AppActionHandler"
        private const val MIN_FUZZY_MATCH_SCORE = 64

        /**
         * Popular Hindi/Hinglish/spoken aliases mapped to canonical Android launcher app names
         * so voice commands can open practically ANY installed non-payment app effortlessly.
         */
        private val EXTRA_PHONETIC_APP_ALIASES: Map<String, List<String>> = mapOf(
            "spotify" to listOf("spotify", "spotifi", "स्पॉटिफाई", "स्पॉटिफ़ाई", "स्पोटिफाई"),
            "jiosaavn" to listOf("jiosaavn", "jio saavn", "saavn", "जियोसावन", "सावन"),
            "wynk" to listOf("wynk", "wynk music", "विंक", "विंक म्यूजिक"),
            "youtube music" to listOf("youtube music", "yt music", "यूट्यूब म्यूजिक"),
            "amazon" to listOf("amazon", "amezon", "अमेज़न", "अमेजन", "ऐमज़ॉन"),
            "flipkart" to listOf("flipkart", "filipkart", "फ्लिपकार्ट", "फ़्लिपकार्ट"),
            "meesho" to listOf("meesho", "misho", "मीशो", "मिशो"),
            "myntra" to listOf("myntra", "mintra", "मिंत्रा", "मंत्रा"),
            "zomato" to listOf("zomato", "zomaito", "ज़ोमैटो", "जोमैटो"),
            "swiggy" to listOf("swiggy", "swigi", "स्विगी", "स्विग्गी"),
            "blinkit" to listOf("blinkit", "ब्लिंकिट"),
            "zepto" to listOf("zepto", "ज़ेप्टो", "जेप्टो"),
            "netflix" to listOf("netflix", "नेटफ्लिक्स", "नेटफ़्लिक्स"),
            "hotstar" to listOf("hotstar", "jiohotstar", "disney hotstar", "हॉटस्टार", "जियोहॉटस्टार"),
            "jiocinema" to listOf("jiocinema", "jio cinema", "जियोसिनेमा", "जियो सिनेमा"),
            "prime video" to listOf("prime video", "amazon prime", "प्राइम वीडियो"),
            "sonyliv" to listOf("sonyliv", "sony liv", "सोनीलिव", "सोनी लिव"),
            "mx player" to listOf("mx player", "एमएक्स प्लेयर"),
            "facebook" to listOf("facebook", "fb", "फ़ेसबुक", "फेसबुक"),
            "snapchat" to listOf("snapchat", "snap", "स्नैपचैट"),
            "x" to listOf("twitter", "ट्विटर", "एक्स"),
            "linkedin" to listOf("linkedin", "लिंक्डइन"),
            "truecaller" to listOf("truecaller", "true caller", "ट्रूकॉलर", "ट्रू कॉलर"),
            "messages" to listOf("messages", "sms", "message", "मैसेज", "मैसेजेस", "एसएमएस"),
            "contacts" to listOf("contacts", "contact", "कॉन्टैक्ट", "कॉन्टैक्ट्स", "संपर्क"),
            "calendar" to listOf("calendar", "calender", "कैलेंडर"),
            "notes" to listOf("notes", "keep", "google keep", "नोट्स", "नोट"),
            "drive" to listOf("drive", "google drive", "ड्राइव", "गूगल ड्राइव"),
            "docs" to listOf("docs", "google docs", "डॉक्स"),
            "meet" to listOf("meet", "google meet", "मीट", "गूगल मीट"),
            "zoom" to listOf("zoom", "ज़ूम", "जूम"),
            "ola" to listOf("ola", "ओला"),
            "uber" to listOf("uber", "उबर", "ऊबर"),
            "rapido" to listOf("rapido", "रैपिडो"),
            "irctc" to listOf("irctc", "रेलवे", "ट्रेन ऐप"),
            "canva" to listOf("canva", "कैनवा"),
            "digilocker" to listOf("digilocker", "digi locker", "डिजिलॉकर"),
            "physics wallah" to listOf("physics wallah", "pw", "फिजिक्स वाला"),
            "duolingo" to listOf("duolingo", "डुओलिंगो"),
            "chatgpt" to listOf("chatgpt", "chat gpt", "चैटजीपीटी")
        )
    }
}
