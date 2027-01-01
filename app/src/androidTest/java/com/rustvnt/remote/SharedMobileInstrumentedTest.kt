package com.rustvnt.remote

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SharedMobileInstrumentedTest {
    // Continuous video can keep the main queue busy indefinitely. Resolve the
    // current Activity on the main thread, including after rotation or recreation.
    private fun ActivityScenario<SharedMobileActivity>.onUi(action: (SharedMobileActivity) -> Unit) {
        val task = FutureTask<Unit> { onActivity { action(it) } }
        assertTrue(Handler(Looper.getMainLooper()).post(task))
        try {
            task.get(5, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            task.cancel(false)
        }
    }

    private fun ActivityScenario<SharedMobileActivity>.awaitTransition(
        target: Stage,
        transition: (SharedMobileActivity) -> Unit
    ) {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val reached = CountDownLatch(1)
        var taskId = -1
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is SharedMobileActivity && activity.taskId == taskId && stage == target) {
                reached.countDown()
            }
        }
        try {
            onUi { activity ->
                taskId = activity.taskId
                monitor.addLifecycleCallback(callback)
                transition(activity)
            }
            assertTrue("Activity must reach $target", reached.await(15, TimeUnit.SECONDS))
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
    }

    private fun ActivityScenario<SharedMobileActivity>.evaluate(code: String): String {
        val ready = CountDownLatch(1)
        var result = ""
        onUi { activity ->
            activity.web.evaluateJavascript(code) { value ->
                result = value
                ready.countDown()
            }
        }
        assertTrue("WebView JavaScript must finish", ready.await(5, TimeUnit.SECONDS))
        return result
    }

    @Test fun virtualDisplayEditorTracksTheHostEvenWhenViewingTheOriginalScreen() {
        ActivityScenario.launch(SharedMobileActivity::class.java).use { scenario ->
            fun js(code: String) = scenario.evaluate(code)
            fun expect(expression: String, expected: String = "true") {
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (SystemClock.elapsedRealtime() < deadline) {
                    if (js(expression) == expected) return
                    SystemClock.sleep(50)
                }
                assertEquals(expression, expected, js(expression))
            }

            expect("!!document.getElementById('connect')")
            js("""
                window.sendDisplayEvent = (event, data) => window.vntEvent(event, JSON.stringify(data));
                const original = {streamId: 1, available: true, virtualDisplay: null};
                const extra = {streamId: 2, available: true, virtualDisplay: {
                    mode: 'extend', width: 2560, height: 1440, hz: 120, hiDpi: true
                }};
                window.updateDisplays = (revision, enabled) => sendDisplayEvent('client://media', {
                    type: 'screensState', activeStreamId: 1, revision,
                    screens: enabled ? [original, extra] : [original]
                });
                sendDisplayEvent('ui://foreground', {visible: true});
                sendDisplayEvent('client://connected', {screens: [original, extra], capabilities: 96, viewOnly: false});
            """.trimIndent())
            val toggle = "document.getElementById('virtual-display-toggle')"
            val panel = "document.querySelector('section[aria-label=虚拟屏设置]')"
            val fields = "Array.from($panel?.querySelectorAll('input,select') ?? [], " +
                "e => e.type === 'checkbox' ? e.checked : Number(e.value))"
            fun preset(label: String, width: Int, height: Int) {
                js("Array.from($panel.querySelectorAll('button')).find(e => e.textContent === '$label').click()")
                expect(fields, "[$width,$height,120,true]")
            }
            val pixels = JSONArray(js("[screen.width,screen.height].map(n => Math.ceil(Math.round(n*devicePixelRatio)/2)*2)"))
            val screenWidth = pixels.getInt(0)
            val screenHeight = pixels.getInt(1)
            expect("$toggle?.disabled === false")
            js("$toggle.click()")
            expect(fields, "[2560,1440,120,true]")
            preset("1080p", 1920, 1080)
            preset("旋转", 1080, 1920)
            preset("4K", 3840, 2160)
            preset("32:9", 5120, 1440)
            preset("21:9", 3440, 1440)
            preset("跟随主控", screenWidth, screenHeight)
            preset("2K", 2560, 1440)
            js("""
                const width = $panel.querySelector('input');
                width.value = '3440';
                width.dispatchEvent(new Event('input', {bubbles: true}));
                updateDisplays(2, true);
            """.trimIndent())
            expect(fields, "[3440,1440,120,true]")
            js("$toggle.click()")
            expect("!$panel")
            js("$toggle.click()")
            expect(fields, "[2560,1440,120,true]")
            js("updateDisplays(3, false)")
            expect(fields, "[$screenWidth,$screenHeight,60,false]")
            js("updateDisplays(4, true)")
            expect(fields, "[2560,1440,120,true]")
        }
    }

    @Test fun sharedClipboardRoundTripUsesTheSystemClipboardOnRequest() {
        val host=InstrumentationRegistry.getArguments().getString("fixtureHost")
        assumeNotNull(host)
        ActivityScenario.launch(SharedMobileActivity::class.java).use {scenario->
            fun js(code: String) = scenario.evaluate(code)
            fun waitFor(message:String,predicate:()->Boolean) {val end=System.currentTimeMillis()+20_000;while(System.currentTimeMillis()<end){if(predicate())return;Thread.sleep(100)};fail(message)}
            waitFor("Shared workspace must mount"){js("Boolean(document.getElementById('connect'))")=="true"}
            val clipboard=InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java)
            var original:ClipData?=null
            scenario.onUi {original=clipboard.primaryClip}
            try {
                scenario.onUi {activity->
                    activity.model.saveSettings(JSONObject().put("encoderMode","software").put("codec","h264").put("width",640).put("height",360).put("fps",15).put("bitrate",1000).put("audio",false))
                }
                val values=JSONObject().put("host",host).put("port","39875").put("password","android-test")
                js("(()=>{const values=$values;for(const [id,value] of Object.entries(values)){const field=document.getElementById(id);field.value=value;field.dispatchEvent(new Event('input',{bubbles:true}));}document.getElementById('connect').click()})()")
                // The toolbar may be enabled before rotation gives the new window
                // clipboard access. The model survives listener replacement.
                waitFor("Clipboard toolbar and focused video must be ready") {
                    var ready = false
                    scenario.onUi {
                        ready = it.web.hasWindowFocus() && it.model.canInput &&
                            it.model.renderStats.optLong("framesTotal") >= 5
                    }
                    ready && js("document.getElementById('clipboard-upload')?.disabled === false") == "true"
                }
                val text="VNT mobile clipboard QA 中文🙂"
                scenario.onUi {clipboard.setPrimaryClip(ClipData.newPlainText("QA",text))}
                js("document.getElementById('clipboard-upload').click()")
                waitFor("System clipboard must travel to the fixture and back through the shared core") {
                    var received = false
                    scenario.onUi { received = it.model.clipboardText == text }
                    received
                }
                scenario.onUi {clipboard.setPrimaryClip(ClipData.newPlainText("QA","keep-local-until-requested"))}
                Thread.sleep(250)
                scenario.onUi {assertEquals("Unsolicited remote updates must not replace the local clipboard","keep-local-until-requested",clipboard.primaryClip?.getItemAt(0)?.text?.toString())}
                js("document.getElementById('clipboard-download').click()")
                waitFor("Download must write the remote text into the system clipboard"){var copied=false;scenario.onUi {copied=clipboard.primaryClip?.getItemAt(0)?.text?.toString()==text};copied}
                scenario.awaitTransition(Stage.RESUMED) { it.recreate() }
                waitFor("Clipboard toolbar must recover after recreation"){js("Boolean(document.getElementById('clipboard-download') && !document.getElementById('clipboard-download').disabled)")=="true"}
                scenario.onUi {clipboard.setPrimaryClip(ClipData.newPlainText("QA","after-recreation"))}
                js("document.getElementById('clipboard-download').click()")
                waitFor("Recreated platform must handle a new explicit download"){var copied=false;scenario.onUi {copied=clipboard.primaryClip?.getItemAt(0)?.text?.toString()==text};copied}
            } finally {
                scenario.onUi {
                    it.model.disconnect()
                    if(original!=null)clipboard.setPrimaryClip(original!!)
                    else if(Build.VERSION.SDK_INT>=28)clipboard.clearPrimaryClip()
                    else clipboard.setPrimaryClip(ClipData.newPlainText("",""))
                }
            }
        }
    }
    @Test fun sharedWorkspacePersistsDevicesSettingsAndValidatedMappings() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val launcher=context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertEquals("Shared workspace must be the installed launcher",SharedMobileActivity::class.java.name,launcher?.component?.className)
        ActivityScenario.launch(SharedMobileActivity::class.java).use {scenario->
            fun js(code: String) = scenario.evaluate(code)
            fun waitFor(message:String,predicate:()->Boolean) {val end=System.currentTimeMillis()+20_000;while(System.currentTimeMillis()<end){if(predicate())return;Thread.sleep(100)};fail(message+"; DOM="+js("document.body.innerText"))}
            fun click(id:String){js("document.getElementById("+JSONObject.quote(id)+").click()")}
            fun field(key:String,value:String) {js("(()=>{const e=document.querySelector('[data-field=\""+key+"\"]');e.value="+JSONObject.quote(value)+";e.dispatchEvent(new Event(e.tagName==='SELECT'?'change':'input',{bubbles:true}));})()")}
            waitFor("Shared workspace must mount"){js("Boolean(document.getElementById('new-device'))")=="true"}
            var original=JSONObject();scenario.onUi {original=JSONObject(it.model.config.toString())}
            try {
                click("new-device");field("name","共享设备 QA");field("host","192.0.2.10");field("port","29875");field("password","workspace-qa");click("save-device")
                waitFor("Device must commit through native secure storage"){var saved=false;scenario.onUi {saved=(0 until it.model.saved.length()).any {i->it.model.saved.getJSONObject(i).optString("name")=="共享设备 QA"}};saved}
                scenario.recreate()
                waitFor("Persisted shared device list must restore after WebView recreation"){js("document.body.innerText.includes('共享设备 QA')")=="true"}
                click("tab-settings");field("fps","60");click("save-settings")
                waitFor("Shared settings must commit"){var saved=false;scenario.onUi{saved=it.model.settings.optInt("fps")==60};saved}
                click("tab-keymaps");click("add-keymap-rule")
                js("(()=>{const e=document.querySelector('[aria-label=\"来源键 0\"]');e.value='NoSuchKey';e.dispatchEvent(new Event('input',{bubbles:true}));})()");click("save-keymap")
                waitFor("Invalid mapping must be rejected visibly"){js("document.getElementById('session-error')?.textContent.includes('未知键位') || false")=="true"}
                js("(()=>{const e=document.querySelector('[aria-label=\"来源键 0\"]');e.value='CapsLock';e.dispatchEvent(new Event('input',{bubbles:true}));})()");click("save-keymap")
                waitFor("Valid shared mapping must commit"){var saved=false;scenario.onUi{saved=it.model.config.optJSONObject("keymaps")?.optJSONObject("default")?.optJSONArray("rules")?.optJSONObject(0)?.optString("from")=="CapsLock"};saved}
                scenario.recreate()
                waitFor("Shared UI must recover after saving configuration"){js("Boolean(document.getElementById('tab-keymaps'))")=="true"}
                scenario.onUi {assertEquals(60,it.model.settings.optInt("fps"));assertEquals("Esc",it.model.config.getJSONObject("keymaps").getJSONObject("default").getJSONArray("rules").getJSONObject(0).getString("to"))}
            } finally {scenario.onUi {it.model.replaceWorkspace(original)}}
        }
    }
    @Test @SdkSuppress(minSdkVersion=26)
    fun dioxusControlsNativeVideoAndRestoresTheSameSession() {
        val host=InstrumentationRegistry.getArguments().getString("fixtureHost")
        assumeNotNull(host)
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(SharedMobileActivity::class.java).use {scenario->
            fun js(code: String) = scenario.evaluate(code)
            fun waitFor(message:String,predicate:()->Boolean) {
                val deadline=System.currentTimeMillis()+25_000
                while(System.currentTimeMillis()<deadline){if(predicate())return;Thread.sleep(100)}
                fail("$message; DOM="+js("JSON.stringify({text:document.body.innerText,focused:document.activeElement?.id,input:document.getElementById('remote-text')?.value,ime:window.__imeEvents})"))
            }
            waitFor("Rust UI must mount"){js("Boolean(document.getElementById('connect'))")=="true"}
            scenario.onUi {it.model.saveSettings(JSONObject().put("encoderMode","software").put("codec","h264").put("width",640).put("height",360).put("fps",15).put("bitrate",1000).put("audio",false))}
            val values=JSONObject().put("host",host).put("port","39875").put("password","android-test")
            js("(()=>{const values=$values;for(const [id,value] of Object.entries(values)){const field=document.getElementById(id);field.value=value;field.dispatchEvent(new Event('input',{bubbles:true}));}document.getElementById('connect').click();return true})()")
            waitFor("Shared core must decode frames"){var ready=false;scenario.onUi {ready=it.model.info!=null && it.model.renderStats.optLong("framesTotal")>=5};ready}
            waitFor("Rust toolbar must reflect the native session"){js("Boolean(document.getElementById('keyboard') && !document.getElementById('keyboard').disabled)")=="true"}
            js("document.getElementById('view-original').click()")
            waitFor("Original size must reach the native viewport"){var ready=false;scenario.onUi{ready= !it.model.viewState.fitting};ready}
            js("document.getElementById('view-fit').click()")
            waitFor("Fit must reach the native viewport"){var ready=false;scenario.onUi{ready=it.model.viewState.fitting};ready}
            var originalTrackpad=false;scenario.onUi{originalTrackpad=it.canvas.trackpad}
            js("document.getElementById('view-trackpad').click()")
            waitFor("Touch mode must reach the native input layer"){var changed=false;scenario.onUi{changed=it.canvas.trackpad!=originalTrackpad};changed}
            js("document.getElementById('view-trackpad').click();document.getElementById('view-movePicture').click()")
            waitFor("Move picture must remain local"){var ready=false;scenario.onUi{ready=it.canvas.movePicture};ready}
            js("document.getElementById('view-movePicture').click();document.getElementById('view-fullscreen').click()")
            waitFor("Fullscreen must update the shared layout"){js("Boolean(document.querySelector('main.fullscreen'))")=="true"}
            js("document.getElementById('view-fullscreen').click();document.getElementById('shortcut-toggle').click()")
            waitFor("Shortcut controls must mount"){js("Array.from(document.querySelectorAll('button')).some(e=>e.textContent==='Ctrl+C')")=="true"}
            js("Array.from(document.querySelectorAll('button')).find(e=>e.textContent==='Ctrl+C').click();document.getElementById('shortcut-toggle').click()")
            js("document.getElementById('keyboard').click()")
            waitFor("The native keyboard and web controls must clear the system bars") {
                var inside = false
                scenario.onUi { activity ->
                    val decor = activity.window.decorView
                    val keyboard = decor.allViews.filterIsInstance<RemoteKeyboardView>().single()
                    if (!keyboard.isShown || keyboard.isLayoutRequested) return@onUi
                    val insets = ViewCompat.getRootWindowInsets(decor) ?: return@onUi
                    val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    val area = Rect(safe.left, safe.top, decor.width - safe.right, decor.height - safe.bottom)
                    val location = IntArray(2)
                    inside = listOf(keyboard, activity.web).all { view ->
                        view.getLocationInWindow(location)
                        area.contains(location[0], location[1], location[0] + view.width, location[1] + view.height)
                    }
                }
                inside
            }
            js("document.getElementById('keyboard').click()")
            var epoch=0L;var frames=0L
            scenario.onUi {activity->
                epoch=activity.model.epoch;frames=activity.model.renderStats.optLong("framesTotal")
                assertTrue(activity.canvas.width>100 && activity.canvas.height>80)
            }
            // Window PixelCopy excludes the separate SurfaceView layer. Capture
            // the display compositor to check video AND the WebView overlay.
            waitFor("Native video must be visible through the WebView viewport") {
                val viewport = Rect()
                scenario.onUi { activity ->
                    val location = IntArray(2)
                    activity.canvas.getLocationOnScreen(location)
                    viewport.set(0, 0, activity.canvas.width, activity.canvas.height)
                    viewport.offset(location[0], location[1])
                }
                val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return@waitFor false
                try {
                    if (!Rect(0, 0, bitmap.width, bitmap.height).contains(viewport)) return@waitFor false
                    val samples = mutableSetOf<Int>()
                    for (y in 1..4) for (x in 1..4) {
                        val pixel = bitmap.getPixel(
                            viewport.left + viewport.width() * x / 5,
                            viewport.top + viewport.height() * y / 5
                        )
                        samples += (Color.red(pixel) / 16 shl 8) or
                            (Color.green(pixel) / 16 shl 4) or (Color.blue(pixel) / 16)
                    }
                    samples.size >= 4
                } finally {
                    bitmap.recycle()
                }
            }
            val paste=AtomicReference<JSONObject?>()
            scenario.onUi {activity->
                val previous=activity.model.nativeListener
                activity.model.nativeListener={event,payload->previous?.invoke(event,payload);if(event=="client://paste")paste.set(JSONObject(payload))}
            }
            // Enter text through a real focus gesture so Chromium establishes
            // its served editor before the system InputConnection is created.
            val bounds=JSONObject(js("(()=>{const r=document.getElementById('remote-text').getBoundingClientRect();return JSON.stringify({x:r.x+r.width/2,y:r.y+r.height/2})})()").let {org.json.JSONTokener(it).nextValue() as String})
            var tapX=0f;var tapY=0f
            scenario.onUi {activity->
                val location=IntArray(2);activity.web.getLocationOnScreen(location)
                tapX=location[0]+bounds.getDouble("x").toFloat()*activity.resources.displayMetrics.density
                tapY=location[1]+bounds.getDouble("y").toFloat()*activity.resources.displayMetrics.density
            }
            val downTime=SystemClock.uptimeMillis()
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val event=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,tapX,tapY,0)
                instrumentation.sendPointerSync(event);event.recycle()
            }
            waitFor("System IME must focus the shared text field") {
                var acceptingText = false
                scenario.onUi { activity ->
                    val ime = activity.getSystemService(InputMethodManager::class.java)
                    val insets = ViewCompat.getRootWindowInsets(activity.web)
                    val visible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    acceptingText = activity.web.hasWindowFocus() && ime.isAcceptingText && visible
                }
                acceptingText && js("document.activeElement.id === 'remote-text'") == "true"
            }
            js("window.__imeEvents=[];for(const name of ['compositionstart','compositionupdate','compositionend','input'])document.getElementById('remote-text').addEventListener(name,e=>window.__imeEvents.push({name,value:e.target.value,composing:e.isComposing}))")
            lateinit var editor: InputConnection
            scenario.onUi { activity ->
                editor = checkNotNull(activity.web.onCreateInputConnection(EditorInfo()))
            }
            val handler = editor.handler ?: Handler(Looper.getMainLooper())
            fun edit(operation: InputConnection.() -> Boolean): Boolean {
                val task = FutureTask { editor.operation() }
                assertTrue("WebView must accept the IME callback", handler.post(task))
                return task.get(5, TimeUnit.SECONDS)
            }

            // The test acts as an IME. Batch the edits so the system keyboard cannot
            // finish our composition in response to the intermediate selection.
            assertTrue(edit { beginBatchEdit() })
            try {
                assertTrue(edit { setComposingText("a中", 1) })
                waitFor("Rust UI must receive IME composition") {
                    js("document.getElementById('remote-text').value === 'a中'") == "true"
                }
                assertTrue(edit { setComposingText("a中文", 1) })
                assertTrue(edit { finishComposingText() })
            } finally {
                edit { endBatchEdit() }
            }
            waitFor("Committing Chinese must replace the composing text once") {
                js("""
                    document.getElementById('remote-text').value === 'a中文' &&
                    window.__imeEvents.filter(e => e.name === 'compositionstart').length === 1 &&
                    window.__imeEvents.filter(e => e.name === 'compositionend').length === 1
                """.trimIndent()) == "true"
            }
            js("document.getElementById('send-text').click()")
            waitFor("Shared text must reach the remote paste handler"){paste.get()?.optBoolean("success")==true}
            js("document.getElementById('remote-text').blur()")
            scenario.awaitTransition(Stage.RESUMED) {
                frames = it.model.renderStats.optLong("framesTotal")
                it.recreate()
            }
            waitFor("WebView and Surface recreation must retain the session"){
                var ready=false;scenario.onUi {ready=it.model.epoch==epoch && it.model.renderStats.optLong("framesTotal")>frames};ready && js("Boolean(document.getElementById('keyboard') && !document.getElementById('keyboard').disabled)")=="true"
            }
            scenario.awaitTransition(Stage.STOPPED) { assertTrue(it.moveTaskToBack(true)) }
            scenario.onUi {assertFalse(it.model.foreground);frames=it.model.renderStats.optLong("framesTotal")}
            scenario.awaitTransition(Stage.RESUMED) { activity ->
                val manager = activity.getSystemService(ActivityManager::class.java)
                val current = manager.appTasks.single { task ->
                    val info = task.taskInfo ?: return@single false
                    @Suppress("DEPRECATION")
                    val id = if (Build.VERSION.SDK_INT >= 29) info.taskId else info.id
                    id == activity.taskId
                }
                current.moveToFront()
            }
            waitFor("Background resume must restore input and native frames"){
                var ready=false;scenario.onUi {ready=it.model.foreground && it.model.epoch==epoch && it.model.renderStats.optLong("framesTotal")>frames};ready && js("Boolean(document.getElementById('keyboard') && !document.getElementById('keyboard').disabled)")=="true"
            }
            js("document.getElementById('disconnect').click()")
            waitFor("Shared toolbar must disconnect"){var closed=false;scenario.onUi{closed=it.model.info==null};closed && js("Boolean(document.getElementById('connect'))")=="true"}
        }
    }
}
