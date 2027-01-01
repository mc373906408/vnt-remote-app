package com.rustvnt.remote

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

/** Shared Rust workspace. Surface, gestures, system IME and audio stay native. */
class SharedMobileActivity : AppCompatActivity() {
    companion object { private const val HOST = "vnt-mobile.local" }
    internal lateinit var model: RemoteModel
        private set
    internal lateinit var canvas: RemoteCanvas
        private set
    internal lateinit var web: WebView
        private set
    private lateinit var input: InputBatch
    private lateinit var keyboard: RemoteKeyboardView
    private val viewport = RectF()
    private var pageReady = false
    private var localEditing = false
    private var visible = false
    private var fullscreen = false
    private var clipboardDownloadPending = false
    private val pending = ArrayDeque<Pair<String, String>>()

    @SuppressLint("SetJavaScriptEnabled") // Only intercepted, bundled assets can load.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.enableEdgeToEdge(window)
        model = ViewModelProvider(this)[RemoteModel::class.java]
        input = InputBatch(model)
        canvas = RemoteCanvas(this).apply { bind(model, input) }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(11,17,26)) }
        // The WebView reports its viewport relative to its own origin. Move the
        // video, web controls and keyboard together so hit testing stays aligned.
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        root.addView(canvas, FrameLayout.LayoutParams(1, 1))
        web = object : WebView(this) {
            private var nativeGesture = false
            @SuppressLint("ClickableViewAccessibility")
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    nativeGesture = model.info != null && viewport.contains(event.x,event.y) && keyboard.visibility != View.VISIBLE
                }
                if (nativeGesture) {
                    val local = MotionEvent.obtain(event)
                    local.offsetLocation(-viewport.left,-viewport.top)
                    canvas.dispatchTouchEvent(local)
                    local.recycle()
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) nativeGesture=false
                    return true
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.textZoom=100
            addJavascriptInterface(Shell(),"VntNative")
            webViewClient=object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view:WebView, request:WebResourceRequest):Boolean = !trusted(request.url)
                override fun shouldInterceptRequest(view:WebView, request:WebResourceRequest):WebResourceResponse {
                    val uri=request.url
                    if (!trusted(uri)) return blocked()
                    val path=uri.path?.removePrefix("/") ?: return blocked()
                    if (path.isEmpty() || path.split('/').any { it==".." || it.isEmpty() } || path.contains('\\')) return blocked()
                    val mime=when { path.endsWith(".wasm")->"application/wasm";path.endsWith(".js")->"text/javascript";path.endsWith(".css")->"text/css";path.endsWith(".html")->"text/html";else->"application/json" }
                    return try { WebResourceResponse(mime,"UTF-8",assets.open("mobile-ui/$path")) }
                    catch (_: java.io.IOException) { blocked() }
                }
            }
        }
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT))
        keyboard=RemoteKeyboardView(this).apply {
            visibility=View.GONE
            bind(allowed={model.canInput && window.decorView.hasWindowFocus()},
                route={"${model.epoch}:${model.activeStream}:${model.screen?.optInt("generation")}:${model.revision}"},
                release={input.release()}, send={scan,down->input.key(scan.code,scan.extended,down)})
            close={visibility=View.GONE}
        }
        root.addView(keyboard,FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.WRAP_CONTENT,Gravity.BOTTOM))
        setContentView(root)
        fullscreen=savedInstanceState?.getBoolean("sharedFullscreen") ?: false
        applyFullscreen()
        canvas.onViewChanged=::reportView
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if(keyboard.isVisible){keyboard.visibility=View.GONE;keyboard.cancelComposition()}
                else if(fullscreen){fullscreen=false;applyFullscreen();reportView()}
                else if(model.info!=null || model.connecting){canvas.release();model.disconnect()}
                else {isEnabled=false;onBackPressedDispatcher.onBackPressed()}
            }
        })
        web.loadUrl("https://$HOST/index.html")
        if (Build.VERSION.SDK_INT>=37 && checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK")!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf("android.permission.ACCESS_LOCAL_NETWORK"),7)
        }
    }
    private fun trusted(uri:Uri):Boolean=uri.scheme=="https" && uri.host==HOST
    private fun blocked()=WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(ByteArray(0)))
    private fun applyFullscreen() {
        val controller=WindowCompat.getInsetsController(window,window.decorView)
        controller.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if(fullscreen)controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
    }
    private fun reportView() {
        if(!::web.isInitialized || isDestroyed)return
        emit("ui://view",JSONObject().put("fullscreen",fullscreen).put("trackpad",canvas.trackpad).put("movePicture",canvas.movePicture).toString())
    }
    private fun nativeEvent(event:String,payload:String) {
        if(event=="client://closed") {fullscreen=false;applyFullscreen();reportView()}
        if(event=="client://closed" || event=="client://error")clipboardDownloadPending=false
        if(event=="client://clipboard" && clipboardDownloadPending && visible) {
            clipboardDownloadPending=false
            val value=JSONObject(payload)
            if(value.optLong("epoch")==model.epoch && value.has("text")) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("VNT Remote",value.getString("text")))
                emit("ui://notice",JSONObject().put("message","已复制远端文本").toString())
            }
        }
        emit(event,payload)
    }
    private fun emit(event:String,payload:String) {
        if (!pageReady) { if(pending.size>=256)pending.removeFirst();pending.addLast(event to payload);return }
        web.evaluateJavascript("window.vntEvent(${JSONObject.quote(event)},${JSONObject.quote(payload)})",null)
    }
    private fun updateNative() {
        val orientation=if(resources.configuration.smallestScreenWidthDp>=600 || isInMultiWindowMode)ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else if(model.info!=null)ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if(requestedOrientation!=orientation)requestedOrientation=orientation
        model.screen?.let { canvas.remoteSize(it.optInt("width",1920),it.optInt("height",1080)) }
        canvas.syncInputAvailability()
        keyboard.sync(model.info?.optString("remoteSystem") ?: "")
    }
    private inner class Shell {
        @JavascriptInterface fun postMessage(text:String) {
            if (text.length>5*1024*1024) return
            runOnUiThread {
                if (isDestroyed || !trusted((web.url ?: "").toUri())) return@runOnUiThread
                try { receive(JSONObject(text)) }
                catch (e:RuntimeException) { emit("client://error",JSONObject().put("epoch",model.epoch).put("reason",e.message ?: "操作失败").toString()) }
            }
        }
    }
    private fun receive(value:JSONObject) {
        when(value.getString("op")) {
            "uiReady" -> {
                pageReady=true
                pending.clear()
                emit("ui://snapshot",model.bridge.snapshot())
                emit("ui://workspace",model.config.toString())
                emit("ui://foreground",JSONObject().put("visible",visible).toString())
                updateNative()
                reportView()
            }
            "uiViewport" -> {
                val scale=resources.displayMetrics.density
                val x=value.getDouble("x").toFloat()*scale;val y=value.getDouble("y").toFloat()*scale
                val width=value.getDouble("width").toFloat()*scale;val height=value.getDouble("height").toFloat()*scale
                if (!listOf(x,y,width,height).all {it.isFinite()} || width<1 || height<1) return
                viewport.set(x.coerceIn(0f,web.width.toFloat()),y.coerceIn(0f,web.height.toFloat()),(x+width).coerceIn(0f,web.width.toFloat()),(y+height).coerceIn(0f,web.height.toFloat()))
                canvas.layoutParams=FrameLayout.LayoutParams(viewport.width().roundToInt().coerceAtLeast(1),viewport.height().roundToInt().coerceAtLeast(1)).apply {leftMargin=viewport.left.roundToInt();topMargin=viewport.top.roundToInt()}
            }
            "uiTextFocus" -> {localEditing=value.optBoolean("active");if(localEditing)input.release()}
            "uiView" -> {
                canvas.release()
                when(value.optString("action")) {
                    "fit"->canvas.resetZoom()
                    "original"->{model.viewState.original();canvas.refreshView()}
                    "trackpad"->{canvas.trackpad=!canvas.trackpad}
                    "movePicture"->{canvas.movePicture=!canvas.movePicture}
                    "fullscreen"->{fullscreen=!fullscreen;applyFullscreen()}
                };reportView()
            }
            "uiKeys" -> {
                val target=value.getJSONObject("route");val screen=model.screen
                if(!model.canInput || screen==null || !window.decorView.hasWindowFocus() || target.optLong("epoch")!=model.epoch || target.optInt("streamId")!=model.activeStream || target.optInt("generation")!=screen.optInt("generation") || target.optLong("revision")!=model.revision)return
                val array=value.getJSONArray("keys");if(array.length() !in 1..8)return
                val keys=(0 until array.length()).map {array.getInt(it)}
                if(keys.any {it !in 1..511 || it and 255==0} || keys.toSet().size!=keys.size)return
                input.release();keys.forEach {input.key(it and 255,it and 256!=0,true)};keys.reversed().forEach {input.key(it and 255,it and 256!=0,false)}
            }
            "uiClipboard" -> {
                if(!model.canInput || value.optLong("epoch")!=model.epoch)return
                if(value.optString("action")=="upload") {
                    val text=getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
                    if(text.isNullOrEmpty())emit("ui://notice",JSONObject().put("message","本地剪贴板没有文本").toString())
                    else if(model.clipboard(text))emit("ui://notice",JSONObject().put("message","已同步到远端").toString())
                } else if(value.optString("action")=="download") {clipboardDownloadPending=true;if(!model.clipboard())clipboardDownloadPending=false}
            }
            "uiConnect" -> model.connect(value.getJSONObject("connection"))
            "uiSaveConfig" -> {
                try {model.replaceWorkspace(value.getJSONObject("config"));emit("ui://workspace",model.config.toString())}
                catch(e:RuntimeException){emit("ui://workspaceError",JSONObject().put("reason",e.message ?: "配置保存失败").toString())}
            }
            "uiDisconnect" -> {canvas.release();keyboard.cancelComposition();keyboard.visibility=View.GONE;model.disconnect()}
            "uiKeyboard" -> {if(model.canInput)keyboard.isVisible=!keyboard.isVisible}
            "uiText" -> model.clipboard(value.getString("text"),true)
            "uiCommand" -> {
                val command=value.getJSONObject("command")
                if(command.optString("op")=="selectScreen")model.chooseScreen(command.getInt("streamId"))
                else model.bridge.command(command.toString())
            }
        }
    }
    override fun onStart() {
        super.onStart();visible=true
        model.nativeListener=::nativeEvent;model.listener={event->
            updateNative()
            if(event=="error" && model.error.isNotEmpty())emit("client://error",JSONObject().put("epoch",model.epoch).put("reason",model.error).toString())
        };model.foreground(true)
        web.onResume()
        if(pageReady)emit("ui://snapshot",model.bridge.snapshot())
        emit("ui://foreground","{\"visible\":true}")
    }
    override fun onStop() {
        visible=false;clipboardDownloadPending=false;canvas.release();keyboard.cancelComposition();keyboard.visibility=View.GONE
        if(!isChangingConfigurations)model.foreground(false)
        emit("ui://foreground","{\"visible\":false}")
        model.nativeListener=null;model.listener=null;web.onPause();super.onStop()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus && ::input.isInitialized) {input.release();keyboard.cancelComposition()}
    }
    override fun onDestroy() {
        canvas.onViewChanged=null;input.clear();canvas.release();web.removeJavascriptInterface("VntNative");web.destroy();super.onDestroy()
    }
    override fun onSaveInstanceState(outState:Bundle) {outState.putBoolean("sharedFullscreen",fullscreen);super.onSaveInstanceState(outState)}
    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        if(::model.isInitialized && model.canInput && !localEditing && window.decorView.hasWindowFocus()) {
            val scan=Keymap.scan(event.keyCode)
            if(scan!=null && (event.action==KeyEvent.ACTION_DOWN || event.action==KeyEvent.ACTION_UP)) {input.key(scan.code,scan.extended,event.action==KeyEvent.ACTION_DOWN);return true}
        }
        return super.dispatchKeyEvent(event)
    }
}
