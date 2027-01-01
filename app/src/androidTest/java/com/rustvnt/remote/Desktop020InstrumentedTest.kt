package com.rustvnt.remote

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Desktop020InstrumentedTest {
    @Test fun newAndSavedConnectionsResumeOverQuic() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val host = arguments.getString("fixtureHost")
        assumeTrue("Requires the desktop 0.2.0 synthetic fixture", host != null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: RemoteModel
            scenario.onActivity { model = ViewModelProvider(it)[RemoteModel::class.java] }
            fun waitFor(message: String, predicate: () -> Boolean) {
                val deadline = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < deadline) {
                    var ready = false
                    instrumentation.runOnMainSync { ready = predicate() }
                    if (ready) return
                    Thread.sleep(100)
                }
                var detail = ""
                instrumentation.runOnMainSync { detail = "${model.status} / ${model.error} / ${model.renderStats}" }
                fail("$message: $detail")
            }
            for (transport in listOf(null, "tcp", "hybrid", "quic")) {
                try {
                    scenario.onActivity {
                        // A compatibility check stays below emulator throughput limits.
                        // True device performance is measured separately.
                        val quality = JSONObject().put("encoderMode", "software").put("codec", "h264")
                            .put("width", 640).put("height", 360).put("fps", 15).put("bitrate", 1000)
                            .put("audio", false)
                        val device = JSONObject().put("name", "Desktop 0.2.0")
                            .put("host", host).put("port", 39875).put("password", "android-test")
                        if (transport != null) {
                            device.put("transport", transport)
                            quality.put("transport", transport).put("fec", false).put("hardwareDecode", false)
                        }
                        model.connect(device.put("quality", quality))
                    }
                    waitFor("$transport must decode and report its runtime encoder") {
                        model.info != null && model.renderStats.optLong("framesTotal") >= 5 &&
                            model.stats.optJSONObject("encoder") != null
                    }
                    var epoch = 0L
                    var frames = 0L
                    val decoders = CodecProbe.decoders(640, 360, 15)
                    scenario.onActivity { activity ->
                        assertTrue(activity.window.decorView.isHardwareAccelerated)
                        assertTrue("Hardware decoder: ${model.decoder}", (0 until decoders.length()).any {
                            val decoder = decoders.getJSONObject(it)
                            decoder.getBoolean("hardware") && decoder.getString("name") == model.decoder
                        })
                        assertTrue(model.controlOnline)
                        assertEquals("quic", model.info!!.getString("transport"))
                        assertEquals("h264", model.info!!.getString("codec"))
                        assertFalse(model.info!!.getBoolean("hardware"))
                        assertEquals(0, model.info!!.getInt("videoFormat"))
                        assertFalse(model.stats.getJSONObject("encoder").getBoolean("hardware"))
                        assertTrue(model.stats.getJSONObject("encoder").getString("name").isNotEmpty())
                        epoch = model.epoch
                        frames = model.renderStats.optLong("framesTotal")
                    }
                    scenario.recreate()
                    waitFor("$transport must resume on a recreated Surface") {
                        model.epoch == epoch && model.renderStats.optLong("framesTotal") > frames
                    }
                    scenario.moveToState(Lifecycle.State.CREATED)
                    waitFor("$transport must suspend in background") { !model.foreground }
                    instrumentation.runOnMainSync { frames = model.renderStats.optLong("framesTotal") }
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    waitFor("$transport must resume on the same session") {
                        model.foreground && model.epoch == epoch && model.renderStats.optLong("framesTotal") > frames
                    }
                } finally {
                    scenario.onActivity { model.disconnect() }
                }
            }
        }
    }
}
