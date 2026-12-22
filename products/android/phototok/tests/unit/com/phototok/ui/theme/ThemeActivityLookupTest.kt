package com.phototok.ui.theme

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The theme finds its Activity through any wrappers; a context without one is skipped, not a crash. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThemeActivityLookupTest {

    @Test
    fun findsTheActivityThroughWrappers() {
        val activity: Activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        assertSame(activity, activity.findActivity())
        assertSame(activity, ContextWrapper(ContextWrapper(activity)).findActivity())
    }

    @Test
    fun aContextWithoutAnActivityGivesNull() {
        assertNull(ContextWrapper(RuntimeEnvironment.getApplication()).findActivity())
    }
}
