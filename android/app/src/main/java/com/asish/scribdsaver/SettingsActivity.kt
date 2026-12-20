package com.asish.scribdsaver

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var providerRow: LinearLayout
    private lateinit var baseUrlInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var keyStatus: TextView
    private lateinit var modelsRow: LinearLayout
    private lateinit var modelLabel: TextView
    private var keyJob: kotlinx.coroutines.Job? = null
    private var modelJob: kotlinx.coroutines.Job? = null
    private var workingModels = listOf<String>()
    private var barsTop = 0
    private var barsBottom = 0

    private val prefs by lazy { getSharedPreferences("scribdsaver", MODE_PRIVATE) }

    override fun attachBaseContext(base: Context) {
        val scale = base.getSharedPreferences("scribdsaver", Context.MODE_PRIVATE)
            .getFloat("font_scale", 1.0f)
        if (scale == 1.0f) {
            super.attachBaseContext(base)
            return
        }
        val config = Configuration(base.resources.configuration)
        config.fontScale = scale
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    private fun csl(c: Int) = ColorStateList.valueOf(c)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = if (bold) 17f else 14f
            setTextColor(ThemeManager.current(this@SettingsActivity).let { if (bold) it.text else it.text2 })
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun card(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_card_clay)
            backgroundTintList = csl(ThemeManager.current(this@SettingsActivity).card)
            elevation = 4 * resources.displayMetrics.density
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

    private fun pill(text: String, selected: Boolean, onClick: () -> Unit): TextView {
        val p = ThemeManager.current(this)
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            background = getDrawable(R.drawable.bg_pill_primary)
            backgroundTintList = csl(if (selected) p.primary else p.soft)
            setTextColor(if (selected) p.onPrimary else p.onSoft)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }
    }

    private fun field(hint: String, value: String, secret: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 13f
            setTextColor(ThemeManager.current(this@SettingsActivity).text)
            setHintTextColor(ThemeManager.current(this@SettingsActivity).text2)
            backgroundTintList = csl(ThemeManager.current(this@SettingsActivity).soft)
            maxLines = 1
            if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = ThemeManager.current(this)
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg

        val rootScroll = ScrollView(this).apply { setBackgroundColor(p.bg) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        rootScroll.addView(root)

        // Edge-to-edge: keep content below the status bar and above the
        // navigation bar / on-screen keyboard (same pattern as MainActivity).
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { _, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            barsTop = bars.top
            barsBottom = bars.bottom
            rootScroll.setPadding(0, barsTop, 0, barsBottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        rootScroll.viewTreeObserver.addOnGlobalLayoutListener {
            val r = android.graphics.Rect()
            rootScroll.getWindowVisibleDisplayFrame(r)
            if (rootScroll.height > 0) {
                val imePad = (rootScroll.height - r.bottom).coerceAtLeast(barsBottom)
                if (rootScroll.paddingBottom != imePad) {
                    rootScroll.setPadding(0, barsTop, 0, imePad)
                }
            }
        }

        // Header
        root.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                addView(
                    TextView(this@SettingsActivity).apply {
                        text = "✕"
                        textSize = 16f
                        setTextColor(p.text)
                        background = getDrawable(R.drawable.bg_pill_soft)
                        backgroundTintList = csl(p.soft)
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, 0)
                        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                        setOnClickListener { finish() }
                    }
                )
                addView(
                    label("  Settings", bold = true).apply {
                        textSize = 22f
                    }
                )
            }.also { it.setPadding(0, 0, 0, dp(14)) }
        )

        // ---------- Appearance card ----------
        val appearance = card()
        appearance.addView(label("Appearance", bold = true).apply { textSize = 16f })

        val darkRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        darkRow.addView(
            label("Dark mode").apply {
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        val darkSwitch = android.widget.Switch(this).apply {
            isChecked = ThemeManager.isDark(this@SettingsActivity)
        }
        darkSwitch.setOnCheckedChangeListener { _, checked ->
            ThemeManager.setDark(this, checked)
            Toast.makeText(this, "Theme saved", Toast.LENGTH_SHORT).show()
            recreate()
        }
        darkRow.addView(darkSwitch)
        appearance.addView(darkRow)

        appearance.addView(label("Font size").apply { setPadding(0, dp(14), 0, dp(6)) })
        val fontRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val currentScale = prefs.getFloat("font_scale", 1.0f)
        listOf("Small" to 0.9f, "Medium" to 1.0f, "Large" to 1.15f).forEach { (name, scale) ->
            fontRow.addView(
                pill(name, currentScale == scale) {
                    prefs.edit().putFloat("font_scale", scale).apply()
                    Toast.makeText(this, "Restart app to apply", Toast.LENGTH_SHORT).show()
                    recreate()
                }
            )
        }
        appearance.addView(fontRow)
        root.addView(appearance)

        // ---------- AI card ----------
        val ai = card()
        ai.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    android.widget.ImageView(this@SettingsActivity).apply {
                        setImageResource(R.drawable.ic_gemini)
                        setColorFilter(p.accentText)
                        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                    }
                )
                addView(label("  AI", bold = true).apply { textSize = 16f })
            }
        )
        ai.addView(
            label(
                "Choose a provider, paste its API key, then Test. " +
                    "Voice input works without any key."
            ).apply { setPadding(0, dp(4), 0, dp(10)) }
        )

        ai.addView(label("Provider"))
        providerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val currentProvider = AiConfig.provider(this)
        listOf("Gemini" to "gemini", "Mistral" to "mistral", "Custom" to "custom").forEach { (name, id) ->
            providerRow.addView(
                pill(name, currentProvider == id) {
                    prefs.edit().putString("ai_provider", id).apply()
                    baseUrlInput.visibility = if (id == "custom") View.VISIBLE else View.GONE
                    refreshPills(id)
                }
            )
        }
        ai.addView(providerRow)

        ai.addView(label("API key").apply { setPadding(0, dp(12), 0, dp(4)) })
        keyInput = field("Paste the API key here", AiConfig.key(this))
        keyInput.doAfterChange {
            prefs.edit().putString("ai_key", it).apply()
            autoTestKey()
        }
        ai.addView(keyInput)
        keyStatus = label("Type or paste a key — it is tested automatically.")
        keyStatus.textSize = 12f
        keyStatus.setPadding(0, dp(4), 0, 0)
        ai.addView(keyStatus)

        ai.addView(label("Model").apply { setPadding(0, dp(10), 0, dp(4)) })
        modelLabel = label("Current: ${AiConfig.model(this)}")
        modelLabel.textSize = 12f
        modelLabel.setPadding(0, dp(2), 0, dp(6))
        ai.addView(modelLabel)
        modelsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ai.addView(modelsRow)
        refreshModelPills()
        ai.addView(
            LinearLayout(this).apply {
                setPadding(0, dp(8), 0, 0)
                addView(pill("Check available models", true) { checkModels() })
            }
        )

        ai.addView(label("Web address (for Custom provider)").apply {
            setPadding(0, dp(10), 0, dp(4))
            visibility = if (currentProvider == "custom") View.VISIBLE else View.GONE
        })
        baseUrlInput = field("https://provider.example.com/v1", AiConfig.baseUrl(this))
        baseUrlInput.doAfterChange { prefs.edit().putString("ai_base_url", it).apply() }
        baseUrlInput.visibility = if (currentProvider == "custom") View.VISIBLE else View.GONE
        ai.addView(baseUrlInput)

        val aloudRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        aloudRow.addView(
            label("Read answers aloud").apply {
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        val aloudSwitch = android.widget.Switch(this).apply {
            isChecked = AiConfig.readAloud(this@SettingsActivity)
        }
        aloudSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("ai_read_aloud", checked).apply()
        }
        aloudRow.addView(aloudSwitch)
        ai.addView(aloudRow)

        ai.addView(
            LinearLayout(this).apply {
                setPadding(0, dp(16), 0, 0)
                addView(pill("Test AI connection", true) {
                    testConnection()
                })
            }
        )
        root.addView(ai)

        // ---------- Drive card ----------
        val driveCard = card()
        driveCard.addView(label("Google Drive", bold = true).apply { textSize = 16f })
        val driveOn = prefs.getBoolean("drive_enabled", false) &&
            !prefs.getString("drive_tree_uri", null).isNullOrEmpty()
        driveCard.addView(
            label(
                if (driveOn) "Every new download is saved to Drive automatically."
                else "Turn on 'Save copies to Drive' on the Home screen first."
            ).apply { setPadding(0, dp(6), 0, dp(10)) }
        )
        driveCard.addView(
            LinearLayout(this).apply {
                addView(pill("Back up all files now", true) { backupAll() })
            }
        )
        root.addView(driveCard)

        // ---------- About ----------
        val about = card()
        about.addView(
            label("Scribd Saver v3.0 — saves Scribd & Studocu documents as PDF, with an AI study assistant.")
        )
        root.addView(about)

        setContentView(rootScroll)
    }

    private fun EditText.doAfterChange(save: (String) -> Unit) {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = save(s?.toString() ?: "")
            override fun beforeTextChanged(p0: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(p0: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun refreshPills(selectedId: String) {
        val p = ThemeManager.current(this)
        val ids = listOf("gemini", "mistral", "custom")
        providerRow.removeAllViews()
        listOf("Gemini" to "gemini", "Mistral" to "mistral", "Custom" to "custom").forEach { (name, id) ->
            providerRow.addView(
                pill(name, selectedId == id) {
                    prefs.edit().putString("ai_provider", id).apply()
                    baseUrlInput.visibility = if (id == "custom") View.VISIBLE else View.GONE
                    refreshPills(id)
                }
            )
        }
    }

    private fun autoTestKey() {
        keyJob?.cancel()
        keyJob = lifecycleScope.launch {
            val p = ThemeManager.current(this@SettingsActivity)
            keyStatus.text = "Checking key…"
            keyStatus.setTextColor(p.text2)
            kotlinx.coroutines.delay(800)
            try {
                AiConfig.chat(this@SettingsActivity, listOf("user" to "Reply with exactly: OK"))
                keyStatus.text = "Key works ✓"
                keyStatus.setTextColor(p.text2)
            } catch (e: AiConfig.AiException) {
                keyStatus.text = "Key issue: ${e.message?.take(110)}"
                keyStatus.setTextColor(p.errText)
            }
        }
    }

    private fun checkModels() {
        val p = ThemeManager.current(this)
        modelJob?.cancel()
        modelsRow.removeAllViews()
        modelsRow.addView(label("Checking which models answer…").apply { textSize = 12f })
        modelJob = lifecycleScope.launch {
            val candidates = listOf(
                "gemini-4-helium",
                "gemini-helium",
                "gemini-3.8-flash",
                "gemini-flash-latest",
                "gemini-3.5-flash"
            )
            val working = mutableListOf<String>()
            modelsRow.removeAllViews()
            for (m in candidates) {
                val ok = try {
                    AiConfig.chat(
                        this@SettingsActivity,
                        listOf("user" to "Reply with exactly: OK"),
                        modelOverride = m
                    )
                    true
                } catch (e: Exception) {
                    false
                }
                if (ok) working.add(m)
                val pillText = if (ok) m else "✗ $m"
                val pv = pill(pillText, ok && AiConfig.model(this@SettingsActivity) == m) {
                    if (ok) {
                        prefs.edit().putString("ai_model", m).apply()
                        modelLabel.text = "Current: $m"
                        refreshModelPills()
                    }
                }
                if (!ok) pv.setTextColor(p.text2)
                withContext(kotlinx.coroutines.Dispatchers.Main) { modelsRow.addView(pv) }
            }
            workingModels = working
            AiConfig.setWorkingModels(this@SettingsActivity, working)
            if (working.isEmpty()) {
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    modelsRow.addView(
                        label("No models answered — check the key and billing.").apply { textSize = 12f }
                    )
                }
            } else if (AiConfig.model(this@SettingsActivity) !in working) {
                // Only working models are options in the chat.
                prefs.edit().putString("ai_model", working.first()).apply()
                modelLabel.text = "Current: ${working.first()}"
                refreshModelPills()
            }
        }
    }

    private fun refreshModelPills() {
        val p = ThemeManager.current(this)
        modelsRow.removeAllViews()
        if (workingModels.isEmpty()) {
            modelsRow.addView(
                label("Tap 'Check available models' to test them.").apply { textSize = 12f }
            )
            return
        }
        for (m in workingModels) {
            modelsRow.addView(
                pill(m, AiConfig.model(this) == m) {
                    prefs.edit().putString("ai_model", m).apply()
                    modelLabel.text = "Current: $m"
                    refreshModelPills()
                }
            )
        }
    }

    private fun backupAll() {
        val treeStr = prefs.getString("drive_tree_uri", null)
        if (treeStr == null || !prefs.getBoolean("drive_enabled", false)) {
            Toast.makeText(this, "Set up Drive on the Home screen first", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            Toast.makeText(this@SettingsActivity, "Backing up…", Toast.LENGTH_SHORT).show()
            val count = withContext(kotlinx.coroutines.Dispatchers.IO) {
                var n = 0
                try {
                    val tree = DocumentFile.fromTreeUri(
                        this@SettingsActivity, Uri.parse(treeStr)
                    ) ?: return@withContext 0
                    val store = HistoryStore(this@SettingsActivity)
                    for (item in store.load()) {
                        try {
                            val doc = tree.createFile("application/pdf", item.name)
                            if (doc != null) {
                                contentResolver.openInputStream(Uri.parse(item.uri))?.use { input ->
                                    contentResolver.openOutputStream(doc.uri)?.use { input.copyTo(it) }
                                }
                                n++
                            }
                        } catch (e: Exception) {
                            // skip this file
                        }
                    }
                    n
                } catch (e: Exception) {
                    n
                }
            }
            Toast.makeText(this@SettingsActivity, "$count files backed up to Drive ✓", Toast.LENGTH_LONG).show()
        }
    }

    private fun testConnection() {
        Toast.makeText(this, "Testing…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val reply = AiConfig.chat(
                    this@SettingsActivity,
                    listOf("user" to "Reply with exactly: OK")
                )
                Toast.makeText(this@SettingsActivity, "AI connected ✓ ($reply)", Toast.LENGTH_LONG).show()
            } catch (e: AiConfig.AiException) {
                Toast.makeText(this@SettingsActivity, "AI: ${e.message}", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "AI: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
