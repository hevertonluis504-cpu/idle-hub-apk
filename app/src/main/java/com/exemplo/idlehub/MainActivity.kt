package com.exemplo.idlehub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webContainer: FrameLayout
    private lateinit var tabContainer: LinearLayout
    private lateinit var btnDesktop: Button

    private val hubUrl = "file:///android_asset/hub.html"
    private val tabs = linkedMapOf<String, TabState>()
    private var activeTabId: String = "hub"
    private var pendingExportJson: String? = null

    private val desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private var mobileUA: String = ""

    data class TabState(
        val id: String,
        val title: String,
        val url: String,
        val webView: WebView,
        var desktopMode: Boolean = false
    )

    private val exportSaveLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
            val data = pendingExportJson ?: return@registerForActivityResult
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { it.write(data.toByteArray()) }
                toast("Save exportado com sucesso!")
            }
            pendingExportJson = null
        }

    private val importSaveLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                val json = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                if (!json.isNullOrBlank()) {
                    restoreLocalStorage(json)
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)

            webContainer = findViewById(R.id.webContainer)
            tabContainer = findViewById(R.id.tabContainer)
            btnDesktop = findViewById(R.id.btnDesktop)

            val btnHome = findViewById<ImageButton>(R.id.btnHome)
            val btnMenu = findViewById<ImageButton>(R.id.btnMenu)

            openTab("hub", "Hub", hubUrl, desktop = false)

            btnHome.setOnClickListener { switchTab("hub") }

            btnDesktop.setOnClickListener {
                val current = tabs[activeTabId] ?: return@setOnClickListener
                if (current.id == "hub") return@setOnClickListener
                current.desktopMode = !current.desktopMode
                applyUserAgent(current)
                current.webView.reload()
                updateToolbarState()
                toast(if (current.desktopMode) "Modo Desktop ativado" else "Modo Mobile ativado")
            }

            btnMenu.setOnClickListener { view -> showOptionsMenu(view) }

            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val current = tabs[activeTabId]
                    if (current != null && current.webView.canGoBack()) {
                        current.webView.goBack()
                    } else if (activeTabId != "hub") {
                        switchTab("hub")
                    } else {
                        finish()
                    }
                }
            })
        } catch (e: Exception) {
            toast("Erro ao iniciar: ${e.localizedMessage ?: "desconhecido"}")
            finish()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(isHub: Boolean): WebView {
        return WebView(this).apply {
            try {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            } catch (_: Exception) {
            }

            if (mobileUA.isEmpty()) {
                mobileUA = settings.userAgentString
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }

            setBackgroundColor(Color.parseColor("#0F1117"))

            webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        val msg = error?.description?.toString() ?: "Falha ao carregar o Hub"
                        view?.loadDataWithBaseURL(
                            null,
                            "<body style='background:#0f1117;color:#f3f4f6;font-family:sans-serif;padding:16px'>" +
                                "<h3>Erro ao abrir hub.html</h3><p>$msg</p></body>",
                            "text/html",
                            "utf-8",
                            null
                        )
                    }
                }
            }
            webChromeClient = WebChromeClient()

            if (isHub) {
                addJavascriptInterface(HubBridge(), "AndroidHub")
            }
        }
    }

    private fun openTab(id: String, title: String, url: String, desktop: Boolean) {
        val existing = tabs[id]
        if (existing != null) {
            switchTab(id)
            return
        }

        val wv = createConfiguredWebView(isHub = id == "hub")
        val state = TabState(id, title, url, wv, desktop)
        applyUserAgent(state)

        tabs[id] = state
        webContainer.addView(
            wv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        wv.loadUrl(url)
        switchTab(id)
    }

    private fun closeTab(id: String) {
        if (id == "hub") return
        val tab = tabs.remove(id) ?: return
        webContainer.removeView(tab.webView)
        tab.webView.destroy()
        if (activeTabId == id) {
            switchTab("hub")
        } else {
            renderTabs()
        }
    }

    private fun switchTab(id: String) {
        if (!tabs.containsKey(id)) return
        activeTabId = id
        tabs.values.forEach { tab ->
            tab.webView.visibility = if (tab.id == id) View.VISIBLE else View.GONE
        }
        renderTabs()
        updateToolbarState()
    }

    private fun renderTabs() {
        tabContainer.removeAllViews()
        tabs.values.forEach { tab ->
            val btn = Button(this).apply {
                text = if (tab.id == "hub") "Hub" else tab.title
                isAllCaps = false
                textSize = 12f
                setPadding(24, 0, 24, 0)
                setTextColor(if (tab.id == activeTabId) Color.WHITE else Color.parseColor("#9CA3AF"))
                setBackgroundColor(
                    if (tab.id == activeTabId) Color.parseColor("#4F46E5") else Color.TRANSPARENT
                )
                setOnClickListener { switchTab(tab.id) }
                setOnLongClickListener {
                    if (tab.id != "hub") {
                        closeTab(tab.id)
                        toast("Aba fechada: ${tab.title}")
                    }
                    true
                }
            }
            tabContainer.addView(btn)
        }
    }

    private fun applyUserAgent(tab: TabState) {
        tab.webView.settings.userAgentString = if (tab.desktopMode) desktopUA else mobileUA
    }

    private fun updateToolbarState() {
        val current = tabs[activeTabId]
        val isDesktop = current?.desktopMode == true
        btnDesktop.setTextColor(
            if (isDesktop) Color.parseColor("#818CF8") else Color.parseColor("#9CA3AF")
        )
        btnDesktop.visibility = if (activeTabId == "hub") View.GONE else View.VISIBLE
    }

    private fun showOptionsMenu(anchor: View) {
        val current = tabs[activeTabId] ?: return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Recarregar aba")
        if (current.id != "hub") {
            popup.menu.add(0, 2, 1, "Exportar Save (localStorage)")
            popup.menu.add(0, 3, 2, "Importar Save (localStorage)")
            popup.menu.add(0, 4, 3, "Fechar aba atual")
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> current.webView.reload()
                2 -> exportLocalStorage(current)
                3 -> importSaveLauncher.launch(arrayOf("application/json", "*/*"))
                4 -> closeTab(current.id)
            }
            true
        }
        popup.show()
    }

    private fun exportLocalStorage(tab: TabState) {
        val js = """
            (function() {
                var data = {};
                for (var i = 0; i < localStorage.length; i++) {
                    var k = localStorage.key(i);
                    data[k] = localStorage.getItem(k);
                }
                return JSON.stringify(data);
            })();
        """.trimIndent()

        tab.webView.evaluateJavascript(js) { raw ->
            if (raw == null || raw == "null") {
                toast("Não foi possível ler o localStorage.")
                return@evaluateJavascript
            }
            val unescaped = JSONObject("{\"v\":$raw}").getString("v")
            pendingExportJson = unescaped
            val safeName = tab.title.lowercase().replace(Regex("[^a-z0-9]+"), "_")
            exportSaveLauncher.launch("${safeName}_save.json")
        }
    }

    private fun restoreLocalStorage(jsonContent: String) {
        val current = tabs[activeTabId] ?: return
        val escaped = JSONObject.quote(jsonContent)
        val js = """
            (function() {
                try {
                    var obj = JSON.parse($escaped);
                    Object.keys(obj).forEach(function(k) {
                        localStorage.setItem(k, obj[k]);
                    });
                    return "OK";
                } catch (e) {
                    return "ERR:" + e.message;
                }
            })();
        """.trimIndent()

        current.webView.evaluateJavascript(js) { result ->
            if (result?.contains("OK") == true) {
                current.webView.reload()
                toast("Save restaurado! Recarregando jogo...")
            } else {
                toast("Erro ao importar save.")
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    inner class HubBridge {
        @JavascriptInterface
        fun openGame(id: String, title: String, url: String, desktop: Boolean) {
            runOnUiThread {
                openTab(id, title, url, desktop)
            }
        }

        @JavascriptInterface
        fun getFavorites(): String {
            val prefs = getSharedPreferences("idle_hub", Context.MODE_PRIVATE)
            return prefs.getString("favorites", "[]") ?: "[]"
        }

        @JavascriptInterface
        fun saveFavorites(json: String) {
            val prefs = getSharedPreferences("idle_hub", Context.MODE_PRIVATE)
            prefs.edit().putString("favorites", json).apply()
        }
    }
}
