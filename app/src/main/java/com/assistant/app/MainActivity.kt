package com.assistant.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var chatContainer: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var hint: TextView
    private lateinit var micBtn: Button

    private val handler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    private var apiKey = ""
    private var endpoint = "https://api.mistral.ai/v1/chat/completions"
    private var model = "mistral-small-latest"
    private var voiceReply = true

    private val notes = JSONArray()
    private var history = JSONArray()

    private val systemPrompt =
        "Ты — Помощник, голосовой ассистент в приложении на телефоне пользователя. " +
            "Отвечай по-русски, кратко и по делу, дружелюбным тоном."

    private val helpText = "Я умею:\n" +
        "• отвечать на любые вопросы через облачный ИИ (API-ключ в ⚙️)\n" +
        "• «посчитай 12*8+5» — калькулятор\n" +
        "• «заметка купить хлеб» — сохранить заметку\n" +
        "• «заметки» — показать заметки\n" +
        "• «таймер на 5 минут» — таймер\n" +
        "• «открой telegram» — запустить приложение\n" +
        "• «очисти чат» — очистить историю\n" +
        "• 🎙 — говорить голосом"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("assistant", MODE_PRIVATE)
        apiKey = prefs.getString("apiKey", "") ?: ""
        endpoint = prefs.getString("endpoint", endpoint) ?: endpoint
        model = prefs.getString("model", model) ?: model
        voiceReply = prefs.getBoolean("voiceReply", true)
        JSONArray(prefs.getString("notes", "[]")).let { saved ->
            for (i in 0 until saved.length()) notes.put(saved.get(i))
        }
        JSONArray(prefs.getString("history", "[]")).let { saved ->
            for (i in 0 until saved.length()) history.put(saved.get(i))
        }

        chatContainer = findViewById(R.id.chatContainer)
        scroll = findViewById(R.id.scroll)
        input = findViewById(R.id.input)
        hint = findViewById(R.id.hint)
        micBtn = findViewById(R.id.micBtn)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("ru"))
                ttsReady = result != null &&
                    result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }

        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(listener())
        }

        if (history.length() == 0) {
            addMsg(welcomeText(), false)
        } else {
            for (i in 0 until history.length()) {
                val m = history.getJSONObject(i)
                addMsg(m.getString("text"), m.getString("role") == "user")
            }
        }

        findViewById<Button>(R.id.sendBtn).setOnClickListener { send() }
        micBtn.setOnClickListener { onMic() }
        findViewById<Button>(R.id.notesBtn).setOnClickListener { showNotes() }
        findViewById<Button>(R.id.settingsBtn).setOnClickListener { showSettings() }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        recognizer?.destroy()
        super.onDestroy()
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        hint.text = ""
        addMsg(text, true)
        logHistory("user", text)
        if (!handleLocal(text)) askLlm(text)
    }

    private fun handleLocal(raw: String): Boolean {
        val t = raw.trim().lowercase(Locale.ROOT)

        if (Regex("""^(очисти|сбрось)( чат| историю| диалог)?$""").matches(t)) {
            history = JSONArray()
            saveHistory()
            chatContainer.removeAllViews()
            addMsg("История очищена. Чем могу помочь?", false)
            return true
        }

        if (Regex("""^(что ты умеешь|помощь|команды)$""").matches(t)) {
            addMsg(helpText, false)
            return true
        }

        if (t == "заметки") {
            if (notes.length() == 0) {
                addMsg("Заметок пока нет. Скажите «заметка …», чтобы сохранить.", false)
            } else {
                val sb = StringBuilder("Ваши заметки:\n")
                for (i in 0 until notes.length()) {
                    sb.append(i + 1).append(". ").append(notes.getString(i)).append("\n")
                }
                addMsg(sb.toString().trim(), false)
            }
            showNotes()
            return true
        }

        Regex("""^заметк[ауиеи]?\s*[:,-]?\s*(.+)""").find(t)?.let { m ->
            val note = m.groupValues[1].trim()
            notes.put(note)
            saveNotes()
            addMsg("Заметка сохранена: «$note»", false)
            return true
        }

        Regex("""^(посчитай|сколько будет|вычисли)\s+(.+)""").find(t)?.let { m ->
            replyCalc(m.groupValues[2])
            return true
        }

        if (t.any { it.isDigit() } &&
            t.any { "+-*/^хx×÷:".contains(it) } &&
            t.all { it.isDigit() || " +-*/().,^хx×÷:".contains(it) }
        ) {
            replyCalc(t)
            return true
        }

        Regex("""(?:таймер|будильник|напомни)(?:[^0-9]*?)(\d+)\s*(сек|мин|час|с|м|ч)""").find(t)?.let { m ->
            val amount = m.groupValues[1].toLong()
            val unit = m.groupValues[2]
            val ms = when (unit) {
                "с", "сек" -> amount * 1000
                "м", "мин" -> amount * 60000
                else -> amount * 3600000
            }
            if (ms > 7L * 24 * 60 * 60 * 1000) {
                addMsg("Таймер слишком долгий — максимум неделя.", false)
                return true
            }
            handler.postDelayed({
                val text = "⏰ Время вышло!"
                addMsg(text, false)
                speak(text)
            }, ms)
            val human = if (ms >= 60000) "${ms / 60000} мин" else "${ms / 1000} сек"
            addMsg("Таймер запущен на $human.", false)
            return true
        }

        Regex("""^(открой|откройте|запусти)\s+(.+)""").find(t)?.let { m ->
            val query = m.groupValues[1].trim()
            if (launchApp(query)) {
                addMsg("Открываю «$query»…", false)
            } else {
                addMsg("Не нашёл приложение «$query» среди установленных.", false)
            }
            return true
        }

        return false
    }

    private fun replyCalc(expr: String) {
        val value = Tools.evaluate(expr)
        addMsg(if (value == null) "Не смог это посчитать." else "= $value", false)
    }

    private fun launchApp(query: String): Boolean {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
        val q = query.lowercase(Locale.ROOT).trim()
        val target = activities.firstOrNull {
            it.loadLabel(pm).toString().lowercase(Locale.ROOT).contains(q)
        } ?: return false
        val launch = pm.getLaunchIntentForPackage(target.activityInfo.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return true
    }

    private fun askLlm(userText: String) {
        if (apiKey.isEmpty()) {
            addMsg(
                "Чтобы я отвечал на любые вопросы, откройте ⚙️ и вставьте API-ключ " +
                    "(бесплатный можно получить на console.mistral.ai).\n\n" +
                    "Пока работают команды: «что ты умеешь», «посчитай …», «заметка …», " +
                    "«таймер на …», «открой …».",
                false
            )
            return
        }

        val typing = addMsg("Печатает…", false)

        Thread {
            try {
                val messages = JSONArray()
                messages.put(
                    JSONObject().put("role", "system").put("content", systemPrompt)
                )
                val start = if (history.length() > 20) history.length() - 20 else 0
                for (i in start until history.length()) {
                    val m = history.getJSONObject(i)
                    val role = if (m.getString("role") == "user") "user" else "assistant"
                    messages.put(
                        JSONObject().put("role", role).put("content", m.getString("text"))
                    )
                }
                val body = JSONObject()
                    .put("model", model)
                    .put("temperature", 0.6)
                    .put("messages", messages)

                val conn = URL(endpoint).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer $apiKey")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respText = stream?.bufferedReader()?.readText() ?: ""
                conn.disconnect()

                if (code !in 200..299) throw Exception("HTTP $code: ${respText.take(200)}")

                val reply = JSONObject(respText)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")

                handler.post {
                    typing.text = reply
                    logHistory("assistant", reply)
                    speak(reply)
                }
            } catch (e: Exception) {
                handler.post {
                    typing.text =
                        "Не удалось связаться с облачным ИИ.\n${e.message}\n\nПроверьте API-ключ в настройках ⚙️."
                }
            }
        }.start()
    }

    private fun speak(text: String) {
        if (!voiceReply || !ttsReady) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "assistant")
    }

    private fun onMic() {
        if (recognizer == null) {
            hint.text = "Голосовой ввод недоступен на этом устройстве"
            return
        }
        if (listening) {
            recognizer?.stopListening()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        startListening()
    }

    private fun startListening() {
        tts?.stop()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        listening = true
        micBtn.text = MIC_RECORDING
        hint.text = "Слушаю…"
        recognizer?.startListening(intent)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startListening()
            } else {
                hint.text = "Доступ к микрофону запрещён"
            }
        }
    }

    private fun listener() = object : RecognitionListener {
        override fun onResults(results: Bundle) {
            listening = false
            micBtn.text = MIC_ICON
            hint.text = ""
            val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim()
            if (!text.isNullOrEmpty()) {
                input.setText(text)
                send()
            }
        }

        override fun onError(error: Int) {
            listening = false
            micBtn.text = MIC_ICON
            hint.text = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "Речь не распознана, попробуйте ещё раз"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Вы не сказали ничего"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет доступа к микрофону"
                else -> "Ошибка распознавания ($error)"
            }
            handler.postDelayed({ hint.text = "" }, 3000)
        }

        override fun onReadyForSpeech(params: Bundle) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle) {}
        override fun onEvent(eventType: Int, params: Bundle) {}
    }

    private fun showSettings() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val keyField = view.findViewById<EditText>(R.id.fieldKey)
        val endpointField = view.findViewById<EditText>(R.id.fieldEndpoint)
        val modelField = view.findViewById<EditText>(R.id.fieldModel)
        val voiceSwitch = view.findViewById<Switch>(R.id.fieldVoice)

        keyField.setText(apiKey)
        endpointField.setText(endpoint)
        modelField.setText(model)
        voiceSwitch.isChecked = voiceReply

        AlertDialog.Builder(this)
            .setTitle("Настройки")
            .setView(view)
            .setPositiveButton("Сохранить") { _, _ ->
                apiKey = keyField.text.toString().trim()
                endpoint = endpointField.text.toString().trim()
                    .ifEmpty { "https://api.mistral.ai/v1/chat/completions" }
                model = modelField.text.toString().trim()
                    .ifEmpty { "mistral-small-latest" }
                voiceReply = voiceSwitch.isChecked
                prefs.edit()
                    .putString("apiKey", apiKey)
                    .putString("endpoint", endpoint)
                    .putString("model", model)
                    .putBoolean("voiceReply", voiceReply)
                    .apply()
                Toast.makeText(this, "Настройки сохранены", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Очистить чат") { _, _ ->
                history = JSONArray()
                saveHistory()
                chatContainer.removeAllViews()
                addMsg(welcomeText(), false)
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showNotes() {
        val view = layoutInflater.inflate(R.layout.dialog_notes, null)
        val container = view.findViewById<LinearLayout>(R.id.notesContainer)

        fun rebuild() {
            container.removeAllViews()
            if (notes.length() == 0) {
                val empty = TextView(this)
                empty.text = "Заметок пока нет"
                empty.gravity = Gravity.CENTER
                empty.setTextColor(0xFF9A9AB0.toInt())
                container.addView(empty)
            }
            for (i in 0 until notes.length()) {
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setBackgroundResource(R.drawable.bg_bot)
                row.setPadding(dp(12), dp(8), dp(8), dp(8))
                val rowLp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                rowLp.topMargin = dp(6)
                row.layoutParams = rowLp

                val text = TextView(this)
                text.text = notes.getString(i)
                text.textSize = 15f
                text.setTextColor(0xFFF2F2F7.toInt())
                text.layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )

                val del = Button(this)
                del.text = "✕"
                del.setBackgroundResource(0)
                del.setTextColor(0xFFFF6B6B.toInt())
                del.minimumWidth = 0
                del.minimumHeight = 0
                del.setPadding(dp(8), 0, dp(8), 0)
                del.setOnClickListener {
                    notes.remove(i)
                    saveNotes()
                    rebuild()
                }

                row.addView(text)
                row.addView(del)
                container.addView(row)
            }
        }

        rebuild()

        AlertDialog.Builder(this)
            .setTitle("Заметки")
            .setView(view)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun addMsg(text: String, isUser: Boolean): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 16f
        tv.setTextColor(0xFFF2F2F7.toInt())
        tv.setBackgroundResource(if (isUser) R.drawable.bg_user else R.drawable.bg_bot)
        tv.setPadding(dp(14), dp(10), dp(14), dp(10))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(6)
        lp.gravity = if (isUser) Gravity.END else Gravity.START
        if (isUser) {
            lp.marginStart = dp(48)
        } else {
            lp.marginEnd = dp(48)
        }
        tv.layoutParams = lp
        chatContainer.addView(tv)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun logHistory(role: String, text: String) {
        history.put(JSONObject().put("role", role).put("text", text))
        while (history.length() > 60) history.remove(0)
        saveHistory()
    }

    private fun saveNotes() {
        prefs.edit().putString("notes", notes.toString()).apply()
    }

    private fun saveHistory() {
        prefs.edit().putString("history", history.toString()).apply()
    }

    private fun welcomeText(): String =
        "Здравствуйте! Я голосовой помощник.\n\n" +
            "• Нажмите 🎙 и говорите, или напишите вопрос\n" +
            "• «что ты умеешь» — список команд\n" +
            "• ⚙️ — настройки и API-ключ для облачного ИИ"

        private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_MIC = 1
        private const val MIC_ICON = "🎙"
        private const val MIC_RECORDING = "⏺"
    }
}