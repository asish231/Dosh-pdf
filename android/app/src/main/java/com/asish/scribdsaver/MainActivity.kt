package com.asish.scribdsaver

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns as ProviderColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var engine: DownloadEngine
    private lateinit var history: HistoryStore

    private lateinit var urlField: EditText
    private lateinit var siteChip: TextView
    private lateinit var downloadButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var resultButtons: LinearLayout
    private lateinit var driveSwitch: Switch
    private lateinit var driveStatus: TextView
    private lateinit var tabHome: Button
    private lateinit var tabLibrary: Button
    private lateinit var homeContainer: View
    private lateinit var libraryContainer: View
    private lateinit var libraryList: LinearLayout
    private lateinit var libraryEmpty: View
    private lateinit var librarySubtitle: TextView
    private lateinit var recentsList: LinearLayout
    private lateinit var recentsEmpty: View
    private lateinit var fabAsk: TextView
    private lateinit var chatSheet: LinearLayout
    private lateinit var chatMessages: LinearLayout
    private lateinit var chatInput: EditText
    private var chatOpen = false
    private var aiBusy = false
    private var lastFontScale = 1.0f
    private var barsTop = 0
    private var barsBottom = 0
    private var chatInputFocused = false
    private var tts: android.speech.tts.TextToSpeech? = null
    private val chatHistory = mutableListOf<Pair<String, String>>()

    private var lastUri: Uri? = null
    private var busy = false
    private var homeShown = true

    private val prefs by lazy { getSharedPreferences("scribdsaver", MODE_PRIVATE) }

    companion object {
        private const val REQUEST_DRIVE = 41
        private const val PREF_DRIVE_ENABLED = "drive_enabled"
        private const val PREF_DRIVE_TREE = "drive_tree_uri"
        private const val LIBRARY_BACKUP_NAME = "Scribd Saver library.json"
    }

    private fun csl(color: Int) = ColorStateList.valueOf(color)

    override fun attachBaseContext(base: Context) {
        val scale = base.getSharedPreferences("scribdsaver", Context.MODE_PRIVATE)
            .getFloat("font_scale", 1.0f)
        lastFontScale = scale
        if (scale == 1.0f) {
            super.attachBaseContext(base)
            return
        }
        val config = android.content.res.Configuration(base.resources.configuration)
        config.fontScale = scale
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onResume() {
        super.onResume()
        // Apply font-size changes immediately (no app restart needed).
        val scale = getSharedPreferences("scribdsaver", MODE_PRIVATE).getFloat("font_scale", 1.0f)
        if (scale != lastFontScale) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        history = HistoryStore(this)
        engine = DownloadEngine(this, findViewById(R.id.webview))

        urlField = findViewById(R.id.url_field)
        siteChip = findViewById(R.id.site_chip)
        downloadButton = findViewById(R.id.download_button)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        resultButtons = findViewById(R.id.result_buttons)
        driveSwitch = findViewById(R.id.drive_switch)
        driveStatus = findViewById(R.id.drive_status)
        tabHome = findViewById(R.id.tab_home)
        tabLibrary = findViewById(R.id.tab_library)
        homeContainer = findViewById(R.id.home_container)
        libraryContainer = findViewById(R.id.library_container)
        libraryList = findViewById(R.id.library_list)
        libraryEmpty = findViewById(R.id.library_empty)
        librarySubtitle = findViewById(R.id.library_subtitle)
        recentsList = findViewById(R.id.recents_list)
        recentsEmpty = findViewById(R.id.recents_empty)
        fabAsk = findViewById(R.id.fab_ask)
        chatSheet = findViewById(R.id.chat_sheet)
        chatMessages = findViewById(R.id.chat_messages)
        chatInput = findViewById(R.id.chat_input)
        findViewById<TextView>(R.id.chat_close).setOnClickListener { closeChat() }
        findViewById<TextView>(R.id.chat_send).setOnClickListener { sendChat() }
        findViewById<TextView>(R.id.chat_mic).setOnClickListener { startVoice() }
        findViewById<TextView>(R.id.chat_model).setOnClickListener { showModelPicker() }
        findViewById<View>(R.id.chat_scroll).setOnTouchListener { _, _ ->
            chatInput.clearFocus()
            false
        }
        fabAsk.setOnClickListener { openChat() }

        // Edge-to-edge awareness: status bar + any navigation mode via insets,
        // and the on-screen keyboard via the visible-frame measurement (works
        // even when IME insets are not dispatched, as on some Android builds).
        val root = findViewById<View>(R.id.root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            barsTop = bars.top
            barsBottom = bars.bottom
            // The global layout listener below is the single padding writer.
            root.requestLayout()
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val r = android.graphics.Rect()
            root.getWindowVisibleDisplayFrame(r)
            if (root.height > 0) {
                var imePad = (root.height - r.bottom).coerceAtLeast(barsBottom)
                if (chatInputFocused) {
                    // Some builds (emulator overlay keyboards) report nothing;
                    // when the chat input is focused, guarantee visibility.
                    val estimate =
                        (resources.displayMetrics.heightPixels * 0.42f).toInt() + barsBottom
                    if (imePad < estimate) imePad = estimate
                }
                if (root.paddingBottom != imePad) {
                    root.setPadding(0, barsTop, 0, imePad)
                }
            }
        }
        chatInput.setOnFocusChangeListener { _, hasFocus ->
            chatInputFocused = hasFocus
            findViewById<View>(R.id.root).requestLayout()
        }

        applyTheme()

        downloadButton.setOnClickListener { startDownload() }
        findViewById<Button>(R.id.open_button).setOnClickListener { openPdf(lastUri) }
        findViewById<Button>(R.id.share_button).setOnClickListener { sharePdf(lastUri) }
        findViewById<TextView>(R.id.settings_button).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        tabHome.setOnClickListener { showTab(home = true) }
        tabLibrary.setOnClickListener { showTab(home = false) }

        urlField.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = updateChip(s?.toString())
            override fun beforeTextChanged(p0: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(p0: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        driveSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                val tree = prefs.getString(PREF_DRIVE_TREE, null)
                if (tree == null) {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_DRIVE)
                } else {
                    prefs.edit().putBoolean(PREF_DRIVE_ENABLED, true).apply()
                    driveStatus.text = getString(R.string.drive_ready)
                }
            } else {
                prefs.edit().putBoolean(PREF_DRIVE_ENABLED, false).apply()
                driveStatus.text = getString(R.string.drive_not_setup)
            }
        }
        restoreDriveState()

        handleIntent(intent)
        renderRecents()
        registerBackHandler()
    }

    // ------------------------------------------------------------------ theme

    private fun applyTheme() {
        val p = ThemeManager.current(this)
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        findViewById<View>(R.id.root).setBackgroundColor(p.bg)
        homeContainer.setBackgroundColor(p.bg)
        libraryContainer.setBackgroundColor(p.bg)
        findViewById<TextView>(R.id.app_title).setTextColor(p.text)
        findViewById<TextView>(R.id.app_subtitle).setTextColor(p.text2)
        findViewById<View>(R.id.url_card).backgroundTintList = csl(p.card)
        downloadButton.backgroundTintList = csl(p.primary)
        downloadButton.setTextColor(p.onPrimary)
        findViewById<Button>(R.id.open_button).apply {
            backgroundTintList = csl(p.soft); setTextColor(p.onSoft)
        }
        findViewById<Button>(R.id.share_button).apply {
            backgroundTintList = csl(p.soft); setTextColor(p.onSoft)
        }
        findViewById<View>(R.id.drive_card).backgroundTintList = csl(p.card)
        findViewById<TextView>(R.id.drive_title).setTextColor(p.text)
        driveStatus.setTextColor(p.text2)
        findViewById<TextView>(R.id.tip_text).setTextColor(p.text2)
        findViewById<TextView>(R.id.recents_header).setTextColor(p.text)
        findViewById<TextView>(R.id.recents_see_all).setTextColor(p.accentText)
        findViewById<android.widget.ImageView>(R.id.chat_gemini).setColorFilter(p.accentText)
        // Ask-AI sheet + floating button
        chatSheet.setBackgroundColor(p.bg)
        findViewById<TextView>(R.id.chat_title).setTextColor(p.text)
        findViewById<TextView>(R.id.chat_close).apply {
            backgroundTintList = csl(p.soft); setTextColor(p.text)
        }
        chatInput.backgroundTintList = csl(p.card)
        chatInput.setTextColor(p.text)
        chatInput.setHintTextColor(p.text2)
        findViewById<TextView>(R.id.chat_mic).apply {
            backgroundTintList = csl(p.soft)
        }
        findViewById<TextView>(R.id.chat_send).apply {
            backgroundTintList = csl(p.accent); setTextColor(p.onAccent)
        }
        fabAsk.apply {
            backgroundTintList = csl(p.accent); setTextColor(p.onAccent)
        }
        findViewById<TextView>(R.id.library_title_text).setTextColor(p.text)
        librarySubtitle.setTextColor(p.text2)
        findViewById<TextView>(R.id.settings_button).apply {
            backgroundTintList = csl(p.card); setTextColor(p.text)
        }
        status.setTextColor(p.text2)
        styleTabs()
    }

    private fun styleTabs() {
        val p = ThemeManager.current(this)
        tabHome.apply {
            backgroundTintList = csl(if (homeShown) p.primary else p.soft)
            setTextColor(if (homeShown) p.onPrimary else p.onSoft)
        }
        tabLibrary.apply {
            backgroundTintList = csl(if (homeShown) p.soft else p.primary)
            setTextColor(if (homeShown) p.onSoft else p.onPrimary)
        }
    }

    // ------------------------------------------------------------- Ask AI chat

    private fun openChat() {
        chatOpen = true
        chatSheet.visibility = View.VISIBLE
        fabAsk.visibility = View.GONE
        findViewById<View>(R.id.tabs_bar).visibility = View.GONE
        updateModelChip()
        if (chatMessages.childCount == 0) {
            addBubble(
                "Hi! Ask me anything about your documents — e.g. \"What might the " +
                    "New-Design-Act document contain?\" or \"Find my resume PDF.\" " +
                    "Tap the mic to speak instead of typing.",
                fromUser = false
            )
        }
    }

    private fun closeChat() {
        chatOpen = false
        chatInput.clearFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(chatInput.windowToken, 0)
        chatSheet.visibility = View.GONE
        fabAsk.visibility = View.VISIBLE
        findViewById<View>(R.id.tabs_bar).visibility = View.VISIBLE
    }

    private fun registerBackHandler() {
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (chatOpen) {
                        closeChat()
                    } else {
                        finish()
                    }
                }
            }
        )
    }

    private fun updateModelChip() {
        findViewById<TextView>(R.id.chat_model).text = AiConfig.model(this)
    }

    private fun showModelPicker() {
        val working = AiConfig.workingModels(this)
        val options = if (working.isEmpty()) {
            listOf("gemini-4-helium", "gemini-helium", "gemini-3.8-flash", "gemini-flash-latest", "gemini-3.5-flash")
        } else {
            working
        }
        val p = ThemeManager.current(this)
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        root.addView(
            TextView(this).apply {
                text = "Choose AI model"
                textSize = 18f
                setTextColor(p.text)
                setTypeface(typeface, Typeface.BOLD)
            }
        )
        root.addView(
            TextView(this).apply {
                text = if (working.isEmpty()) {
                    "Not tested yet — Settings can verify which models work."
                } else {
                    "These models answered the last check ✓"
                }
                textSize = 12f
                setTextColor(p.text2)
                setPadding(0, (6 * d).toInt(), 0, (10 * d).toInt())
            }
        )
        val dialog = AlertDialog.Builder(this).create()
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (m in options) {
            row.addView(
                TextView(this).apply {
                    text = if (m == AiConfig.model(this@MainActivity)) "✓  $m" else "   $m"
                    textSize = 15f
                    setTextColor(if (m == AiConfig.model(this@MainActivity)) p.text else p.text2)
                    setPadding((8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt())
                    setOnClickListener {
                        AiConfig.setModel(this@MainActivity, m)
                        updateModelChip()
                        dialog.dismiss()
                        Toast.makeText(this@MainActivity, "Model: $m", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
        root.addView(row)
        dialog.setView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 28 * d
                setColor(p.card)
            }
        )
    }

    private fun libraryContext(): String {
        val items = history.load()
        if (items.isEmpty()) return "The user has no downloaded documents yet."
        val fmt = SimpleDateFormat("MMM d", Locale.getDefault())
        return items.joinToString("\n") {
            "- \"${it.name.removeSuffix(".pdf")}\" (${it.site}, ${it.pages} pages, ${fmt.format(it.dateMs)})"
        }
    }

    private fun addBubble(text: String, fromUser: Boolean) {
        val p = ThemeManager.current(this)
        val d = resources.displayMetrics.density
        val tv = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(if (fromUser) p.onPrimary else p.text)
            backgroundTintList = csl(if (fromUser) p.primary else p.card)
            background = getDrawable(R.drawable.bg_card_clay)
            backgroundTintList = csl(if (fromUser) p.primary else p.card)
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * d).toInt()
                if (fromUser) gravity = android.view.Gravity.END else gravity = android.view.Gravity.START
            }
            maxLines = 40
        }
        chatMessages.addView(tv)
        findViewById<ScrollView>(R.id.chat_scroll).fullScroll(View.FOCUS_DOWN)
    }

    private fun addOpenChip(label: String, uri: String) {
        val p = ThemeManager.current(this)
        val d = resources.displayMetrics.density
        val chip = TextView(this).apply {
            text = "Open: $label"
            textSize = 13f
            setTextColor(p.onAccent)
            background = getDrawable(R.drawable.bg_pill_primary)
            backgroundTintList = csl(p.accent)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * d).toInt()
                gravity = android.view.Gravity.START
            }
        }
        chip.setOnClickListener { openPdf(Uri.parse(uri)) }
        chatMessages.addView(chip)
        findViewById<ScrollView>(R.id.chat_scroll).fullScroll(View.FOCUS_DOWN)
    }

    private fun sendChat() {
        if (aiBusy) return
        val question = chatInput.text.toString().trim()
        if (question.isEmpty()) return
        chatInput.setText("")
        addBubble(question, fromUser = true)

        val system = "You are the helpful study assistant inside the Scribd Saver app " +
            "on a lawyer's phone. The user's downloaded documents are:\n" +
            libraryContext() +
            "\nAnswer questions about them, reference documents by their exact name, " +
            "and if asked what a document might contain, give your best guess from " +
            "the title with a brief caveat that you have not read the full file."

        aiBusy = true
        findViewById<TextView>(R.id.chat_send).text = "…"
        lifecycleScope.launch {
            try {
                val messages = mutableListOf("system" to system)
                messages.addAll(chatHistory.takeLast(6))
                messages.add("user" to question)
                chatHistory.add("user" to question)
                val answer = AiConfig.chat(this@MainActivity, messages)
                chatHistory.add("assistant" to answer)
                addBubble(answer, fromUser = false)

                // Probable matches: offer one-tap open for documents mentioned.
                val lower = answer.lowercase()
                for (item in history.load()) {
                    val name = item.name.removeSuffix(".pdf").lowercase()
                    if (name.isNotEmpty() && lower.contains(name)) {
                        addOpenChip(item.name.removeSuffix(".pdf"), item.uri)
                    }
                }

                if (AiConfig.readAloud(this@MainActivity) && tts == null) {
                    tts = android.speech.tts.TextToSpeech(this@MainActivity) { }
                }
                if (AiConfig.readAloud(this@MainActivity)) {
                    tts?.speak(answer, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "ans")
                }
            } catch (e: AiConfig.AiException) {
                addBubble("AI: ${e.message}", fromUser = false)
            } catch (e: Exception) {
                addBubble("AI: something went wrong — check Settings.", fromUser = false)
            } finally {
                aiBusy = false
                findViewById<TextView>(R.id.chat_send).text = "Ask"
            }
        }
    }

    private fun startVoice() {
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Voice input isn't available — please type.", Toast.LENGTH_SHORT).show()
            return
        }
        val sr = android.speech.SpeechRecognizer.createSpeechRecognizer(this)
        sr.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onResults(results: Bundle) {
                val text = results.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!text.isNullOrBlank()) {
                    chatInput.setText(text)
                    sendChat()
                }
                sr.destroy()
            }

            override fun onError(error: Int) {
                Toast.makeText(this@MainActivity, "Didn't catch that — try again.", Toast.LENGTH_SHORT).show()
                sr.destroy()
            }

            override fun onReadyForSpeech(p0: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(p0: Float) {}
            override fun onBufferReceived(p0: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p0: Bundle?) {}
            override fun onEvent(p0: Int, p1: Bundle?) {}
        })
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Ask about your documents")
        }
        sr.startListening(intent)
    }

    // ---------------------------------------------------------- themed dialogs

    private fun themedDialog(
        title: String,
        message: String? = null,
        inputView: EditText? = null,
        positive: String,
        onPositive: () -> Unit
    ) {
        val p = ThemeManager.current(this)
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        root.addView(
            TextView(this).apply {
                text = title
                textSize = 18f
                setTextColor(p.text)
                setTypeface(typeface, Typeface.BOLD)
            }
        )
        message?.let {
            root.addView(
                TextView(this).apply {
                    text = it
                    textSize = 14f
                    setTextColor(p.text2)
                    setPadding(0, (10 * d).toInt(), 0, 0)
                }
            )
        }
        inputView?.let {
            it.setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            it.backgroundTintList = csl(p.soft)
            it.setTextColor(p.text)
            it.setHintTextColor(p.text2)
            root.addView(it)
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * d).toInt() }.let { lp -> it.layoutParams = lp }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, pad, 0, 0)
        }
        val dialog = AlertDialog.Builder(this).create()
        buttons.addView(
            TextView(this).apply {
                text = "Cancel"
                textSize = 14f
                setTextColor(p.text2)
                setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
                setOnClickListener { dialog.dismiss() }
            }
        )
        buttons.addView(
            TextView(this).apply {
                text = positive
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(p.onAccent)
                background = getDrawable(R.drawable.bg_pill_primary)
                backgroundTintList = csl(p.accent)
                setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (10 * d).toInt() }
                setOnClickListener {
                    dialog.dismiss()
                    onPositive()
                }
            }
        )
        root.addView(buttons)
        dialog.setView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 28 * d
                setColor(p.card)
            }
        )
    }

    // ------------------------------------------------------------------ tabs

    private fun showTab(home: Boolean) {
        homeShown = home
        homeContainer.visibility = if (home) View.VISIBLE else View.GONE
        libraryContainer.visibility = if (home) View.GONE else View.VISIBLE
        styleTabs()
        if (!home) renderLibrary()
    }

    // ------------------------------------------------------------------ chip

    private fun updateChip(text: String?) {
        val p = ThemeManager.current(this)
        if (text.isNullOrBlank()) {
            siteChip.visibility = View.GONE
            return
        }
        val parsed = ScribdUrl.parse(text)
        if (parsed == null) {
            siteChip.text = " Not a supported link yet "
            siteChip.backgroundTintList = csl(p.errBg)
            siteChip.setTextColor(p.errText)
        } else {
            siteChip.text = if (parsed.site == ScribdUrl.Site.SCRIBD) {
                " ✓ Scribd document "
            } else {
                " ✓ Studocu document "
            }
            siteChip.backgroundTintList = csl(p.accent)
            siteChip.setTextColor(p.onAccent)
        }
        siteChip.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- intents

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val text: String = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return

        // Debug/testing hook: inject a human-earned Studocu session.
        if (text.startsWith("SETCOOKIE ")) {
            val cookieString = text.removePrefix("SETCOOKIE ").trim()
            prefs.edit().putString("studocu_cookies", cookieString).apply()
            Toast.makeText(this, "Studocu session saved ✓", Toast.LENGTH_SHORT).show()
            return
        }

        val parsed = ScribdUrl.findInText(text)
        if (parsed != null) {
            urlField.setText(text.trim())
            startDownload()
        } else {
            setStatus("That link isn't a Scribd or Studocu document link.", error = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_DRIVE) {
            val treeUri = data?.data
            if (resultCode == RESULT_OK && treeUri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (e: SecurityException) {
                    // Some providers don't support persistence; session grant still works.
                }
                prefs.edit()
                    .putString(PREF_DRIVE_TREE, treeUri.toString())
                    .putBoolean(PREF_DRIVE_ENABLED, true)
                    .apply()
                driveSwitch.isChecked = true
                driveStatus.text = getString(R.string.drive_ready)
                Toast.makeText(this, "Drive folder set up ✓", Toast.LENGTH_SHORT).show()
            } else {
                driveSwitch.isChecked = false
            }
        }
    }

    private fun restoreDriveState() {
        val enabled = prefs.getBoolean(PREF_DRIVE_ENABLED, false)
        val tree = prefs.getString(PREF_DRIVE_TREE, null)
        driveSwitch.isChecked = enabled && tree != null
        driveStatus.text = if (enabled && tree != null) {
            getString(R.string.drive_ready)
        } else {
            getString(R.string.drive_not_setup)
        }
    }

    // -------------------------------------------------------------- download

    private fun startDownload() {
        if (busy) return
        val input = urlField.text.toString()
        val info = ScribdUrl.parse(input)
        if (info == null) {
            setStatus("That doesn't look like a Scribd or Studocu document link.", error = true)
            return
        }

        busy = true
        lastUri = null
        downloadButton.isEnabled = false
        urlField.isEnabled = false
        resultButtons.visibility = View.GONE
        progress.visibility = View.VISIBLE
        progress.progress = 0
        setStatus("Starting…")

        lifecycleScope.launch {
            try {
                val result = engine.download(
                    info,
                    onProgress = { pct, msg ->
                        runOnUiThread {
                            progress.progress = pct
                            setStatus(msg)
                        }
                    },
                    onChallenge = { visible ->
                        runOnUiThread {
                            homeContainer.visibility =
                                if (visible) View.INVISIBLE else View.VISIBLE
                            if (visible) {
                                setStatus(
                                    "Studocu is checking the browser — " +
                                        "if it asks, tap the verification button."
                                )
                            }
                        }
                    }
                )
                lastUri = result.uri
                val lockedNote =
                    if (result.lockedPages > 0) ", ${result.lockedPages} Premium pages skipped" else ""
                setStatus(
                    "Saved to Downloads: ${result.displayName}\n" +
                        "(${result.pageCount} pages$lockedNote)",
                    ok = true
                )
                resultButtons.visibility = View.VISIBLE

                val item = HistoryItem(
                    id = "${System.currentTimeMillis()}",
                    name = result.displayName,
                    site = info.site.name.lowercase(),
                    pages = result.pageCount,
                    locked = result.lockedPages,
                    dateMs = System.currentTimeMillis(),
                    sizeBytes = querySize(result.uri),
                    uri = result.uri.toString()
                )
                history.add(item)
                renderRecents()
                if (prefs.getBoolean(PREF_DRIVE_ENABLED, false)) {
                    copyToDrive(item)
                }
            } catch (e: DownloadEngine.DownloadException) {
                setStatus(e.message ?: "Something went wrong.", error = true)
            } catch (e: Exception) {
                setStatus("Something went wrong. Check your connection and try again.", error = true)
            } finally {
                busy = false
                downloadButton.isEnabled = true
                urlField.isEnabled = true
                progress.visibility = View.GONE
            }
        }
    }

    private fun querySize(uri: Uri): Long = try {
        contentResolver.query(uri, arrayOf(ProviderColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            } ?: 0L
    } catch (e: Exception) {
        0L
    }

    // ----------------------------------------------------------------- Drive

    private fun copyToDrive(item: HistoryItem) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val treeStr = prefs.getString(PREF_DRIVE_TREE, null) ?: return@launch
                val tree = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(treeStr))
                    ?: return@launch

                val doc = tree.createFile("application/pdf", item.name)
                if (doc != null) {
                    contentResolver.openInputStream(Uri.parse(item.uri))?.use { input ->
                        contentResolver.openOutputStream(doc.uri)?.use { output ->
                            input.copyTo(output)
                        }
                    }
                }

                tree.listFiles().firstOrNull { it.name == LIBRARY_BACKUP_NAME }?.delete()
                val backup = tree.createFile("application/json", LIBRARY_BACKUP_NAME)
                if (backup != null) {
                    contentResolver.openOutputStream(backup.uri)?.use { out ->
                        out.write(historyJson().toByteArray())
                    }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Also saved to Drive ✓", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Drive copy failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun historyJson(): String {
        val items = history.load()
        val sb = StringBuilder("[")
        for ((i, it) in items.withIndex()) {
            if (i > 0) sb.append(",")
            sb.append("{\"name\":").append(JSONObject.quote(it.name))
                .append(",\"site\":").append(JSONObject.quote(it.site))
                .append(",\"pages\":").append(it.pages)
                .append(",\"locked\":").append(it.locked)
                .append(",\"date\":").append(it.dateMs)
                .append(",\"uri\":").append(JSONObject.quote(it.uri))
                .append("}")
        }
        sb.append("]")
        return sb.toString()
    }

    // --------------------------------------------------------------- lists

    private fun renderRecents() {
        val p = ThemeManager.current(this)
        recentsList.removeAllViews()
        val items = history.load().take(3)
        recentsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        val fmt = SimpleDateFormat("MMM d", Locale.getDefault())
        for (item in items) {
            val row = layoutInflater.inflate(R.layout.item_recent, recentsList, false) as LinearLayout
            row.backgroundTintList = csl(p.card)
            row.findViewById<TextView>(R.id.recent_name).apply {
                text = item.name.removeSuffix(".pdf")
                setTextColor(p.text)
            }
            row.findViewById<TextView>(R.id.recent_meta).apply {
                text = "${item.pages} pages · ${fmt.format(item.dateMs)}"
                setTextColor(p.text2)
            }
            row.setOnClickListener { openPdf(Uri.parse(item.uri)) }
            row.findViewById<TextView>(R.id.recent_open).apply {
                backgroundTintList = csl(p.primary)
                setTextColor(p.onPrimary)
                setOnClickListener { openPdf(Uri.parse(item.uri)) }
            }
            recentsList.addView(row)
        }
    }

    private fun renderLibrary() {
        val p = ThemeManager.current(this)
        // Keep the title (0), subtitle (1) and the empty-state view (2).
        while (libraryList.childCount > 3) {
            libraryList.removeViewAt(3)
        }
        val items = history.load()
        libraryEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        librarySubtitle.text =
            if (items.isEmpty()) "All your downloads" else "${items.size} documents"
        val fmt = SimpleDateFormat("MMM d · h:mm a", Locale.getDefault())

        for (item in items) {
            val card = layoutInflater.inflate(R.layout.item_history, libraryList, false) as LinearLayout
            card.backgroundTintList = csl(p.card)
            val isScribd = item.site.equals("scribd", ignoreCase = true)
            val badge = card.findViewById<TextView>(R.id.item_badge)
            badge.text = if (isScribd) "SCRIBD" else "STUDOCU"
            if (isScribd) {
                badge.backgroundTintList = csl(p.primary)
                badge.setTextColor(p.onPrimary)
            } else {
                badge.backgroundTintList = csl(p.accent)
                badge.setTextColor(p.onAccent)
            }
            card.findViewById<TextView>(R.id.item_name).apply {
                text = item.name.removeSuffix(".pdf")
                setTextColor(p.text)
            }
            val lockedNote = if (item.locked > 0) " · ${item.locked} locked" else ""
            val sizeNote =
                if (item.sizeBytes > 0) " · ${formatSize(item.sizeBytes)}" else ""
            card.findViewById<TextView>(R.id.item_meta).apply {
                text = "${item.pages} pages$lockedNote · ${fmt.format(item.dateMs)}$sizeNote"
                setTextColor(p.text2)
            }
            card.findViewById<TextView>(R.id.item_open).apply {
                backgroundTintList = csl(p.primary)
                setTextColor(p.onPrimary)
            }
            card.findViewById<TextView>(R.id.item_share).apply {
                backgroundTintList = csl(p.soft)
                setTextColor(p.onSoft)
            }
            card.findViewById<TextView>(R.id.item_rename).apply {
                backgroundTintList = csl(p.soft)
                setTextColor(p.onSoft)
            }
            card.findViewById<TextView>(R.id.item_delete).apply {
                backgroundTintList = csl(p.soft)
                setTextColor(p.errText)
            }

            card.findViewById<TextView>(R.id.item_open).setOnClickListener {
                openPdf(Uri.parse(item.uri))
            }
            card.findViewById<TextView>(R.id.item_share).setOnClickListener {
                sharePdf(Uri.parse(item.uri))
            }
            card.findViewById<TextView>(R.id.item_rename).setOnClickListener { renameItem(item) }
            card.findViewById<TextView>(R.id.item_delete).setOnClickListener { deleteItem(item) }
            libraryList.addView(card)
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576f)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    private fun renameItem(item: HistoryItem) {
        val input = EditText(this)
        input.setText(item.name.removeSuffix(".pdf"))
        themedDialog("Rename", inputView = input, positive = "Save") {
            val newName = input.text.toString().trim()
            if (newName.isEmpty()) return@themedDialog
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$newName.pdf")
                }
                contentResolver.update(Uri.parse(item.uri), values, null, null)
            } catch (e: Exception) {
                Toast.makeText(this, "Couldn't rename the file", Toast.LENGTH_SHORT).show()
            }
            history.update(item.copy(name = "$newName.pdf"))
            renderLibrary()
            renderRecents()
        }
    }

    private fun deleteItem(item: HistoryItem) {
        themedDialog(
            "Delete?",
            "\"${item.name.removeSuffix(".pdf")}\" will be removed from Downloads and the library.",
            positive = "Delete"
        ) {
            try {
                contentResolver.delete(Uri.parse(item.uri), null, null)
            } catch (e: Exception) {
                // File already gone — still remove the history entry.
            }
            history.remove(item.id)
            renderLibrary()
            renderRecents()
            Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------ open/share

    private fun openPdf(uri: Uri?) {
        if (uri == null) return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "No PDF viewer installed.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sharePdf(uri: Uri?) {
        if (uri == null) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share PDF"))
    }

    private fun setStatus(msg: String, error: Boolean = false, ok: Boolean = false) {
        val p = ThemeManager.current(this)
        status.text = msg
        status.setTextColor(if (error) p.errText else p.text)
    }
}
