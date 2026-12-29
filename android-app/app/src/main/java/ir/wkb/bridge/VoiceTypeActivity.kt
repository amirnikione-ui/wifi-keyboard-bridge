package ir.wkb.bridge

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import ir.wkb.bridge.core.VoiceInput
import ir.wkb.bridge.ui.EnStrings
import ir.wkb.bridge.ui.FaStrings
import ir.wkb.bridge.ui.Lang
import ir.wkb.bridge.ui.LocalStrings
import ir.wkb.bridge.ui.VoiceTypeScreen
import ir.wkb.bridge.ui.theme.WkbTheme
import kotlinx.coroutines.delay

/**
 * The launcher shortcut «تایپ صوتی آفلاین»: record the microphone, transcribe
 * on the phone with tinyasr, then type the text into whatever field is focused
 * in the app you came from (via the accessibility service).
 */
class VoiceTypeActivity : ComponentActivity() {
    private lateinit var voice: VoiceInput
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as WkbApplication
        voice = VoiceInput(applicationContext, null, app.asr)
        val prefs = getSharedPreferences("wkb_settings", Context.MODE_PRIVATE)
        val lang = if (prefs.getString("lang", "fa") == "en") Lang.EN else Lang.FA
        setContent {
            val strings = if (lang == Lang.EN) EnStrings else FaStrings
            WkbTheme(darkTheme = androidx.compose.foundation.isSystemInDarkTheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalStrings provides strings,
                    ) {
                        VoiceTypeContent()
                    }
                }
            }
        }
    }

    @Composable
    private fun VoiceTypeContent() {
        val context = LocalContext.current
        val strings = LocalStrings.current
        val active by voice.active.collectAsState()
        val result by voice.result.collectAsState()
        var transcribing by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        var started by remember { mutableStateOf(false) }

        fun startRecording() {
            message = ""
            if (!voice.start()) message = strings.voiceTypeEmpty
        }

        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startRecording() else message = strings.voiceTypeEmpty
        }

        LaunchedEffect(Unit) {
            if (!voice.offline) {
                // Warm up the bundled model the first time the shortcut is used.
                with(kotlinx.coroutines.Dispatchers.IO) { (application as WkbApplication).asr.load() }
            }
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) startRecording() else permission.launch(Manifest.permission.RECORD_AUDIO)
            started = true
        }

        // Auto-stop so a forgotten recording cannot run forever.
        LaunchedEffect(active) {
            if (active) {
                delay(25_000)
                if (voice.active.value) {
                    transcribing = true
                    voice.stop()
                }
            }
        }

        LaunchedEffect(result) {
            val transcript = result ?: return@LaunchedEffect
            transcribing = false
            if (transcript.text.isEmpty()) {
                message = if (transcript.error == "empty") strings.voiceTypeEmpty else strings.voiceFailed
                return@LaunchedEffect
            }
            deliver(transcript.text)
        }

        VoiceTypeScreen(
            active = active,
            transcribing = transcribing,
            message = message,
            transcript = result?.text.orEmpty(),
            onToggle = {
                if (active) {
                    transcribing = true
                    voice.stop()
                } else if (started) {
                    startRecording()
                }
            },
            onCancel = {
                if (active) voice.stop()
                finish()
            },
        )
    }

    /** Copies the text, closes the sheet and pastes into the app behind it. */
    private fun deliver(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("wkb-voice", text))
        handler.postDelayed({ finish() }, 120)
        handler.postDelayed({
            if (!TouchService.insertText(text)) {
                android.widget.Toast.makeText(applicationContext, R.string.voice_type_copied, android.widget.Toast.LENGTH_LONG).show()
            }
        }, 760)
    }
}
