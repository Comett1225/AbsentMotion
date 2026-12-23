package android.webkit

import android.content.Context

class WebSettings {
    var javaScriptEnabled = false
    var blockNetworkLoads = false
    var domStorageEnabled = false
    var mediaPlaybackRequiresUserGesture = true
    var allowFileAccess = false
    var allowContentAccess = false
    var userAgentString: String? = null
    var loadWithOverviewMode = false
    var useWideViewPort = false
    var builtInZoomControls = false
    var displayZoomControls = false
}

interface WebResourceRequest {
    val url: android.net.Uri
    val isForMainFrame: Boolean
    val method: String
    val requestHeaders: Map<String, String>
}

open class RenderProcessGoneDetail {
    fun didCrash(): Boolean = false
}

open class WebViewClient {
    open fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
    open fun onPageFinished(view: WebView?, url: String?) {}
    open fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {}
    open fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean = false
}

open class WebView(context: Context) : android.view.View(context) {
    val settings = WebSettings()
    var webViewClient: WebViewClient = WebViewClient()
    val url: String? get() = null
    fun loadUrl(url: String) = Unit
    fun loadDataWithBaseURL(baseUrl: String?, data: String, mimeType: String?, encoding: String?, historyUrl: String?) = Unit
    fun evaluateJavascript(script: String, callback: ((String) -> Unit)?) = Unit
    fun canGoBack(): Boolean = false
    fun goBack() = Unit
    fun reload() = Unit
    fun stopLoading() = Unit
    fun destroy() = Unit
    fun setBackgroundColor(color: Int) = Unit
}
