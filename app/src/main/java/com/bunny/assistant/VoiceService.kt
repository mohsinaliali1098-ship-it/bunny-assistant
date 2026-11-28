package com.bunny.assistant

import android.app.Notification
import android.media.AudioAttributes
import android.media.AudioManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import android.provider.Settings
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class VoiceService : Service(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var running = false
        private const val CHANNEL = "bunny"
        private const val NOTIF_ID = 1
        private const val PERSONA =
            "Tum Bunny ho, ek Jarvis jaisa smart voice assistant. Hinglish (Roman script) mein bahut chhote " +
                "jawab do, sirf 1-2 vakya. Seedhe point par aao. User ko Boss bulao. " +
                "Markdown, star, emoji ya list bilkul use mat karo."
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var active = false
    private var awake = false
    private var busy = false
    private val history = JSONArray()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val n = buildNotification("Bunny shuru ho raha hai...")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bunny:listen").apply {
            acquire(12 * 60 * 60 * 1000L)
        }
        active = true
        running = true
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        active = false
        running = false
        main.removeCallbacksAndMessages(null)
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        try { wakeLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    // ---------- Text to speech ----------

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            setStatus("Awaaz (TTS) shuru nahi hui")
            return
        }
        t.language = Locale("en", "IN")
        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        t.setSpeechRate(1.05f)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                main.post { busy = false; scheduleListen(200) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { busy = false; scheduleListen(200) }
            }
        })
        setStatus("Bolo: Hey Bunny")
        scheduleListen(300)
    }

    private fun speak(text: String) {
        busy = true
        try { recognizer?.cancel() } catch (_: Exception) {}
        val r = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime())
        if (r == null || r == TextToSpeech.ERROR) {
            busy = false
            scheduleListen(300)
        }
    }

    // ---------- Listening ----------

    private fun scheduleListen(delayMs: Long) {
        main.postDelayed({ listen() }, delayMs)
    }

    private fun listen() {
        if (!active || busy) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Is phone mein speech recognition nahi mila")
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Mic permission chahiye")
            stopSelf()
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(listener)
            }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra("android.speech.extra.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 900L)
            putExtra("android.speech.extra.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 700L)
        }
        try {
            recognizer?.startListening(i)
        } catch (e: Exception) {
            try { recognizer?.destroy() } catch (_: Exception) {}
            recognizer = null
            scheduleListen(1000)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onError(error: Int) {
            if (busy || !active) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    setStatus("Mic permission chahiye")
                    stopSelf()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    try { recognizer?.destroy() } catch (_: Exception) {}
                    recognizer = null
                    scheduleListen(1000)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleListen(150)
                else -> scheduleListen(700)
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
            handleText(text)
        }
    }

    // ---------- Wake word + commands ----------

    private fun normalize(raw: String): String {
        var t = raw.lowercase(Locale.ROOT)
        for (v in listOf("bunnie", "bunni", "buny", "bunty", "bonny", "bunnys")) {
            t = t.replace(v, "bunny")
        }
        return t
    }

    private fun handleText(raw: String) {
        val t = normalize(raw).trim()
        if (t.isEmpty()) { scheduleListen(150); return }

        val woke = t.contains("bunny")
        if (!woke && !awake) {
            setStatus("Suna: \"$t\" (Bunny nahi bola)")
            scheduleListen(150)
            return
        }

        val cmd = t.replace("hey bunny", "").replace("ok bunny", "").replace("bunny", "")
            .trim(' ', ',', '.', '!', '?')
        if (cmd.isEmpty()) {
            awake = true
            setStatus("Sun raha hoon...")
            speak("Yes Boss?")
            return
        }
        awake = false
        process(cmd)
    }

    private fun process(cmd: String) {
        setStatus("Aapne kaha: $cmd")
        if (tryLocal(cmd)) return
        if (tryOpenApp(cmd)) return
        ask(cmd)
    }

    // Instant commands: no internet / no Gemini wait
    private fun tryLocal(cmd: String): Boolean {
        val c = cmd.lowercase(Locale.ROOT)

        if (Regex("(what'?s? the time|what time|time kya|kitne baje|time batao|current time|samay)").containsMatchIn(c)) {
            speak("Boss, abhi " + SimpleDateFormat("h:mm a", Locale.US).format(Date()) + " baje hain.")
            return true
        }
        if (Regex("(today'?s? date|what'?s? the date|aaj ki date|aaj kya date|what day)").containsMatchIn(c)) {
            speak("Aaj " + SimpleDateFormat("EEEE, d MMMM", Locale.US).format(Date()) + " hai, Boss.")
            return true
        }
        if (Regex("(torch|flashlight|flash light)").containsMatchIn(c)) {
            val on = !Regex("(off|band|bujha)").containsMatchIn(c)
            return try {
                val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val id = cm.cameraIdList.firstOrNull {
                    cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
                if (id == null) { speak("Boss, is phone mein torch nahi mili."); true }
                else { cm.setTorchMode(id, on); speak(if (on) "Torch on." else "Torch off."); true }
            } catch (e: Exception) {
                speak("Sorry Boss, torch nahi chali."); true
            }
        }
        if (Regex("(volume up|increase volume|volume badhao|volume zyada|awaaz badhao)").containsMatchIn(c)) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            speak("Volume badha diya.")
            return true
        }
        if (Regex("(volume down|decrease volume|volume kam|awaaz kam)").containsMatchIn(c)) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            speak("Volume kam kar diya.")
            return true
        }
        val yt = Regex("^(?:play|search)\\s+(.+?)\\s+(?:on|in)\\s+youtube$").find(c)?.groupValues?.get(1)
            ?: Regex("^youtube (?:par|pe|search)\\s+(.+?)(?:\\s+(?:chalao|search karo|dikhao))?$").find(c)?.groupValues?.get(1)
        if (yt != null) {
            if (!Settings.canDrawOverlays(this)) {
                speak("Boss, Bunny app mein Allow opening apps permission do.")
                return true
            }
            return try {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(yt)))
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                postOpenNotification("YouTube: $yt", i)
                startActivity(i)
                speak("YouTube par $yt dhoondh raha hoon.")
                true
            } catch (e: Exception) {
                speak("Sorry Boss, YouTube nahi khul paaya."); true
            }
        }
        return false
    }

    private fun tryOpenApp(cmd: String): Boolean {
        val m1 = Regex("^(open|launch|start|kholo|khol)\\s+(.+)$").find(cmd)
        val m2 = Regex("^(.+?)\\s+(kholo|khol do|khol de|open karo|open kar do|chalu karo)$").find(cmd)
        val name = (m1?.groupValues?.get(2) ?: m2?.groupValues?.get(1))?.trim() ?: return false
        if (name.isEmpty()) return false

        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT) == name }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT).contains(name) }
            ?: return false

        val pkg = match.activityInfo.packageName
        val label = match.loadLabel(pm).toString()
        if (!Settings.canDrawOverlays(this)) {
            speak("Boss, app kholne ke liye Bunny app mein Allow opening apps permission do.")
            return true
        }
        return try {
            val i = pm.getLaunchIntentForPackage(pkg) ?: return false
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            postOpenNotification(label, i)
            startActivity(i)
            speak("Opening $label")
            true
        } catch (e: Exception) {
            speak("Sorry Boss, $label nahi khul paaya")
            true
        }
    }

    private fun postOpenNotification(label: String, launch: Intent) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("bunny_open", "Bunny open app", NotificationManager.IMPORTANCE_HIGH)
        )
        val pi = PendingIntent.getActivity(
            this, 2, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, "bunny_open")
            .setContentTitle("Open $label")
            .setContentText("Tap karo agar app apne aap na khule")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setTimeoutAfter(15000)
            .build()
        nm.notify(2, n)
    }

    // ---------- Gemini ----------

    private fun userTurn(q: String) = JSONObject()
        .put("role", "user")
        .put("parts", JSONArray().put(JSONObject().put("text", q)))

    private fun modelTurn(a: String) = JSONObject()
        .put("role", "model")
        .put("parts", JSONArray().put(JSONObject().put("text", a)))

    private fun ask(question: String) {
        val prefs = getSharedPreferences("bunny", Context.MODE_PRIVATE)
        val key = prefs.getString("key", "") ?: ""
        val model = prefs.getString("model", "gemini-3.5-flash") ?: "gemini-3.5-flash"
        if (key.isEmpty()) {
            speak("Boss, pehle app mein API key daalo.")
            return
        }
        busy = true
        try { recognizer?.cancel() } catch (_: Exception) {}
        setStatus("Soch raha hoon...")
        history.put(userTurn(question))

        thread {
            var reply: String? = null
            var errorCode = 0
            var errorBody = ""
            try {
                var result = post(key, model, fast = true)
                if (result.first == 400) result = post(key, model, fast = false)
                if (result.first in 200..299) {
                    reply = parseReply(result.second)
                } else {
                    errorCode = result.first
                    errorBody = result.second
                }
            } catch (e: Exception) {
                errorCode = -1
                errorBody = e.message ?: "network error"
            }

            main.post {
                if (reply != null) {
                    history.put(modelTurn(reply!!))
                    while (history.length() > 12) history.remove(0)
                    setStatus(reply!!)
                    speak(reply!!)
                } else {
                    history.remove(history.length() - 1)
                    setStatus("Error $errorCode: $errorBody")
                    speak("Sorry Boss, kuch gadbad ho gayi. Error $errorCode.")
                }
            }
        }
    }

    private fun post(key: String, model: String, fast: Boolean): Pair<Int, String> {
        val body = JSONObject()
            .put("systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", PERSONA))))
            .put("contents", history)
        if (fast) {
            body.put("generationConfig", JSONObject()
                .put("maxOutputTokens", 200)
                .put("thinkingConfig", JSONObject().put("thinkingBudget", 0)))
        }
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000
        c.readTimeout = 40000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        return Pair(code, stream?.bufferedReader()?.use { it.readText() } ?: "")
    }

    private fun parseReply(json: String): String? {
        return try {
            val parts = JSONObject(json).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("text") && !p.optBoolean("thought", false)) sb.append(p.getString("text"))
            }
            sb.toString().replace("*", "").replace("#", "").replace("`", "").trim().ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Notification ----------

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Bunny", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Bunny")
            .setContentText(text.take(120))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun setStatus(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}
