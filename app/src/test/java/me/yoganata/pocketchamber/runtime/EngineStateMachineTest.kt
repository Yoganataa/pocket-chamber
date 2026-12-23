package me.yoganata.pocketchamber.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineStateMachineTest {
  @Test
  fun followsInstallStartConnectReadyStopTransitions() {
    val machine = EngineStateMachine(EngineState.NotInstalled)

    machine.installing(InstallStage.DOWNLOADING_RUNTIME, 25, 250, 1000, "downloading")
    val installing = machine.state.value as EngineState.Installing
    assertEquals(25, installing.percent)
    assertEquals(250L, installing.doneBytes)
    assertEquals(1000L, installing.totalBytes)
    assertEquals("downloading", installing.detail)

    machine.updateInstallProgress(InstallStage.EXTRACTING_RUNTIME, 150, -10, -5, "extracting")
    val clamped = machine.state.value as EngineState.Installing
    assertEquals(InstallStage.EXTRACTING_RUNTIME, clamped.stage)
    assertEquals(100, clamped.percent)
    assertEquals(0L, clamped.doneBytes)
    assertEquals(0L, clamped.totalBytes)
    assertTrue(machine.state.value.isActiveWork())

    machine.startingServer()
    assertEquals(EngineState.StartingServer, machine.state.value)

    machine.connecting(1)
    assertEquals(EngineState.Connecting(1), machine.state.value)
    machine.connecting(4)
    assertEquals(EngineState.Connecting(4), machine.state.value)

    machine.ready(port = 3000, openCodePort = 41234, openChamberVersion = "2.11.2", secure = true)
    assertEquals(
      EngineState.Ready(port = 3000, openCodePort = 41234, openChamberVersion = "2.11.2", secure = true),
      machine.state.value,
    )
    assertEquals("http://127.0.0.1:3000", (machine.state.value as EngineState.Ready).url)

    machine.stopped()
    assertEquals(EngineState.Stopped, machine.state.value)
  }

  @Test
  fun errorCanRetryThroughInstallingOrStartingServer() {
    val machine = EngineStateMachine(EngineState.Stopped)
    machine.installing(InstallStage.PREPARING, null, 0, 0, "checking")
    machine.error("download", "network down", "Retry when online")
    val error = machine.state.value as EngineState.Error
    assertEquals("download", error.step)
    assertEquals("network down", error.cause)
    assertEquals("Retry when online", error.hint)

    machine.startingServer()
    assertEquals(EngineState.StartingServer, machine.state.value)

    machine.error("server", "crashed", null)
    machine.installing(InstallStage.PREPARING, null, 0, 0, "reinstall")
    assertTrue(machine.state.value is EngineState.Installing)
  }

  @Test
  fun rejectsInvalidConnectingAndReadyTransitions() {
    val fresh = EngineStateMachine(EngineState.NotInstalled)
    assertThrows(IllegalStateException::class.java) {
      fresh.connecting(1)
    }
    assertThrows(IllegalStateException::class.java) {
      fresh.startingServer()
    }

    val starting = EngineStateMachine(EngineState.StartingServer)
    assertThrows(IllegalArgumentException::class.java) {
      starting.connecting(0)
    }
    assertThrows(IllegalStateException::class.java) {
      starting.ready(3000, 4000, "2.11.2", true)
    }

    val connecting = EngineStateMachine(EngineState.Connecting(2))
    assertThrows(IllegalArgumentException::class.java) {
      connecting.ready(0, 4000, "2.11.2", true)
    }
    assertThrows(IllegalArgumentException::class.java) {
      connecting.ready(3000, 70000, "2.11.2", true)
    }
  }

  @Test
  fun ignoresInstallProgressOutsideInstallingState() {
    val machine = EngineStateMachine(EngineState.Stopped)
    machine.updateInstallProgress(InstallStage.DOWNLOADING_RUNTIME, 50, 1, 2, "ignored")
    assertEquals(EngineState.Stopped, machine.state.value)
  }

  @Test
  fun errorRequiresStepAndCause() {
    val machine = EngineStateMachine(EngineState.Stopped)
    assertThrows(IllegalArgumentException::class.java) {
      machine.error(" ", "cause", null)
    }
    assertThrows(IllegalArgumentException::class.java) {
      machine.error("step", " ", null)
    }
  }
}
