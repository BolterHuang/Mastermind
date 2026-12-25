package com.mastermind.dashboard.verify

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity

/** 仅 debug 变体使用：对比不同 UA / 设置下四个登录页在真实 Android WebView 的表现。 */
class WebProbeActivity : ComponentActivity() {
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: "https://www.workbuddy.cn/app"
        val clean = intent.getStringExtra("mode") == "clean"
        Log.i(TAG, "probe start clean=$clean url=$url")

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
        }

        WebView.setWebContentsDebuggingEnabled(true)
        val wv = WebView(this)
        webView = wv
        setContentView(wv)
        val cm = CookieManager.getInstance()
        cm.setAcceptThirdPartyCookies(wv, true)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (clean) {
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                userAgentString = cleanMobileUa(this.userAgentString)
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                Log.i(TAG, "shouldOverride: $u (gesture=${request.hasGesture()})")
                if (clean && !u.startsWith("http://") && !u.startsWith("https://")) {
                    Log.i(TAG, "non-http scheme swallowed: $u")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                super.onPageStarted(view, u, favicon)
                Log.i(TAG, "onPageStarted: $u")
            }

            override fun onPageFinished(view: WebView?, u: String?) {
                super.onPageFinished(view, u)
                Log.i(TAG, "onPageFinished: $u title=${view?.title}")
                view?.evaluateJavascript(
                    "(function(){var b=document.body;return JSON.stringify({url:location.href,txtLen:b?b.innerText.length:-1,txt:b?b.innerText.slice(0,160):'',iframes:document.querySelectorAll('iframe').length,scripts:document.querySelectorAll('script').length})})()"
                ) { res -> Log.i(TAG, "PAGE_INFO: $res") }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    Log.e(TAG, "MAIN_FRAME_ERROR: url=${request.url} code=${error?.errorCode} desc=${error?.description}")
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true || errorResponse?.statusCode in listOf(403, 406, 451)) {
                    Log.e(TAG, "HTTP_ERROR: main=${request?.isForMainFrame} url=${request?.url} status=${errorResponse?.statusCode}")
                }
            }

            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                Log.w(TAG, "LEGACY_ERR: code=$errorCode desc=$description url=$failingUrl")
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.w(TAG, "CONSOLE_ERR [${consoleMessage.lineNumber()}]: ${consoleMessage.message()}")
                }
                return true
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                Log.i(TAG, "onCreateWindow isDialog=$isDialog gesture=$isUserGesture")
                if (!clean) return false
                val hit = view.hitTestResult.extra
                if (!hit.isNullOrBlank() && hit.startsWith("http")) {
                    Log.i(TAG, "onCreateWindow hit url -> $hit")
                    view.loadUrl(hit)
                    return false
                }
                val temp = WebView(view.context)
                temp.settings.javaScriptEnabled = true
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        val u = request.url.toString()
                        Log.i(TAG, "onCreateWindow captured url: $u")
                        if (u.startsWith("http://") || u.startsWith("https://")) view.loadUrl(u)
                        temp.destroy()
                        return true
                    }
                    override fun onPageStarted(v: WebView?, u: String?, favicon: Bitmap?) {
                        if (!u.isNullOrBlank()) {
                            Log.i(TAG, "onCreateWindow pageStarted url: $u")
                            view.loadUrl(u)
                        }
                    }
                }
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = temp
                resultMsg.sendToTarget()
                return true
            }
        }

        wv.loadUrl(url)

        val autoClick = intent.getStringExtra("autoClick")
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var count = 0
        val tick = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                count++
                webView.evaluateJavascript(
                    "(function(){try{var b=document.body;var r={url:location.href,title:document.title,txtLen:b?b.innerText.length:-1,txt:b?b.innerText.slice(0,120):'',iframes:Array.from(document.querySelectorAll('iframe')).map(f=>f.src).slice(0,4)};var ac=${autoClick?.let { "'$it'" } ?: "null"};if(ac){var els=Array.from(document.querySelectorAll('button,a,div[role=button],span'));var t=els.find(e=>(e.innerText||'').trim().indexOf(ac)>=0 && (e.innerText||'').length<30);if(t){t.click();r.clicked=true}}return JSON.stringify(r)}catch(e){return 'ERR:'+e.message}})()"
                ) { res -> Log.i(TAG, "TICK#$count: $res") }
                if (count < 7) handler.postDelayed(this, 5000)
            }
        }
        handler.postDelayed(tick, 4000)
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        const val TAG = "WebProbe"
        fun cleanMobileUa(raw: String): String {
            // 去掉 Android WebView 特征 "; wv" 与 "Version/4.0"，让站点按普通手机 Chrome 渲染
            return raw.replace("; wv", "").replace(Regex("Version/[0-9.]+\\s*"), "")
        }
    }
}
