package com.assistant.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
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
    private lateinit var attachBtn: Button
    private lateinit var chipsScroll: HorizontalScrollView
    private lateinit var chipsContainer: LinearLayout

    private val handler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    private var apiKey = ""
    private var endpoint = "https://api.mistral.ai/v1/chat/completions"
    private var model = "mistral-small-latest"
    private var voiceReply = true

    private var pendingImageBase64: String? = null
    private var pendingFileText: String? = null
    private var pendingFileName: String? = null

    private val notes = JSONArray()
    private var history = JSONArray()

    private val systemPrompt =
        "Ты — Помощник, голосовой ассистент в приложении на телефоне пользователя. " +
            "Отвечай по-русски, кратко и по делу, дружелюбным тоном. " +
            "Если пользователь прислал фото или файл — используй их содержимое для ответа."

    private val helpText = "Я умею:\n" +
        "• отвечать на любые вопросы через облачный ИИ (API-ключ в ⚙️)\n" +
        "• смотреть фото: ＋ → 🖼 Выбрать фото → задайте вопрос\n" +
        "• читать файлы: ＋ → 📄 Прикрепить файл (текстовые: txt, md, csv, json…)\n" +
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
        attachBtn = findViewById(R.id.attachBtn)
        chipsScroll = findViewById(R.id.chipsScroll)
        chipsContainer = findViewById(R.id.chipsContainer)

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

        buildChips()

        if (history.length() == 0) {
            addMsg(welcomeText(), false)
        } else {
            hideChips()
            for (i in 0 until history.length()) {
                val m = history.getJSONObject(i)
                addMsg(m.getString("text"), m.getString("role") == "user")
            }
        }

        findViewById<Button>(R.id.sendBtn).setOnClickListener { send() }
        micBtn.setOnClickListener { onMic() }
        attachBtn.setOnClickListener { showAttachMenu() }
        findViewById<Button>(R.id.notesBtn).setOnClickListener { showNotes() }
        findViewById<Button>(R.id.settingsBtn).setOnClickListener { showSettings() }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        recognizer?.destroy()
        super.onDestroy()
    }

    private fun buildChips() {
        val prompts = arrayOf(
            "Объясни просто, что такое чёрные дыры",
            "Придумай план на выходные",
            "Напиши поздравление с днём рождения",
            "Что ты умеешь?"
        )
        chipsContainer.removeAllViews()
        for (p in prompts) {
            val chip = TextView(this)
            chip.text = p
            chip.textSize = 14f
            chip.setTextColor(0xFFF2F2F7.toInt())
            chip.setBackgroundResource(R.drawable.bg_input)
            chip.setPadding(dp(16), dp(10), dp(16), dp(10))
            chip.isClickable = true
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(8)
            chip.layoutParams = lp
            chip.setOnClickListener {
                input.setText(p)
                send()
            }
            chipsContainer.addView(chip)
        }
    }

    private fun showChips() {
        chipsScroll.visibility = View.VISIBLE
    }

    private fun hideChips() {
        chipsScroll.visibility = View.GONE
    }

    private fun showAttachMenu() {
        val items = arrayOf("🖼 Выбрать фото", "📄 Прикрепить файл")
        AlertDialog.Builder(this)
            .setTitle("Прикрепить")
            .setItems(items) { _, which ->
                if (which == 0) {
                    val intent = Intent(Intent.ACTION_GET_CONTENT)
                    intent.type = "image/*"
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    startActivityForResult(
                        Intent.createChooser(intent, "Выбрать фото"), REQ_IMAGE
                    )
                } else {
                    val intent = Intent(Intent.ACTION_GET_CONTENT)
                    intent.type = "*/*"
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    startActivityForResult(
                        Intent.createChooser(intent, "Выбрать файл"), REQ_FILE
                    )
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data
        when (requestCode) {
            REQ_IMAGE -> {
                try {
                    pendingImageBase64 = prepareImage(uri)
                    pendingFileText = null
                    pendingFileName = null
                    attachBtn.text = "🖼"
                    hint.text = "Фото прикреплено — напишите вопрос и отправьте"
                } catch (e: Exception) {
                    hint.text = "Не удалось загрузить фото"
                }
            }
            REQ_FILE -> {
                try {
                    val text = readFile(uri)
                    if (text.isNullOrEmpty()) {
                        hint.text = "Файл пустой или не текстовый"
                    } else {
                        pendingFileText = text
                        pendingFileName = queryName(uri)
                        pendingImageBase64 = null
                        attachBtn.text = "📄"
                        hint.text = "Файл «$pendingFileName» прикреплён"
                    }
                } catch (e: Exception) {
                    hint.text = "Не удалось прочитать файл"
                }
            }
        }
    }

    private fun prepareImage(uri: Uri): String {
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxSide = 1024
                val w = info.size.width
                val h = info.size.height
                if (w > maxSide || h > maxSide) {
                    val scale = maxSide.toFloat() / maxOf(w, h)
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        } else {
            @Suppress("DEPRECATION")
            scaleBitmap(MediaStore.Images.Media.getBitmap(contentResolver, uri), 1024)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        val result = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        bitmap.recycle()
        return result
    }

    private fun scaleBitmap(src: Bitmap, maxSide: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxSide && h <= maxSide) return src
        val scale = maxSide.toFloat() / maxOf(w, h)
        return Bitmap.createScaledBitmap(src, (w * scale).toInt(), (h * scale).toInt(), true)
    }

    private fun readFile(uri: Uri): String? =
        contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }?.take(100000)

    private fun queryName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
            }
        } catch (e: Exception) {
        }
        return "файл"
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty() && pendingImageBase64 == null && pendingFileText == null) return

        val image = pendingImageBase64
        val file = pendingFileText
        val fileName = pendingFileName

        val display = StringBuilder()
        if (image != null) display.append("🖼 [фото] ")
        if (file != null) display.append("📄 [файл ").append(fileName).append("] ")
        display.append(text.ifEmpty { "(без текста)" })

        input.setText("")
        hint.text = ""
        attachBtn.text = "＋"
        pendingImageBase64 = null
        pendingFileText = null
        pendingFileName = null
        hideChips()

        addMsg(display.toString(), true)
        logHistory("user", display.toString())
        if (!handleLocal(text)) askLlm(text, image, file, fileName)
    }

    private fun handleLocal(raw: String): Boolean {
        val t = raw.trim().lowercase(Locale.ROOT)

        if (Regex("""^(очисти|сбрось)( чат| историю| диалог)?$""").matches(t)) {
            history = JSONArray()
            saveHistory()
            chatContainer.removeAllViews()
            addMsg("История очищена. Чем могу помочь?", false)
            showChips()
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

        Regex("""^заметк[ауи]\s*[:,-]?\s*(.+)""").find(t)?.let { m ->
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
            val query = m.groupValues[2].trim()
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

    private fun askLlm(userText: String, imageBase64: String?, fileText: String?, fileName: String?) {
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
                val lastIdx = if (history.length() > 0) history.length() - 1 else -1
                for (i in 0 until history.length()) {
                    if (i == lastIdx) continue
                    val m = history.getJSONObject(i)
                    val role = if (m.getString("role") == "user") "user" else "assistant"
                    messages.put(
                        JSONObject().put("role", role).put("content", m.getString("text"))
                    )
                }

                var promptText = userText.ifEmpty { "Что на этом изображении?" }
                if (!fileText.isNullOrEmpty()) {
                    promptText = "Содержимое файла «${fileName ?: "файл"}»:\n\n$fileText\n\n" +
                        "Вопрос пользователя: ${userText.ifEmpty { "проанализируй файл" }}"
                }

                if (imageBase64 != null) {
                    val content = JSONArray()
                    content.put(
                        JSONObject().put("type", "text").put("text", promptText)
                    )
                    content.put(
                        JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                JSONObject().put(
                                    "url",
                                    "data:image/jpeg;base64,$imageBase64"
                                )
                            )
                    )
                    messages.put(
                        JSONObject().put("role", "user").put("content", content)
                    )
                } else {
                    messages.put(
                        JSONObject().put("role", "user").put("content", promptText)
                    )
                }

                val requestModel = if (imageBase64 != null) "pixtral-12b-2409" else model

                val body = JSONObject()
                    .put("model", requestModel)
                    .put("temperature", 0.6)
                    .put("max_tokens", 2048)
                    .put("messages", messages)

                val conn = URL(endpoint).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 15000
                conn.readTimeout = if (imageBase64 != null) 90000 else 60000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer $apiKey")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respText = stream?.bufferedReader()?.readText() ?: ""
                conn.disconnect()

                if (code !in 200..299) throw Exception("HTTP $code: ${respText.take(300)}")

                val reply = JSONObject(respText)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")

           