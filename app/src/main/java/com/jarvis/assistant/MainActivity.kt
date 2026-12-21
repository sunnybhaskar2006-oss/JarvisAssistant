package com.jarvis.assistant

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.ai.AiClient
import com.jarvis.assistant.automation.DeviceController
import com.jarvis.assistant.automation.JarvisAccessibilityService
import com.jarvis.assistant.security.SecureStorage
import kotlinx.coroutines.launch
import java.util.*

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private lateinit var tts: TextToSpeech
    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var controller: DeviceController
    private lateinit var storage: SecureStorage
    private val aiClient = AiClient()

    private var isAuthorized by mutableStateOf(false)
    private var showSettings by mutableStateOf(false)
    private var statusText by mutableStateOf("LOCKED: Say or enter Secret Code")
    private var lastCommand by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Start Always-Listening Foreground Service
        try {
            val listenIntent = android.content.Intent(this, com.jarvis.assistant.voice.JarvisListeningService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                startForegroundService(listenIntent)
            } else {
                startService(listenIntent)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        controller = DeviceController(this)
        storage = SecureStorage(this)
        tts = TextToSpeech(this, this)
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
        permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color(0xFF0A0F1E)).padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (showSettings) {
                        SettingsScreen(
                            currentCode = storage.secretCode,
                            currentKey = storage.apiKey,
                            onSave = { newCode, newKey ->
                                if (newCode.isNotBlank()) storage.secretCode = newCode
                                storage.apiKey = newKey
                                showSettings = false
                                speak("Settings saved securely.")
                            },
                            onBack = { showSettings = false }
                        )
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("J.A.R.V.I.S", color = Color(0xFF00E5FF), fontSize = 32.sp)
                            Text(
                                if (isAuthorized) "STATUS: AUTHORIZED" else "STATUS: LOCKED",
                                color = if (isAuthorized) Color.Green else Color.Red,
                                fontSize = 14.sp
                            )
                            Spacer(modifier = Modifier.height(24.dp))

                            Button(
                                onClick = { startListening() },
                                shape = CircleShape,
                                modifier = Modifier.size(160.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isAuthorized) Color(0xFF00E5FF) else Color(0xFFFF5252)
                                )
                            ) {
                                Text(if (isAuthorized) "SPEAK" else "UNLOCK", color = Color.Black, fontSize = 20.sp)
                            }

                            Spacer(modifier = Modifier.height(20.dp))
                            Text(statusText, color = Color.White, fontSize = 16.sp)
                            if (lastCommand.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("You: $lastCommand", color = Color.Gray, fontSize = 13.sp)
                            }

                            Spacer(modifier = Modifier.height(24.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { controller.openAccessibilitySettings() }) {
                                    Text("Permissions", color = Color(0xFF00E5FF))
                                }
                                OutlinedButton(onClick = { showSettings = true }) {
                                    Text("Code & AI Key", color = Color(0xFF00E5FF))
                                }
                            }
                            if (isAuthorized) {
                                TextButton(onClick = {
                                    isAuthorized = false
                                    statusText = "LOCKED: Secret code required."
                                }) {
                                    Text("Lock JARVIS", color = Color.Gray)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun SettingsScreen(currentCode: String, currentKey: String, onSave: (String, String) -> Unit, onBack: () -> Unit) {
        var code by remember { mutableStateOf(currentCode) }
        var apiKey by remember { mutableStateOf(currentKey) }
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("JARVIS Security & AI", color = Color(0xFF00E5FF), fontSize = 22.sp)
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Secret Code (Voice Unlock)") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("Gemini API Key (Encrypted)") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { onSave(code, apiKey) }) { Text("Save") }
                OutlinedButton(onClick = onBack) { Text("Cancel") }
            }
        }
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        }
        statusText = "Listening..."
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                lastCommand = text
                processCommand(text.lowercase())
            }
            override fun onReadyForSpeech(p0: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(p0: Float) {}
            override fun onBufferReceived(p0: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(p0: Int) { statusText = "Didn't catch that. Try again." }
            override fun onPartialResults(p0: Bundle?) {}
            override fun onEvent(p0: Int, p1: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }

    private fun processCommand(cmd: String) {
        if (!isAuthorized) {
            if (cmd.contains(storage.secretCode)) {
                isAuthorized = true
                speak("Secret code verified. Welcome back, sir.")
            } else {
                speak("Access denied. Invalid secret code.")
            }
            return
        }

        val access = JarvisAccessibilityService.instance
        val localReply: String? = when {
            "lock jarvis" in cmd -> { isAuthorized = false; "JARVIS locked." }
            "instagram" in cmd -> controller.openApp("com.instagram.android")
            "whatsapp" in cmd -> controller.openApp("com.whatsapp")
            "spotify" in cmd -> controller.openApp("com.spotify.music")
            "chrome" in cmd -> controller.openApp("com.android.chrome")
            "camera" in cmd -> controller.openCamera()
            "dialer" in cmd || "call" in cmd -> controller.openDialer()
            "gallery" in cmd || "photos" in cmd -> controller.openGallery()
            "youtube" in cmd || "play " in cmd -> controller.playOnYouTube(cmd.replace("play", "").replace("on youtube", "").trim())
            "search " in cmd -> controller.searchWeb(cmd.substringAfter("search ").trim())
            "timer" in cmd -> controller.setTimer(60)
            "alarm" in cmd -> controller.setAlarm(7, 0)
            "scroll down" in cmd || "neeche scroll" in cmd -> { if (access != null) { access.scrollScreen(true); "Scrolling down." } else "Enable Accessibility permission." }
            "scroll up" in cmd || "upar scroll" in cmd -> { if (access != null) { access.scrollScreen(false); "Scrolling up." } else "Enable Accessibility permission." }
            "like" in cmd -> { if (access != null) { access.doubleTapLike(); "Liked!" } else "Enable Accessibility permission." }
            "click " in cmd -> {
                val target = cmd.substringAfter("click ").trim()
                if (access != null && access.clickButtonByText(target)) "Clicked $target." else "Could not find $target."
            }
            "type " in cmd -> {
                val text = cmd.substringAfter("type ").trim()
                if (access != null && access.typeText(text)) "Typed: $text." else "Tap an input box first."
            }
            "go back" in cmd -> { if (access != null) { access.goBack(); "Going back." } else "Enable Accessibility permission." }
            "go home" in cmd -> { if (access != null) { access.goHome(); "Going home." } else "Enable Accessibility permission." }
            "flashlight on" in cmd -> controller.toggleFlashlight(true)
            "flashlight off" in cmd -> controller.toggleFlashlight(false)
            "volume up" in cmd -> controller.adjustVolume(true)
            "volume down" in cmd -> controller.adjustVolume(false)
            "battery" in cmd -> controller.getBatteryPercentage()
            "lock phone" in cmd -> controller.lockScreen()
            "settings" in cmd -> controller.openSettings()
            else -> null
        }

        if (localReply != null) {
            speak(localReply)
        } else {
            statusText = "Thinking..."
            lifecycleScope.launch {
                val aiReply = aiClient.askGemini(storage.apiKey, cmd)
                speak(aiReply)
            }
        }
    }

    private fun speak(text: String) {
        statusText = text
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts.language = Locale("en", "IN")
    }

    override fun onDestroy() {
        tts.shutdown()
        speechRecognizer.destroy()
        super.onDestroy()
    }
}
