package com.rustvnt.remote

import android.graphics.Color
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceInstrumentedTest {
    @Test fun connectionStatusUpdatesKeepTheEditedFormAndAdvancedControls() {
        ActivityScenario.launch(MainActivity::class.java).use {scenario->
            scenario.onActivity {activity->
                val model=ViewModelProvider(activity)[RemoteModel::class.java]
                val address=activity.findViewById<EditText>(R.id.quickAddress)
                address.setText("pc.local:29875");address.setSelection(3)
                val root=activity.findViewById<View>(R.id.homeContent)
                val body=root.findViewWithTag<android.widget.LinearLayout>("quick-advanced-body")
                val toggle=root.findViewWithTag<View>("quick-advanced-toggle")
                assertEquals("Collapsed advanced settings must not allocate their controls",0,body.childCount)
                model.listener?.invoke("closed")
                assertSame("Session status must preserve the edited form",address,activity.findViewById(R.id.quickAddress))
                assertEquals(3,address.selectionStart)
                toggle.performClick()
                assertTrue("First expansion must build usable settings",body.childCount>0)
                val first=body.getChildAt(0)
                toggle.performClick();toggle.performClick()
                assertSame("Repeated expansion must reuse its controls",first,body.getChildAt(0))
                model.listener?.invoke("client://closed")
                assertSame(address,activity.findViewById(R.id.quickAddress))
                assertSame(body,root.findViewWithTag("quick-advanced-body"))
                assertEquals(3,address.selectionStart)
            }
        }
    }
    @Test fun workspaceAvoidsSystemBarsAndLargeScreensKeepSystemOrientation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            repeat(40) {
                var ready = false
                scenario.onActivity { activity ->
                    val root = activity.findViewById<View>(R.id.root)
                    val frame = activity.findViewById<View>(R.id.workspaceFrame)
                    val toolbar = activity.findViewById<View>(R.id.homeToolbar)
                    val scroll = activity.findViewById<View>(R.id.homeScroll)
                    val insets = ViewCompat.getRootWindowInsets(root)
                    if (insets != null && frame.width > 0 && scroll.height > 0) {
                        val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        assertTrue(frame.left >= safe.left && frame.top >= safe.top)
                        assertTrue(frame.right <= root.width - safe.right && frame.bottom <= root.height - safe.bottom)
                        assertTrue("toolbar must not cover the form", scroll.top >= toolbar.bottom)
                        assertEquals(if(activity.resources.configuration.smallestScreenWidthDp >= 600 || activity.isInMultiWindowMode)
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
                        ready = true
                    }
                }
                if (ready) return@use
                Thread.sleep(100)
            }
            fail("workspace did not finish applying system insets")
        }
    }

    @Test fun fourSidebarPagesKeepConnectionDraftAndBackClosesDrawerFirst() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val expected=mapOf(R.id.navRemote to "远程控制",R.id.navDevices to "设备列表",R.id.navSettings to "设置",R.id.navServers to "服务端")
                expected.forEach { (id,title)->assertEquals(title,activity.findViewById<TextView>(id).text.toString()) }
                activity.findViewById<EditText>(R.id.quickAddress).setText("[2001:db8::1]:40000")
                activity.findViewById<EditText>(R.id.quickPassword).apply {
                    setText("draft-password")
                    assertTrue("password must be masked by default",transformationMethod is android.text.method.PasswordTransformationMethod)
                }
                for(id in listOf(R.id.navDevices,R.id.navSettings,R.id.navServers))activity.findViewById<View>(id).performClick()
                assertEquals("服务端",activity.findViewById<TextView>(R.id.toolbarPage).text.toString())
                activity.onBackPressedDispatcher.onBackPressed()
                assertEquals("远程控制",activity.findViewById<TextView>(R.id.toolbarPage).text.toString())
                assertEquals("[2001:db8::1]:40000",activity.findViewById<EditText>(R.id.quickAddress).text.toString())
                assertEquals("draft-password",activity.findViewById<EditText>(R.id.quickPassword).text.toString())
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals("[2001:db8::1]:40000",activity.findViewById<EditText>(R.id.quickAddress).text.toString())
                assertNull(ViewModelProvider(activity)[RemoteModel::class.java].info)
                val root=activity.findViewById<DrawerLayout>(R.id.root)
                if(activity.resources.configuration.screenWidthDp<840){
                    root.openDrawer(GravityCompat.START,false)
                    activity.onBackPressedDispatcher.onBackPressed()
                }else assertEquals(View.VISIBLE,activity.findViewById<View>(R.id.sidebarHost).visibility)
            }
            repeat(30) {
                var closed=false
                scenario.onActivity { activity -> closed=!activity.findViewById<DrawerLayout>(R.id.root).isDrawerOpen(GravityCompat.START) }
                if(closed)return@use
                Thread.sleep(100)
            }
            fail("drawer did not close after Back")
        }
    }
    @Test fun desktopLightAndDarkTokensSwitchWithoutLosingTheDraft() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val previous=Appearance.mode(context)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.findViewById<EditText>(R.id.quickAddress).setText("pc.local")
                    Appearance.set(activity,"dark")
                }
                waitForColor(scenario,"#0F1218")
                scenario.onActivity {activity->
                    assertEquals("pc.local",activity.findViewById<EditText>(R.id.quickAddress).text.toString())
                    assertEquals(Color.parseColor("#5D7CFF"),ContextCompat.getColor(activity,R.color.vnt_brand))
                    Appearance.set(activity,"light")
                }
                waitForColor(scenario,"#F4F6FA")
                scenario.onActivity {activity->assertEquals(Color.parseColor("#2F61F0"),ContextCompat.getColor(activity,R.color.vnt_brand))}
            }
        } finally {InstrumentationRegistry.getInstrumentation().runOnMainSync {Appearance.set(context,previous)}}
    }
    private fun waitForColor(scenario:ActivityScenario<MainActivity>,color:String) {
        repeat(40){
            var matches=false
            scenario.onActivity {matches=ContextCompat.getColor(it,R.color.vnt_bg)==Color.parseColor(color)}
            if(matches)return
            Thread.sleep(100)
        }
        fail("appearance did not change to $color")
    }
}
