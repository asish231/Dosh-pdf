package com.asish.scribdsaver

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.regex.Pattern

/**
 * Port of the extension's lib/url.js: parses Scribd AND Studocu document
 * links. Pure JVM — unit-testable without Android.
 */
object ScribdUrl {

    enum class Site { SCRIBD, STUDOCU }

    data class Parsed(
        val site: Site,
        val docId: String,
        val slug: String,
        val secretPassword: String?,
        /** The URL the engine loads: Scribd embed viewer, or the Studocu page itself. */
        val openUrl: String,
        val baseName: String
    )

    // ---- Scribd -----------------------------------------------------------
    private val scribdPath = Pattern.compile(
        "^/(?:mobile/)?(?:document|doc|presentation|embeds|fullscreen|read-document)/(\\d+)(?:/([^/?#]*))?",
        Pattern.CASE_INSENSITIVE
    )

    // ---- Studocu ----------------------------------------------------------
    private val studocuDomains = listOf("studocu.com", "studocu.vn", "studocu.id")

    private val studocuPath = Pattern.compile(
        "^/(?:[a-z]{2}(?:-[a-z]{2})?/|row/)?(?:document|documento|dokument|tai-lieu|dokumen)/(?:[^/]+/)*?([^/]+)/(\\d+)/?$",
        Pattern.CASE_INSENSITIVE
    )

    private val sanitizePattern = Pattern.compile("[<>:\"/\\\\|?*\\x00-\\x1F]")

    private val textLinkRegex = Pattern.compile(
        "https?://[\\w.-]*\\.?(?:scribd\\.com|studocu\\.(?:com|vn|id))/[^\\s\"'<>]+" +
            "|(?:^|(?<![\\w.-]))(?:scribd\\.com|studocu\\.(?:com|vn|id))/[^\\s\"'<>]+",
        Pattern.CASE_INSENSITIVE
    )

    fun isScribdHost(host: String?): Boolean {
        val h = (host ?: "").lowercase().trimEnd('.')
        return h == "scribd.com" || h.endsWith(".scribd.com")
    }

    fun isStudocuHost(host: String?): Boolean {
        val h = (host ?: "").lowercase().trimEnd('.')
        return studocuDomains.any { h == it || h.endsWith(".$it") }
    }

    fun sanitizeFilename(name: String): String {
        val cleaned = sanitizePattern.matcher(name).replaceAll("_").trim(' ', '.')
        return cleaned.ifEmpty { "scribd_document" }
    }

    /** Parse any supported document link (Scribd or Studocu); null if neither. */
    fun parse(input: String): Parsed? {
        return parseScribd(input) ?: parseStudocu(input)
    }

    private fun toUri(input: String): URI? {
        var url = input.trim()
        if (url.isEmpty()) return null
        if (!Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(url)) {
            url = "https://$url"
        }
        url = url.replace(" ", "%20")
        return try {
            val uri = URI(url)
            val scheme = (uri.scheme ?: "").lowercase()
            if (scheme != "http" && scheme != "https") null else uri
        } catch (e: Exception) {
            null
        }
    }

    private fun parseScribd(input: String): Parsed? {
        val uri = toUri(input) ?: return null
        if (!isScribdHost(uri.host)) return null
        val m = scribdPath.matcher(uri.path ?: "")
        if (!m.find()) return null
        val docId = m.group(1)
        var slug = m.group(2) ?: ""
        if (slug.equals("content", ignoreCase = true)) slug = ""
        slug = urlDecode(slug)
        val secret = queryParam(uri.rawQuery, "secret_password")
        val openUrl = StringBuilder()
            .append("https://www.scribd.com/embeds/")
            .append(docId)
            .append("/content")
        if (secret != null) {
            openUrl
                .append("?secret_password=")
                .append(URLEncoder.encode(secret, "UTF-8").replace("+", "%20"))
        }
        return Parsed(
            site = Site.SCRIBD,
            docId = docId,
            slug = slug,
            secretPassword = secret,
            openUrl = openUrl.toString(),
            baseName = sanitizeFilename(slug.ifEmpty { docId })
        )
    }

    private fun parseStudocu(input: String): Parsed? {
        val uri = toUri(input) ?: return null
        if (!isStudocuHost(uri.host)) return null
        val m = studocuPath.matcher(uri.path ?: "")
        if (!m.find()) return null
        val slug = urlDecode(m.group(1))
        val docId = m.group(2)
        val host = (uri.host ?: "").lowercase()
        val openUrl = "https://$host${uri.path}"
        return Parsed(
            site = Site.STUDOCU,
            docId = docId,
            slug = slug,
            secretPassword = null,
            openUrl = openUrl,
            baseName = sanitizeFilename(slug.ifEmpty { docId })
        )
    }

    /** Find the first supported document link inside arbitrary shared text. */
    fun findInText(text: String?): Parsed? {
        if (text.isNullOrBlank()) return null
        val m = textLinkRegex.matcher(text)
        if (!m.find()) return null
        return parse(m.group().trimEnd('.', ',', ')'))
    }

    private fun urlDecode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (e: Exception) {
        value
    }

    private fun queryParam(rawQuery: String?, name: String): String? {
        if (rawQuery.isNullOrEmpty()) return null
        for (pair in rawQuery.split("&")) {
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            if (key == name) {
                val value = if (idx >= 0) pair.substring(idx + 1) else ""
                return urlDecode(value)
            }
        }
        return null
    }
}
