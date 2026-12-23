package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EnginePreferencesTest {
  @Test
  fun defaultsToKeepCpuAwakeAndPersistsChanges() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences(EnginePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

    val preferences = EnginePreferences(context)
    assertTrue(preferences.keepCpuAwake.value)

    preferences.setKeepCpuAwake(false)
    assertFalse(preferences.keepCpuAwake.value)
    assertFalse(EnginePreferences(context).keepCpuAwake.value)

    preferences.setKeepCpuAwake(true)
    assertTrue(preferences.keepCpuAwake.value)
    assertTrue(EnginePreferences(context).keepCpuAwake.value)
  }
}
