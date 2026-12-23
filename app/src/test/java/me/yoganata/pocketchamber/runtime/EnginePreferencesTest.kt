package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

  @Test
  fun defaultsToPort3000AndPersistsValidPorts() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences(EnginePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

    val preferences = EnginePreferences(context)
    assertEquals(3000, preferences.serverPort.value)

    preferences.setServerPort(4321)
    assertEquals(4321, preferences.serverPort.value)
    assertEquals(4321, EnginePreferences(context).serverPort.value)

    preferences.setServerPort(EnginePreferences.MIN_SERVER_PORT)
    assertEquals(1024, EnginePreferences(context).serverPort.value)
    preferences.setServerPort(EnginePreferences.MAX_SERVER_PORT)
    assertEquals(65535, EnginePreferences(context).serverPort.value)

    assertThrows(IllegalArgumentException::class.java) { preferences.setServerPort(1023) }
    assertThrows(IllegalArgumentException::class.java) { preferences.setServerPort(65536) }
    assertEquals(65535, preferences.serverPort.value)
  }

  @Test
  fun invalidStoredPortFallsBackToDefault() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences(EnginePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit()
      .putInt(EnginePreferences.KEY_SERVER_PORT, 80)
      .commit()

    val preferences = EnginePreferences(context)
    assertEquals(EnginePreferences.DEFAULT_SERVER_PORT, preferences.serverPort.value)
  }
}
