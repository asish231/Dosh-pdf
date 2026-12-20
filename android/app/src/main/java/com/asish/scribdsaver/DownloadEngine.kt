package com.asish.scribdsaver

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Port of scribd-downloader.py's download pipeline (L2939) to Android WebView:
 * embed URL -> ready check -> hide cookie banners -> load ALL pages via
 * docManager (scroll fallback) -> isolate each page (CSS from L2445, adapted
 * from @media print to screen) -> bitmap capture -> PdfDocument -> Downloads.
 */
class DownloadEngine(private val context: Context, private val webView: WebView) {

    data class Success(
        val uri: Uri,
        val displayName: String,
        val pageCount: Int,
        val totalPages: Int = pageCount,
        val lockedPages: Int = 0
    )
    class DownloadException(message: String) : Exception(message)

    companion object {
        private const val TAG = "ScribdSaver"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36"
        private const val READY_TIMEOUT_MS = 90_000L
        private const val LOAD_TIMEOUT_MS = 150_000L
        private const val MAX_CAPTURE_SIDE = 2200
    }

    private val main = Dispatchers.Main

    // ------------------------------------------------------------------ API

    suspend fun download(
        info: ScribdUrl.Parsed,
        onProgress: (percent: Int, message: String) -> Unit,
        onChallenge: (visible: Boolean) -> Unit = {}
    ): Success {
        configure()
        return try {
            when (info.site) {
                ScribdUrl.Site.SCRIBD -> downloadScribd(info, onProgress)
                ScribdUrl.Site.STUDOCU -> downloadStudocu(info, onProgress, onChallenge)
            }
        } finally {
            // Reset for the next download: clear stale DOM and view size.
            withContext(main) {
                webView.layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
                webView.loadUrl("about:blank")
            }
        }
    }

    // ------------------------------------------------------------------ Scribd

    private suspend fun downloadScribd(
        info: ScribdUrl.Parsed,
        onProgress: (percent: Int, message: String) -> Unit
    ): Success {
        onProgress(2, "Opening document…")
        loadAndAwaitReady(info.openUrl)
        js(COOKIE_JS)
        onProgress(8, "Loading pages…")
        ensurePagesLoaded { done, total ->
            onProgress(8 + (4 * done / max(1, total)), "Loading pages $done/$total…")
        }

        val pageCount = queryPageCount()
        Log.i(TAG, "page count = $pageCount")
        if (pageCount <= 0) throw DownloadException(pageCountError())

        val density = context.resources.displayMetrics.density
        Log.i(TAG, "density = $density")

        // Desktop parity: the tool measures pages inside a 1600x2200 window
        // where Scribd renders pages at their natural size. Do the same, then
        // freeze the WebView at the natural page size for all captures.
        resizeTo(1600, 2200, density)
        var natural = isolatePage(0, 1600, 2200)
            ?: throw DownloadException("The document's pages couldn't be measured.")
        if (natural.w >= 1590 || natural.h >= 2190) {
            // Page filled the window; try a bigger window once.
            resizeTo(2400, 3300, density)
            natural = isolatePage(0, 2400, 3300) ?: natural
        }
        Log.i(TAG, "natural page size = ${natural.w}x${natural.h}css")
        val viewW = natural.w
        val viewH = natural.h
        resizeTo(viewW, viewH, density)

        val pdf = PdfDocument()
        var savedPages = 0
        try {
            for (index in 0 until pageCount) {
                val rect = isolatePage(index, viewW, viewH)
                if (rect == null) {
                    Log.w(TAG, "page ${index + 1}: element missing, skipping")
                    continue
                }
                awaitStable()
                val raw = capture(viewW, viewH, density)
                val scaled = downscale(raw, MAX_CAPTURE_SIDE)
                addPdfPage(pdf, scaled, savedPages + 1)
                if (scaled !== raw) raw.recycle()
                savedPages++
                Log.i(TAG, "page ${index + 1}/$pageCount captured ${viewW}x${viewH}css")
                scaled.recycle()
                onProgress(
                    12 + (76 * savedPages / pageCount),
                    "Saving page $savedPages of $pageCount…"
                )
            }
            if (savedPages == 0) throw DownloadException("None of the pages could be captured.")

            cleanupIsolation()
            onProgress(92, "Writing PDF to Downloads…")
            val name = info.baseName + ".pdf"
            val uri = saveToDownloads(pdf, name)
            onProgress(100, "Saved $name — $savedPages pages")
            return Success(uri, name, savedPages)
        } finally {
            pdf.close()
        }
    }

    // ------------------------------------------------------------ WebView glue

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun configure() = withContext(main) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = false
            userAgentString = DESKTOP_UA
        }
        webView.setInitialScale(100)
        webView.setBackgroundColor(Color.WHITE)
        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageStarted(
                view: android.webkit.WebView,
                url: String?,
                favicon: Bitmap?
            ) {
                Log.i(TAG, "onPageStarted: $url")
            }

            override fun onPageFinished(view: android.webkit.WebView, url: String?) {
                Log.i(TAG, "onPageFinished: $url")
            }

            override fun onReceivedError(
                view: android.webkit.WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    Log.e(TAG, "onReceivedError: ${error?.description} code=${error?.errorCode}")
                }
            }

            override fun onReceivedHttpError(
                view: android.webkit.WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true) {
                    Log.e(TAG, "onReceivedHttpError: ${error?.statusCode} ${request.url}")
                }
            }

            override fun onRenderProcessGone(
                view: android.webkit.WebView?,
                detail: android.webkit.RenderProcessGoneDetail?
            ): Boolean {
                Log.e(TAG, "onRenderProcessGone: crashed=${detail?.didCrash()}")
                return true
            }
        }
        Unit
    }

    private suspend fun jsRaw(script: String): String? =
        withContext(main) {
            try {
                withTimeout(10_000) {
                    suspendCancellableCoroutine { cont ->
                        try {
                            webView.evaluateJavascript(script) { result ->
                                Log.d(TAG, "js-> ${result?.take(120)}")
                                cont.resume(result)
                            }
                        } catch (t: Throwable) {
                            cont.resumeWithException(t)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "js eval failed: ${e.message}")
                null
            }
        }

    private fun decode(raw: String?): String? {
        if (raw == null || raw == "null") return null
        if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length - 1)
        }
        return raw
    }

    private suspend fun js(script: String): String? = decode(jsRaw(script))

    private suspend fun jsObj(script: String): JSONObject? {
        val raw = jsRaw(script) ?: return null
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------- load & ready

    private var lastState: JSONObject? = null

    private suspend fun loadAndAwaitReady(embedUrl: String) {
        withContext(main) { webView.loadUrl(embedUrl) }
        val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        var tick = 0
        while (System.currentTimeMillis() < deadline) {
            val st = jsObj(READY_PROBE_JS)
            if (st != null) {
                lastState = st
                if (tick++ % 4 == 0) {
                    Log.i(
                        TAG,
                        "probe: outer=${st.optInt("outer")} managed=${st.optInt("managed")} " +
                            "title='${st.optString("title").take(60)}' url='${st.optString("url").take(80)}'"
                    )
                }
                val pages = max(st.optInt("outer", 0), st.optInt("managed", 0))
                if (pages > 0) {
                    Log.i(TAG, "viewer ready, $pages page(s) visible at first")
                    delay(600)
                    return
                }
            }
            delay(450)
        }
        val st = lastState
        throw DownloadException(
            if (st != null) {
                classifyFailure(st.optString("title", ""), st.optString("body", ""))
            } else {
                "The document didn't load in time. Check your internet connection and try again."
            }
        )
    }

    private fun classifyFailure(title: String, body: String): String {
        val t = ("$title $body").lowercase()
        return when {
            (t.contains("verify") && (t.contains("human") || t.contains("robot"))) ||
                t.contains("are you a human") ->
                "Scribd asked for a human-verification check. Wait a few minutes and try again."
            t.contains("404") || t.contains("not found") ||
                t.contains("no longer available") || t.contains("has been removed") ->
                "This document isn't available — it may have been deleted or made private."
            t.contains("sign in") || t.contains("log in") || t.contains("login") ->
                "This document needs a Scribd account to view, so it can't be downloaded."
            else ->
                "The document didn't load. Check the link and your connection, then try again."
        }
    }

    // ------------------------------------------------------------- page loading

    /** Returns when all pages are loaded. onProgress(loadedSoFar, total). */
    private suspend fun ensurePagesLoaded(onProgress: (Int, Int) -> Unit) {
        js(DOC_LOADER_JS)
        var fallbackStarted = false
        val deadline = System.currentTimeMillis() + LOAD_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val st = jsObj("(function(){return window.__loader || {state:'starting'};})()")
            if (st != null) {
                val state = st.optString("state", "")
                val total = st.optInt("total", 0)
                val loaded = st.optInt("loaded", 0)
                if (total > 0) onProgress(loaded.coerceAtMost(total), total)
                when (state) {
                    "done" -> {
                        val failed = st.optJSONArray("failed")
                        Log.i(TAG, "loader done: $loaded/$total, failed=${failed}")
                        return
                    }
                    "unsupported" -> {
                        if (!fallbackStarted) {
                            Log.w(TAG, "docManager unavailable; scroll fallback")
                            fallbackStarted = true
                            js(SCROLL_LOADER_JS)
                        }
                    }
                }
            }
            delay(300)
        }
        throw DownloadException("The document took too long to load. Check your connection and try again.")
    }

    private suspend fun queryPageCount(): Int =
        js("document.querySelectorAll('.outer_page').length")?.toIntOrNull() ?: 0

    private suspend fun pageCountError(): String {
        val st = lastState
        return if (st != null) {
            classifyFailure(st.optString("title", ""), st.optString("body", ""))
        } else {
            "Couldn't find any pages in this document."
        }
    }

    // ----------------------------------------------------------- page isolation

    private suspend fun isolatePage(index: Int, viewW: Int, viewH: Int): Rect? {
        return jsObj(
            ISOLATE_JS
                .replace("__INDEX__", index.toString())
                .replace("__VW__", viewW.toString())
                .replace("__VH__", viewH.toString())
        )?.let {
            Rect(it.optInt("w", 0), it.optInt("h", 0))
        }
    }

    private data class Rect(val w: Int, val h: Int)

    private suspend fun cleanupIsolation() {
        js(
            "(function(){" +
                "var s=document.getElementById('isolate-style'); if(s) s.remove(); " +
                "document.querySelectorAll('.outer_page').forEach(function(p){" +
                "p.style.removeProperty('display');p.style.removeProperty('position');" +
                "p.style.removeProperty('top');p.style.removeProperty('left');" +
                "p.style.removeProperty('width');p.style.removeProperty('height');" +
                "p.removeAttribute('data-export-target');});" +
                "})()"
        )
    }

    // ---------------------------------------------------------------- capture

    private suspend fun resizeTo(cssW: Int, cssH: Int, density: Float) {
        withContext(main) {
            val lp = webView.layoutParams
            lp.width = (cssW * density).roundToInt()
            lp.height = (cssH * density).roundToInt()
            webView.layoutParams = lp
        }
        delay(450) // layout + paint settle
    }

    /** Wait for fonts + a short settle so the page is fully painted. */
    private suspend fun awaitStable() {
        js(
            "(function(){window.__stable=0;try{" +
                "if(document.fonts&&document.fonts.ready){" +
                "document.fonts.ready.then(function(){setTimeout(function(){window.__stable=1;},350);});" +
                "}else{window.__stable=1;}" +
                "}catch(e){window.__stable=1;}return 'ok';})()"
        )
        val deadline = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < deadline) {
            val v = js("window.__stable")
            if (v == "1") break
            delay(200)
        }
        delay(250)
    }

    private suspend fun capture(cssW: Int, cssH: Int, density: Float): Bitmap =
        withContext(main) {
            val w = (cssW * density).roundToInt().coerceAtLeast(1)
            val h = (cssH * density).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            webView.draw(canvas)
            bmp
        }

    private suspend fun downscale(bmp: Bitmap, maxSide: Int): Bitmap =
        withContext(Dispatchers.Default) {
            val long = max(bmp.width, bmp.height)
            if (long <= maxSide) return@withContext bmp
            val scale = maxSide.toFloat() / long
            Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).roundToInt(),
                (bmp.height * scale).roundToInt(),
                true
            )
        }

    private suspend fun addPdfPage(pdf: PdfDocument, bmp: Bitmap, pageNum: Int) {
        withContext(Dispatchers.Default) {
            val page = pdf.startPage(
                PdfDocument.PageInfo.Builder(bmp.width, bmp.height, pageNum).create()
            )
            page.canvas.drawBitmap(bmp, 0f, 0f, null)
            pdf.finishPage(page)
        }
    }

    // ----------------------------------------------------------------- saving

    private fun saveToDownloads(pdf: PdfDocument, displayName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Scribd Saver")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw DownloadException("Couldn't create the PDF in Downloads.")
        try {
            resolver.openOutputStream(uri)?.use { out -> pdf.writeTo(out) }
                ?: throw DownloadException("Couldn't write the PDF.")
        } catch (e: DownloadException) {
            throw e
        } catch (e: Exception) {
            throw DownloadException("Couldn't write the PDF: ${e.message}")
        }
        return uri
    }

    // -------------------------------------------------------------- JS payloads

    private val READY_PROBE_JS =
        "(function(){try{" +
            "var outer=document.querySelectorAll('.outer_page').length;" +
            "var m=window.docManager;" +
            "var managed=(m&&m.pages)?Object.values(m.pages).filter(Boolean).length:0;" +
            "return {outer:outer,managed:managed," +
            "title:document.title,url:location.href," +
            "body:(document.body?document.body.innerText:'').slice(0,400)};" +
            "}catch(e){return {error:String(e)};}})()"

    private val COOKIE_JS =
        "(function(){" +
            "var clickSels=['[class*=\"cookie\"] [class*=\"close\"]'," +
            "'[class*=\"cookie\"] [class*=\"dismiss\"]'," +
            "'[class*=\"consent\"] [class*=\"close\"]'," +
            "'[class*=\"banner\"] [class*=\"close\"]'," +
            "'button[aria-label=\"Close\"]','[data-dismiss]'];" +
            "clickSels.forEach(function(sel){try{" +
            "document.querySelectorAll(sel).forEach(function(b){b.click();});" +
            "}catch(e){}});" +
            "var rmSels=['[class*=\"cookie\"]','[class*=\"consent\"]'," +
            "'[id*=\"cookie\"]','[id*=\"consent\"]','[id*=\"gdpr\"]'," +
            "'#onetrust-consent-sdk','[class*=\"osano-cm\"]'];" +
            "rmSels.forEach(function(sel){try{" +
            "document.querySelectorAll(sel).forEach(function(el){el.remove();});" +
            "}catch(e){}});return 'ok';})()"

    /** Port of load_all_pages (L531): direct docManager loading, poll-based. */
    private val DOC_LOADER_JS =
        "window.__loader={state:'starting',total:0,loaded:0,failed:[]};" +
            "(function(){" +
            "var m=window.docManager;" +
            "if(!m||!m.pages){window.__loader.state='unsupported';return;}" +
            "var L=window.__loader;" +
            "var pages=Object.values(m.pages).filter(Boolean);" +
            "L.total=pages.length;" +
            "var pending=pages.filter(function(p){return !p.innerPageElem;});" +
            "var active={};var next=0;" +
            "var loaded=pages.length-pending.length;" +
            "var perPageMs=60000;" +
            "function finish(){" +
            "pages.forEach(function(p){if(p.innerPageElem){" +
            "try{p.display();}catch(e){}" +
            "try{p.turnOnImages();}catch(e){}}});" +
            "L.loaded=pages.filter(function(p){return p.innerPageElem;}).length;" +
            "L.state='done';}" +
            "function launch(){" +
            "for(var k in active){var st=active[k];" +
            "if(st.page.innerPageElem){loaded++;delete active[k];}" +
            "else if(Date.now()-st.started>perPageMs){L.failed.push(Number(k));delete active[k];}}" +
            "var activeCount=Object.keys(active).length;" +
            "while(activeCount<4&&next<pending.length){" +
            "var p=pending[next++];" +
            "try{if(!p.loadHasStarted){p.load();}" +
            "active[p.pageNum]={page:p,started:Date.now()};activeCount++;}" +
            "catch(e){L.failed.push(p.pageNum);}}" +
            "if(loaded+L.failed.length>=L.total){finish();return;}" +
            "setTimeout(launch,100);}" +
            "launch();})()"

    /** Fallback: port of scroll_through_pages (L484). */
    private val SCROLL_LOADER_JS =
        "window.__loader={state:'scrolling',total:0,loaded:0,failed:[]};" +
            "(function(){var L=window.__loader;var last=-1,stable=0,idx=0;" +
            "function step(){" +
            "var els=document.querySelectorAll('[class*=page]');" +
            "L.total=els.length;L.loaded=els.length;" +
            "if(els.length===last){stable++;}else{stable=0;last=els.length;}" +
            "if(idx<els.length){try{els[idx].scrollIntoView({behavior:'instant',block:'center'});}catch(e){}idx++;}" +
            "if(stable>=3||idx>500){L.state='done';return;}" +
            "setTimeout(step,250);}" +
            "step();})()"

    /** Port of export_single_page isolation (L2445), screen media + fixed. */
    private val ISOLATE_JS =
        "(function(){" +
            "var pages=Array.prototype.slice.call(document.querySelectorAll('.outer_page'));" +
            "var target=pages[__INDEX__];" +
            "if(!target){return 'null';}" +
            "var old=document.getElementById('isolate-style');if(old){old.remove();}" +
            "pages.forEach(function(p){" +
            "p.style.removeProperty('display');p.style.removeProperty('visibility');" +
            "p.style.removeProperty('position');p.style.removeProperty('top');" +
            "p.style.removeProperty('left');p.style.removeProperty('margin');" +
            "p.removeAttribute('data-export-target');});" +
            "var rect=target.getBoundingClientRect();" +
            "var w=Math.max(1,Math.ceil(rect.width));" +
            "var h=Math.max(1,Math.ceil(rect.height));" +
            "var s=Math.min(__VW__/w,__VH__/h);" +
            "target.setAttribute('data-export-target','true');" +
            "var css='html,body{margin:0!important;padding:0!important;" +
            "overflow:hidden!important;background:#ffffff!important;}';" +
            "css+='.outer_page{display:none!important;}';" +
            "css+='.outer_page[data-export-target=\"true\"]{display:block!important;" +
            "visibility:visible!important;position:fixed!important;top:0!important;left:0!important;" +
            "width:'+w+'px!important;height:'+h+'px!important;margin:0!important;" +
            "padding:0!important;transform:scale('+s+')!important;" +
            "transform-origin:0 0!important;z-index:2147483647!important;" +
            "overflow:hidden!important;}';" +
            "var s=document.createElement('style');s.id='isolate-style';s.textContent=css;" +
            "document.head.appendChild(s);" +
            "return {w:w,h:h,scale:s};" +
            "})()"

    // ------------------------------------------------------------------ Studocu
    // Port of the extension's exportStudocu (lib/engine.js) + studocu-scripts:
    // load the real page, scroll each [data-page-index] into view, clone the
    // rendered .pf at 4/3 scale into #sdl-root, show only that clone, capture.
    // Pages Studocu does not send (Premium) arrive blurred and are skipped.

    private suspend fun downloadStudocu(
        info: ScribdUrl.Parsed,
        onProgress: (percent: Int, message: String) -> Unit,
        onChallenge: (visible: Boolean) -> Unit = {}
    ): Success {
        onProgress(2, "Opening document…")
        val total = loadAndAwaitStudocu(info.openUrl, onChallenge)
        js(COOKIE_JS)
        Log.i(TAG, "studocu pages: $total")
        val density = context.resources.displayMetrics.density
        resizeTo(1200, 1400, density) // viewport the extension prints at
        js(STUDOCU_PREPARE_JS)

        val pdf = PdfDocument()
        var saved = 0
        var locked = 0
        var misses = 0
        try {
            for (index in 0 until total) {
                val pageNum = index + 1
                val deadline = System.currentTimeMillis() +
                    if (misses >= 2) 1_200L else 8_000L
                var state: JSONObject? = null
                while (true) {
                    state = jsObj(STUDOCU_LOAD_JS.replace("__I__", index.toString()))
                    if (state == null ||
                        state.optBoolean("loaded") ||
                        state.optBoolean("locked") ||
                        !state.optBoolean("exists", true) ||
                        System.currentTimeMillis() > deadline
                    ) break
                    delay(200)
                }
                val loaded = state != null && state.optBoolean("loaded")
                if (!loaded) {
                    locked++
                    misses++
                    Log.i(TAG, "studocu page $pageNum not available — skipped")
                    if (index == 1 || index == 2 || index == 10) {
                        val info = js(STUDOCU_INSPECT_JS.replace("__I__", index.toString()))
                        Log.i(TAG, "inspect page ${index + 1}: $info")
                    }
                    onProgress(10 + (80 * pageNum / total), "Page $pageNum of $total — checking…")
                    continue
                }
                misses = 0
                val size = jsObj(
                    STUDOCU_CLONE_JS
                        .replace("__I__", index.toString())
                        .replace("__P__", pageNum.toString())
                )
                if (size == null || size.optInt("w", 0) == 0) {
                    locked++
                    continue
                }
                val readyBy = System.currentTimeMillis() + 15_000L
                while (
                    js(STUDOCU_CLONE_READY_JS.replace("__P__", pageNum.toString())) != "true" &&
                    System.currentTimeMillis() < readyBy
                ) {
                    delay(150)
                }
                delay(80)
                val box = jsObj(STUDOCU_SCREEN_ISOLATE_JS.replace("__P__", pageNum.toString()))
                if (box == null || box.optInt("w", 0) == 0) {
                    locked++
                    js(STUDOCU_REMOVE_CLONE_JS.replace("__P__", pageNum.toString()))
                    continue
                }
                resizeTo(box.optInt("w", 0), box.optInt("h", 0), density)
                delay(250)
                val raw = capture(box.optInt("w", 0), box.optInt("h", 0), density)
                val scaled = downscale(raw, MAX_CAPTURE_SIDE)
                addPdfPage(pdf, scaled, saved + 1)
                if (scaled !== raw) raw.recycle()
                saved++
                Log.i(TAG, "studocu page $pageNum/$total captured ${box.optInt("w")}x${box.optInt("h")}css")
                scaled.recycle()
                js(STUDOCU_REMOVE_CLONE_JS.replace("__P__", pageNum.toString()))
                onProgress(
                    10 + (80 * saved / total),
                    "Saving page $saved of $total…"
                )
            }
            if (saved == 0) {
                throw DownloadException(
                    "Studocu did not show any pages of this document without an account. " +
                        "If the whole document needs Premium, it cannot be downloaded."
                )
            }
            js(STUDOCU_CLEANUP_JS)
            onProgress(92, "Writing PDF to Downloads…")
            val name = info.baseName + ".pdf"
            val uri = saveToDownloads(pdf, name)
            onProgress(100, "Saved $name — $saved pages")
            return Success(uri, name, saved, total, locked)
        } finally {
            pdf.close()
        }
    }

    private suspend fun loadAndAwaitStudocu(
        openUrl: String,
        onChallenge: (visible: Boolean) -> Unit
    ): Int {
        // Desktop parity — VERIFIED on the Mac: Studocu's desktop experience
        // renders and delivers ALL pages (the mobile/phone-width viewer gates
        // them). Load at a desktop viewport first, like the verified run.
        val density = context.resources.displayMetrics.density
        resizeTo(1400, 1900, density)
        // If a human-earned Cloudflare session was injected (debug), apply it.
        try {
            val raw = context.getSharedPreferences("scribdsaver", android.content.Context.MODE_PRIVATE)
                .getString("studocu_cookies", null)
            if (!raw.isNullOrBlank()) {
                val cm = android.webkit.CookieManager.getInstance()
                cm.setAcceptCookie(true)
                for (pair in raw.split(";")) {
                    val t = pair.trim()
                    if (t.isNotEmpty()) cm.setCookie("https://www.studocu.com", t)
                }
                cm.flush()
                Log.i(TAG, "injected ${raw.split(";").size} studocu cookies")
            }
        } catch (e: Exception) {
            Log.w(TAG, "cookie injection skipped: ${e.message}")
        }
        withContext(main) { webView.loadUrl(openUrl) }
        var deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        var tick = 0
        var challengeShown = false
        while (System.currentTimeMillis() < deadline) {
            val st = jsObj(STUDOCU_PROBE_JS)
            if (st != null) {
                lastState = st
                val count = st.optInt("count", 0)
                val title = st.optString("title", "").lowercase()
                val challenged = title.contains("just a moment") ||
                    title.contains("checking your browser")
                if (challenged && !challengeShown) {
                    challengeShown = true
                    Log.i(TAG, "browser check detected - showing page for the user")
                    onChallenge(true)
                    deadline = System.currentTimeMillis() + 300_000L
                }
                if (!challenged && challengeShown) {
                    challengeShown = false
                    Log.i(TAG, "browser check passed")
                    onChallenge(false)
                    deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
                }
                if (tick++ % 4 == 0) {
                    Log.i(TAG, "studocu probe: count=$count title='${title.take(50)}'")
                }
                if (count > 0) {
                    if (challengeShown) {
                        challengeShown = false
                        onChallenge(false)
                    }
                    delay(800)
                    return count
                }
            }
            delay(450)
        }
        throw DownloadException(studocuLoadError())
    }

    private fun studocuLoadError(): String {
        val st = lastState
        val t = if (st != null) {
            (st.optString("title") + " " + st.optString("body")).lowercase()
        } else {
            ""
        }
        return when {
            t.contains("just a moment") || t.contains("checking your browser") ||
                t.contains("verify you are human") ->
                "Studocu asked to verify the browser and it did not pass. " +
                    "Check your connection and try again in a few minutes."
            t.contains("404") || t.contains("not found") || t.contains("no longer") ->
                "This Studocu document isn't available — it may have been removed."
            t.contains("log in") || t.contains("sign up") ->
                "This page did not load its document without an account."
            else ->
                "Studocu did not show any pages for this document. " +
                    "Open the link in Chrome to check it, then try again."
        }
    }

    private val STUDOCU_PROBE_JS =
        "(function(){try{" +
            "var count=document.querySelectorAll('#page-container > [data-page-index]').length;" +
            "return {count:count,title:document.title,url:location.href," +
            "body:(document.body?document.body.innerText:'').slice(0,400)};" +
            "}catch(e){return {error:String(e)};}})()"

    private val STUDOCU_PREPARE_JS =
        "(function(){" +
            "document.querySelectorAll('[data-scribd-downloader]').forEach(function(el){el.remove();});" +
            "var old=document.getElementById('sdl-style');if(old){old.remove();}" +
            "var style=document.createElement('style');style.id='sdl-style';" +
            "style.textContent=" +
            "'#sdl-root{position:absolute;left:-100000px;top:0;}'+" +
            "'#sdl-root .sdl-page{position:relative;overflow:hidden;background:#fff;}'+" +
            "'#sdl-root .sdl-page > .pf{position:absolute!important;top:0;left:0;" +
            "margin:0!important;box-shadow:none!important;transform-origin:0 0;}';" +
            "document.head.appendChild(style);" +
            "if(!document.getElementById('sdl-root')){" +
            "var root=document.createElement('div');root.id='sdl-root';root.className='p2hv';" +
            "document.body.appendChild(root);}" +
            "return true;})()"

    private val STUDOCU_LOAD_JS =
        "(function(){" +
            // Remove promo/login/paywall NAG overlays that block scrolling,
            // so every page Studocu is willing to send can actually load.
            // We only ever capture what the server sends; locked pages stay skipped.
            "try{" +
            "document.querySelectorAll('body *').forEach(function(el){" +
            "if(el.closest('#sdl-root')){return;}" +
            "var st=getComputedStyle(el);var rc=el.getBoundingClientRect();" +
            "var fixed=(st.position==='fixed'||st.position==='absolute'||st.position==='sticky');" +
            "if(fixed&&rc.width>innerWidth*0.85&&rc.height>innerHeight*0.85&&el.children.length>0){" +
            "var tx=(el.innerText||'').toLowerCase();" +
            "if(tx.indexOf('premium')>=0||tx.indexOf('sign up')>=0||tx.indexOf('unlock')>=0||" +
            "tx.indexOf('upgrade')>=0||tx.indexOf('subscribe')>=0||tx.indexOf('log in')>=0){" +
            "el.remove();}}});}catch(e){}" +
            "var wrappers=document.querySelectorAll('#page-container > [data-page-index]');" +
            "var wrapper=wrappers[__I__];" +
            "if(!wrapper){return {exists:false,loaded:false};}" +
            "try{wrapper.scrollIntoView({block:'center'});}catch(e){}" +
            "var content=wrapper.querySelector('.pc');" +
            "if(!content){" +
            "var blurred=false;var imgs=wrapper.querySelectorAll('img');" +
            "for(var j=0;j<imgs.length;j++){if(imgs[j].src.indexOf('/blurred/')>=0){blurred=true;break;}}" +
            "return {exists:true,loaded:false,locked:blurred};}" +
            "var imgs2=content.querySelectorAll('img');" +
            "var allDone=true;" +
            "for(var k=0;k<imgs2.length;k++){if(!imgs2[k].complete){allDone=false;break;}}" +
            "var fonts=(document.fonts?(document.fonts.status==='loaded'):true);" +
            "return {exists:true,loaded:allDone&&fonts};})()"

    private val STUDOCU_CLONE_JS =
        "(function(){" +
            "var wrappers=document.querySelectorAll('#page-container > [data-page-index]');" +
            "var wrapper=wrappers[__I__];" +
            "var page=wrapper&&wrapper.querySelector('.pf');" +
            "var root=document.getElementById('sdl-root');" +
            "if(!page||!root){return null;}" +
            "var scale=4/3;var width=page.offsetWidth;var height=page.offsetHeight;" +
            "if(!width||!height){return null;}" +
            "var box=document.createElement('div');" +
            "box.className='sdl-page';box.id='sdl-page-__P__';" +
            "box.style.width=Math.ceil(width*scale)+'px';" +
            "box.style.height=Math.ceil(height*scale)+'px';" +
            "var copy=page.cloneNode(true);" +
            "copy.style.transform='scale('+scale+')';" +
            "box.appendChild(copy);root.appendChild(box);" +
            "return {w:Math.ceil(width*scale),h:Math.ceil(height*scale)};})()"

    private val STUDOCU_CLONE_READY_JS =
        "(function(){" +
            "var box=document.getElementById('sdl-page-__P__');" +
            "if(!box){return false;}" +
            "var imgs=box.querySelectorAll('img');" +
            "for(var i=0;i<imgs.length;i++){if(!imgs[i].complete){return false;}}" +
            "return true;})()"

    private val STUDOCU_SCREEN_ISOLATE_JS =
        "(function(){" +
            "var box=document.getElementById('sdl-page-__P__');" +
            "if(!box){return null;}" +
            "var all=document.querySelectorAll('#sdl-root [data-sdl-target]');" +
            "for(var i=0;i<all.length;i++){all[i].removeAttribute('data-sdl-target');}" +
            "box.setAttribute('data-sdl-target','true');" +
            "var w=parseInt(box.style.width,10);var h=parseInt(box.style.height,10);" +
            "var old=document.getElementById('sdl-screen-style');if(old){old.remove();}" +
            "var st=document.createElement('style');st.id='sdl-screen-style';" +
            "st.textContent=" +
            "'html,body{margin:0!important;padding:0!important;overflow:hidden!important;" +
            "background:#ffffff!important;}'+" +
            "'body > *:not(#sdl-root){display:none!important;}'+" +
            "'#sdl-root{position:fixed!important;left:0!important;top:0!important;}'+" +
            "'#sdl-root .sdl-page{display:none!important;}'+" +
            "'#sdl-root .sdl-page[data-sdl-target=\"true\"]{display:block!important;" +
            "visibility:visible!important;}';" +
            "document.head.appendChild(st);" +
            "return {w:w,h:h};})()"

    private val STUDOCU_REMOVE_CLONE_JS =
        "(function(){var el=document.getElementById('sdl-page-__P__');" +
            "if(el){el.remove();}return true;})()"

    /** Diagnostic: what is ACTUALLY inside a page wrapper (locked-page forensics). */
    private val STUDOCU_INSPECT_JS =
        "(function(){" +
            "var wrappers=document.querySelectorAll('#page-container > [data-page-index]');" +
            "var w=wrappers[__I__];" +
            "if(!w){return JSON.stringify({missing:true});}" +
            "var pc=!!w.querySelector('.pc');" +
            "var imgs=w.querySelectorAll('img');" +
            "var srcs=[];var filters=[];" +
            "for(var i=0;i<imgs.length&&i<3;i++){" +
            "srcs.push((imgs[i].src||'').slice(0,90));" +
            "filters.push(getComputedStyle(imgs[i]).filter.slice(0,40));}" +
            "return JSON.stringify({pc:pc,imgCount:imgs.length,srcs:srcs,filters:filters});})()"

    private val STUDOCU_CLEANUP_JS =
        "(function(){[" +
            "'sdl-style','sdl-screen-style'" +
            "].forEach(function(id){var el=document.getElementById(id);if(el){el.remove();}});" +
            "var r=document.getElementById('sdl-root');if(r){r.remove();}" +
            "return true;})()"
}
