package com.asish.scribdsaver

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * AI provider configuration + OpenAI-compatible chat calls.
 * Providers: Gemini (default), Mistral, or any custom base URL.
 * Voice input uses on-device speech recognition (no key needed).
 */
object AiConfig {

    // Paste your own Gemini API key in Settings -> AI. Get one free at aistudio.google.com
    const val DEFAULT_KEY = ""

    class AiException(message: String) : Exception(message)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("scribdsaver", Context.MODE_PRIVATE)

    fun provider(ctx: Context): String =
        prefs(ctx).getString("ai_provider", "gemini") ?: "gemini"

    fun key(ctx: Context): String =
        prefs(ctx).getString("ai_key", DEFAULT_KEY) ?: DEFAULT_KEY

    fun model(ctx: Context): String =
        prefs(ctx).getString("ai_model", "gemini-flash-latest") ?: "gemini-flash-latest"

    fun baseUrl(ctx: Context): String =
        prefs(ctx).getString("ai_base_url", "") ?: ""

    fun readAloud(ctx: Context): Boolean = prefs(ctx).getBoolean("ai_read_aloud", false)

    fun setModel(ctx: Context, model: String) {
        prefs(ctx).edit().putString("ai_model", model).apply()
    }

    /** Models that answered the last "Check available models" run. */
    fun workingModels(ctx: Context): List<String> = try {
        val arr = org.json.JSONArray(prefs(ctx).getString("ai_working_models", "[]") ?: "[]")
        (0 until arr.length()).map { arr.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }

    fun setWorkingModels(ctx: Context, models: List<String>) {
        prefs(ctx).edit().putString("ai_working_models", org.json.JSONArray(models).toString()).apply()
    }

    fun endpoint(ctx: Context): String = when (provider(ctx)) {
        "mistral" -> "https://api.mistral.ai/v1/chat/completions"
        "custom" -> {
            var url = baseUrl(ctx).trim()
            if (url.isNotEmpty() && !url.endsWith("/chat/completions")) {
                url = url.trimEnd('/') + "/chat/completions"
            }
            url
        }
        else -> "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    }

    /**
     * messages: list of (role, content). Returns the assistant's reply text.
     * modelOverride lets Settings test a candidate model without saving it.
     * Throws AiException with a human-readable message on failure.
     */
    suspend fun chat(
        ctx: Context,
        messages: List<Pair<String, String>>,
        modelOverride: String? = null
    ): String =
        withContext(Dispatchers.IO) {
            val url = endpoint(ctx)
            if (url.isEmpty()) throw AiException("Set the provider's web address in Settings first.")

            val body = JSONObject().apply {
                put("model", modelOverride ?: model(ctx))
                put(
                    "messages",
                    JSONArray().apply {
                        for ((role, content) in messages) {
                            put(JSONObject().put("role", role).put("content", content))
                        }
                    }
                )
                put("max_tokens", 1024)
            }

            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 30_000
                    readTimeout = 60_000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${key(ctx)}")
                    doOutput = true
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""

                if (code !in 200..299) {
                    val msg = try {
                        JSONObject(text).getJSONObject("error").getString("message")
                    } catch (e: Exception) {
                        try {
                            JSONArray(text).getJSONObject(0).getJSONObject("error").getString("message")
                        } catch (e2: Exception) {
                            "HTTP $code"
                        }
                    }
                    throw AiException(msg)
                }

                try {
                    JSONObject(text).getJSONArray("choices")
                        .getJSONObject(0).getJSONObject("message").getString("content")
                } catch (e: Exception) {
                    throw AiException("Unexpected reply from the AI provider.")
                }
            } catch (e: AiException) {
                throw e
            } catch (e: Exception) {
                throw AiException("Could not reach the AI provider: ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
}
