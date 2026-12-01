package com.example.minibrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import java.io.ByteArrayInputStream

/*
 * ===== SETUP =====
 * 1. Android Studio -> New Project -> "Empty Views Activity" (Kotlin).
 *    Package: com.example.minibrowser. Reemplaza MainActivity.kt con este archivo.
 *
 * 2. AndroidManifest.xml (dentro de <manifest>, antes de <application>):
 *      <uses-permission android:name="android.permission.INTERNET" />
 *      <uses-feature android:name="android.hardware.touchscreen" android:required="false" />
 *      <uses-feature android:name="android.software.leanback" android:required="false" />
 *    En <application> agrega: android:usesCleartextTraffic="true"
 *    En el <intent-filter> de MainActivity, junto a LAUNCHER, agrega:
 *      <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
 *
 * 3. Fire TV: Opciones de desarrollador > Depuración ADB, luego
 *    adb connect IP_DEL_FIRETV y Run en Android Studio.
 *
 * ===== CONTROLES EN FIRE TV =====
 *  Flechas      : mover el cursor (acelera si mantienes presionado)
 *  Flecha en el borde de la pantalla : scroll de la página
 *  Seleccionar  : clic donde está el cursor
 *  Menú (≡)     : ir a la barra de URL
 *  Play/Pausa   : activar/desactivar el cursor
 *  Atrás        : retroceder en el historial
 *  Rebobinar / Adelantar : atrás / adelante
 */

/** Cursor circular dibujado encima del WebView */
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

    private fun sameSite(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        fun root(h: String): String {
            val p = h.lowercase().split(".")
            return if (p.size >= 2) p.takeLast(2).joinToString(".") else h.lowercase()
        }
        return root(a) == root(b)
    }

    private fun isBlocked(host: String?): Boolean {
        if (host == null) return false
        val h = host.lowercase()
        return blockedHosts.any { h == it || h.endsWith(".$it") }
    }

    // Oculta banners y cajas de anuncios comunes dentro de la página
    private val hideAdsJs = """
        (function() {
          if (window.__adkill) return;
          window.__adkill = true;

          // 1) Bloquear window.open desde scripts
          try { window.open = function() { return null; }; } catch (e) {}

          // 2) Ocultar banners de anuncios comunes
          try {
            var css = '[id*="google_ads"],[id^="ad-"],[id^="ad_"],[class*="adsbygoogle"],' +
              'ins.adsbygoogle,[class*="ad-banner"],[class*="ad-container"],' +
              '[class*="popup-ad"],[id*="popunder"],iframe[src*="doubleclick"],' +
              'iframe[src*="googlesyndication"]{display:none !important;}';
            var st = document.createElement('style');
            st.innerHTML = css;
            (document.head || document.documentElement).appendChild(st);
          } catch (e) {}

          // 3) Eliminar ventanas superpuestas falsas ("No soy un robot", notificaciones, etc.)
          var re = /robot|notificaci|i am not|i'm not|verifica que|verify you/i;

          function clean() {
            try {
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

          setInterval(clean, 500);
          try {
            new MutationObserver(clean).observe(document.documentElement,
              { childList: true, subtree: true });
          } catch (e) {}
          clean();
        })();
    """.trimIndent()

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var fullscreenContainer: FrameLayout

    private var cursorOn = false
    private var cx = 0f
    private var cy = 0f
    private var density = 1f

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        urlBar = EditText(this).apply {
            hint = "Escribe una URL o busca en Google"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ ->
                load(text.toString())
                webView.requestFocus()
                true
            }
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            // Bloquear ventanas emergentes
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView, request: WebResourceRequest
                ): Boolean {
                    val uri = request.url
                    // Bloquear esquemas raros (intent://, market://) y dominios de anuncios
                    if (uri.scheme != "http" && uri.scheme != "https") return true
                    if (isBlocked(uri.host)) return true

                    // Bloquear saltos automáticos a OTRO sitio que tú no pediste
                    if (request.isForMainFrame) {
                        val current = android.net.Uri.parse(view.url ?: "").host
                        val differentSite = current != null && !sameSite(current, uri.host)
                        val autoRedirect = Build.VERSION.SDK_INT >= 24 && request.isRedirect
                        if (differentSite && (!request.hasGesture() || autoRedirect)) {
                            return true
                        }
                    }
                    return false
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

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    view.evaluateJavascript(hideAdsJs, null)
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    super.onPageCommitVisible(view, url)
                    view.evaluateJavascript(hideAdsJs, null)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    urlBar.setText(url)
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

        cursor = CursorView(this).apply { visibility = View.GONE }
        val size = (28 * density).toInt()

        val frame = FrameLayout(this)
        frame.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(cursor, FrameLayout.LayoutParams(size, size))

        root.addView(urlBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(frame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        val outer = FrameLayout(this)
        outer.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        outer.addView(fullscreenContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(outer)

        // Centrar el cursor cuando el layout esté listo
        frame.post {
            cx = webView.width / 2f
            cy = webView.height / 2f
            // Cursor activado por defecto en dispositivos sin pantalla táctil (Fire TV)
            val noTouch = !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
            setCursor(noTouch)
        }

        if (savedInstanceState != null) webView.restoreState(savedInstanceState)
        else load("https://www.google.com")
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
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            text.contains(".") && !text.contains(" ") -> "https://$text"
            else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(text, "UTF-8")
        }
        webView.loadUrl(url)
    }

    private fun setCursor(on: Boolean) {
        cursorOn = on
        cursor.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            webView.requestFocus()
            moveCursor(0f, 0f)
        }
        Toast.makeText(this, if (on) "Cursor activado" else "Cursor desactivado",
            Toast.LENGTH_SHORT).show()
    }

    private fun moveCursor(dx: Float, dy: Float) {
        val w = webView.width.toFloat()
        val h = webView.height.toFloat()
        val edge = 8 * density

        // En el borde: hacer scroll de la página
        if (dy > 0 && cy >= h - edge) webView.scrollBy(0, dy.toInt() * 2)
        if (dy < 0 && cy <= edge) webView.scrollBy(0, dy.toInt() * 2)
        if (dx > 0 && cx >= w - edge) webView.scrollBy(dx.toInt() * 2, 0)
        if (dx < 0 && cx <= edge) webView.scrollBy(dx.toInt() * 2, 0)

        cx = (cx + dx).coerceIn(0f, w)
        cy = (cy + dy).coerceIn(0f, h)
        cursor.x = cx - cursor.width / 2f
        cursor.y = cy - cursor.height / 2f
    }

    private fun clickAtCursor() {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, cx, cy, 0)
        webView.dispatchTouchEvent(down)
        webView.dispatchTouchEvent(up)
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
                urlBar.requestFocus(); return true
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
