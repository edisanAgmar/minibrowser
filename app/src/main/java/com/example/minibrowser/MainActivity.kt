package com.example.minibrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import java.io.ByteArrayInputStream

/*
 * ===== CONTROLES EN FIRE TV =====
 *  Flechas       : mover el cursor (acelera si mantienes presionado)
 *  Seleccionar   : clic donde está el cursor (también en la barra y botones de arriba)
 *  Flecha arriba al inicio de la página : el cursor sube a la barra de direcciones
 *  Menú (≡)      : ir a la barra de direcciones y abrir el teclado
 *  Play/Pausa    : activar/desactivar el cursor
 *  Atrás         : retroceder en el historial (o salir de pantalla completa)
 */

/** Cursor circular dibujado encima de toda la pantalla */
class CursorView(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 4f
    }

    override fun onDraw(canvas: Canvas) {
        val c = width / 2f
        canvas.drawCircle(c, c, c - 4f, fill)
        canvas.drawCircle(c, c, c - 4f, stroke)
        canvas.drawCircle(c, c, 4f, stroke)
    }
}

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var urlBar: EditText
    private lateinit var cursor: CursorView
    private lateinit var outer: FrameLayout
    private lateinit var rootLayout: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var cursorOn = false
    private var cx = 0f
    private var cy = 0f
    private var density = 1f

    // Desde buscadores sí se permite saltar a otro sitio
    private val searchEngines = setOf("google.com", "bing.com", "duckduckgo.com", "yahoo.com")

    // Dominios de anuncios y rastreadores que se bloquean (puedes agregar más)
    private val blockedHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "google-analytics.com", "googletagmanager.com",
        "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com",
        "popads.net", "popcash.net", "propellerads.com", "onclickads.net",
        "exoclick.com", "juicyads.com", "trafficjunky.com", "adsterra.com",
        "adcash.com", "revcontent.com", "mgid.com", "pubmatic.com",
        "rubiconproject.com", "openx.net", "amazon-adsystem.com",
        "moatads.com", "scorecardresearch.com", "yandex.ru", "hotjar.com",
        "clickadu.com", "hilltopads.net", "richpush.co", "monetag.com",
        "a-ads.com", "ad-maven.com", "admaven.com", "bidvertiser.com",
        "tilozanu.com"
    )

    private fun rootDomain(h: String): String {
        val p = h.lowercase().split(".")
        return if (p.size >= 2) p.takeLast(2).joinToString(".") else h.lowercase()
    }

    private fun sameSite(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return rootDomain(a) == rootDomain(b)
    }

    private fun isBlocked(host: String?): Boolean {
        if (host == null) return false
        val h = host.lowercase()
        return blockedHosts.any { h == it || h.endsWith(".$it") }
    }

    // Oculta banners y elimina ventanas superpuestas falsas
    private val hideAdsJs = """
        (function() {
          if (window.__adkill) return;
          window.__adkill = true;

          try { window.open = function() { return null; }; } catch (e) {}

          try {
            var css = '[id*="google_ads"],[id^="ad-"],[id^="ad_"],[class*="adsbygoogle"],' +
              'ins.adsbygoogle,[class*="ad-banner"],[class*="ad-container"],' +
              '[class*="popup-ad"],[id*="popunder"],iframe[src*="doubleclick"],' +
              'iframe[src*="googlesyndication"]{display:none !important;}' +
              'video{object-fit:contain !important;transform:none !important;}';
            var st = document.createElement('style');
            st.innerHTML = css;
            (document.head || document.documentElement).appendChild(st);
          } catch (e) {}

          var re = /robot|notificaci|i am not|i'm not|verifica que|verify you/i;

          function clean() {
            try {
              if (document.fullscreenElement || document.webkitFullscreenElement) return;
              var els = document.querySelectorAll('div,section,aside,iframe,dialog,form');
              var removed = false;
              for (var i = 0; i < els.length; i++) {
                var el = els[i];
                var cs = getComputedStyle(el);
                if (cs.position !== 'fixed') continue;
                if (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0') continue;
                if (el.querySelector('video')) continue;
                var r = el.getBoundingClientRect();
                if (r.right <= 0 || r.left >= window.innerWidth) continue;
                var z = parseInt(cs.zIndex) || 0;
                var big = r.width >= window.innerWidth * 0.9 && r.height >= window.innerHeight * 0.9;
                var txt = (el.innerText || '').substring(0, 500);
                if (re.test(txt) || (big && z >= 1000)) {
                  el.remove();
                  removed = true;
                }
              }
              if (removed) {
                if (document.body) document.body.style.overflow = '';
                document.documentElement.style.overflow = '';
              }
            } catch (e) {}
          }

          function fixFrames() {
            try {
              var fr = document.querySelectorAll('iframe');
              for (var i = 0; i < fr.length; i++) {
                try {
                  var d = fr[i].contentDocument;
                  if (d && !d.__vfix) {
                    d.__vfix = true;
                    var s2 = d.createElement('style');
                    s2.innerHTML = 'video{object-fit:contain !important;transform:none !important;}';
                    (d.head || d.documentElement).appendChild(s2);
                  }
                } catch (e) {}
              }
            } catch (e) {}
          }

          setInterval(function() { clean(); fixFrames(); }, 500);
          try {
            new MutationObserver(clean).observe(document.documentElement,
              { childList: true, subtree: true });
          } catch (e) {}
          clean();
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density

        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        fun dp(v: Int): Int = (v * density).toInt()

        fun makeButton(label: String, action: () -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 16f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(12), 0, dp(12), 0)
                setOnClickListener { action() }
            }
        }

        rootLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // --- Fila 1: barra de direcciones + botón Ir ---
        urlBar = EditText(this).apply {
            hint = "Escribe una URL o busca en Google"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            textSize = 16f
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ ->
                goFromBar()
                true
            }
        }
        val urlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        urlRow.addView(urlBar, LinearLayout.LayoutParams(0, wrap, 1f))
        urlRow.addView(makeButton("Ir") { goFromBar() },
            LinearLayout.LayoutParams(wrap, wrap))

        // --- Fila 2: botones de navegación ---
        val navRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnLp = { LinearLayout.LayoutParams(0, wrap, 1f) }
        navRow.addView(makeButton("Atrás") { if (webView.canGoBack()) webView.goBack() }, btnLp())
        navRow.addView(makeButton("Adelante") { if (webView.canGoForward()) webView.goForward() }, btnLp())
        navRow.addView(makeButton("Recargar") { webView.reload() }, btnLp())
        navRow.addView(makeButton("Inicio") { load("https://www.google.com") }, btnLp())

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            // Bloquear ventanas emergentes
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)

            webViewClient = object : WebViewClient() {
                // Android 7+
                override fun shouldOverrideUrlLoading(
                    view: WebView, request: WebResourceRequest
                ): Boolean {
                    val uri = request.url
                    if (uri.scheme != "http" && uri.scheme != "https") return true
                    if (isBlocked(uri.host)) return true

                    // Bloquear saltos automáticos a OTRO sitio (excepto desde buscadores)
                    if (request.isForMainFrame) {
                        val current = Uri.parse(view.url ?: "").host
                        val differentSite = current != null && !sameSite(current, uri.host)
                        val fromSearch = current != null && searchEngines.contains(rootDomain(current))
                        val autoRedirect = Build.VERSION.SDK_INT >= 24 && request.isRedirect
                        if (differentSite && !fromSearch && (!request.hasGesture() || autoRedirect)) {
                            return true
                        }
                    }
                    return false
                }

                // Android 5 y 6
                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    val uri = Uri.parse(url)
                    if (uri.scheme != "http" && uri.scheme != "https") return true
                    return isBlocked(uri.host)
                }

                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? {
                    if (isBlocked(request.url.host)) {
                        return WebResourceResponse(
                            "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                        )
                    }
                    return null
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!urlBar.hasFocus()) urlBar.setText(url)
                    view.evaluateJavascript(hideAdsJs, null)
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    super.onPageCommitVisible(view, url)
                    view.evaluateJavascript(hideAdsJs, null)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (!urlBar.hasFocus()) urlBar.setText(url)
                    view.evaluateJavascript(hideAdsJs, null)
                }
            }

            // Pantalla completa para videos
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    showCustom(view, callback)
                }

                override fun onHideCustomView() {
                    hideCustom()
                }
            }
            isFocusable = true
            isFocusableInTouchMode = true
        }

        rootLayout.addView(urlRow, LinearLayout.LayoutParams(match, wrap))
        rootLayout.addView(navRow, LinearLayout.LayoutParams(match, wrap))
        rootLayout.addView(webView, LinearLayout.LayoutParams(match, 0, 1f))

        // El cursor vive encima de TODA la pantalla (barra, botones y página)
        cursor = CursorView(this).apply { visibility = View.GONE }

        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        outer = FrameLayout(this)
        outer.addView(rootLayout, FrameLayout.LayoutParams(match, match))
        outer.addView(cursor, FrameLayout.LayoutParams(dp(28), dp(28)))
        outer.addView(fullscreenContainer, FrameLayout.LayoutParams(match, match))
        setContentView(outer)

        outer.post {
            cx = outer.width / 2f
            cy = outer.height / 2f
            // Cursor activado por defecto en dispositivos sin pantalla táctil (Fire TV)
            val noTouch = !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
            setCursor(noTouch)
        }

        if (savedInstanceState != null) webView.restoreState(savedInstanceState)
        else load("https://www.google.com")
    }

    private fun imm(): InputMethodManager =
        getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun goFromBar() {
        load(urlBar.text.toString())
        imm().hideSoftInputFromWindow(urlBar.windowToken, 0)
        webView.requestFocus()
    }

    private fun focusUrlBar() {
        urlBar.requestFocus()
        urlBar.selectAll()
        imm().showSoftInput(urlBar, InputMethodManager.SHOW_IMPLICIT)
    }

    @Suppress("DEPRECATION")
    private fun showCustom(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        fullscreenContainer.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenContainer.visibility = View.VISIBLE
        cursor.visibility = View.GONE
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        )
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    @Suppress("DEPRECATION")
    private fun hideCustom() {
        val v = customView ?: return
        fullscreenContainer.removeView(v)
        fullscreenContainer.visibility = View.GONE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (cursorOn) cursor.visibility = View.VISIBLE
    }

    private fun load(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            text.contains(".") && !text.contains(" ") -> "https://$text"
            else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(text, "UTF-8")
        }
        webView.loadUrl(url)
    }

    private fun setCursor(on: Boolean) {
        cursorOn = on
        cursor.visibility = if (on && customView == null) View.VISIBLE else View.GONE
        if (on) {
            webView.requestFocus()
            moveCursor(0f, 0f)
        }
        Toast.makeText(this, if (on) "Cursor activado" else "Cursor desactivado",
            Toast.LENGTH_SHORT).show()
    }

    private fun moveCursor(dx: Float, dy: Float) {
        val w = outer.width.toFloat()
        val h = outer.height.toFloat()
        val edge = 8 * density

        val wl = IntArray(2)
        val ol = IntArray(2)
        webView.getLocationInWindow(wl)
        outer.getLocationInWindow(ol)
        val webTop = (wl[1] - ol[1]).toFloat()

        var moveY = dy

        // Borde inferior: scroll hacia abajo
        if (dy > 0 && cy >= h - edge) {
            webView.scrollBy(0, (dy * 2).toInt())
            moveY = 0f
        }
        // Borde superior de la página: si hay página arriba, scroll; si no, el cursor sube a la barra
        if (dy < 0 && cy >= webTop && cy <= webTop + edge && webView.scrollY > 0) {
            webView.scrollBy(0, (dy * 2).toInt())
            moveY = 0f
        }
        if (dx > 0 && cx >= w - edge) webView.scrollBy((dx * 2).toInt(), 0)
        if (dx < 0 && cx <= edge) webView.scrollBy((dx * 2).toInt(), 0)

        cx = (cx + dx).coerceIn(0f, w)
        cy = (cy + moveY).coerceIn(0f, h)
        cursor.x = cx - cursor.width / 2f
        cursor.y = cy - cursor.height / 2f
    }

    private fun clickAtCursor() {
        // ¿El cursor está sobre la barra de direcciones?
        val ul = IntArray(2)
        val ol = IntArray(2)
        urlBar.getLocationInWindow(ul)
        outer.getLocationInWindow(ol)
        val x0 = (ul[0] - ol[0]).toFloat()
        val y0 = (ul[1] - ol[1]).toFloat()
        if (cx >= x0 && cx <= x0 + urlBar.width && cy >= y0 && cy <= y0 + urlBar.height) {
            focusUrlBar()
            return
        }

        // Si no, simular un toque sobre lo que esté debajo (botones o página)
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, cx, cy, 0)
        rootLayout.dispatchTouchEvent(down)
        rootLayout.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode

        // En pantalla completa, las teclas van directo al video
        if (customView != null) return super.dispatchKeyEvent(event)

        // Con la barra de URL enfocada, el teclado funciona normal
        if (urlBar.hasFocus()) {
            if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                webView.requestFocus()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (cursorOn) {
            val step = (10 + minOf(event.repeatCount * 3, 40)) * density
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        when (code) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> moveCursor(-step, 0f)
                            KeyEvent.KEYCODE_DPAD_RIGHT -> moveCursor(step, 0f)
                            KeyEvent.KEYCODE_DPAD_UP -> moveCursor(0f, -step)
                            KeyEvent.KEYCODE_DPAD_DOWN -> moveCursor(0f, step)
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        clickAtCursor()
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (customView != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                hideCustom()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        when (keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_MEDIA_REWIND -> if (webView.canGoBack()) {
                webView.goBack(); return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (webView.canGoForward()) {
                webView.goForward(); return true
            }
            KeyEvent.KEYCODE_MENU -> {
                focusUrlBar(); return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                setCursor(!cursorOn); return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }
}
