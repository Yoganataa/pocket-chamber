package me.yoganata.pocketchamber.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageGuardTest {
  @Test
  fun requiredBytesSumsAllInstallPhases() {
    val required = StorageGuard.requiredBytes(
      downloadBytes = 100,
      installedBytes = 200,
      openChamberBytes = 300,
      reserveBytes = 400,
    )
    assertEquals(1000L, required)
  }

  @Test
  fun requireSpaceAcceptsExactAndHigherAvailability() {
    StorageGuard.requireSpace(availableBytes = 1000, requiredBytes = 1000)
    StorageGuard.requireSpace(availableBytes = 1001, requiredBytes = 1000)
  }

  @Test
  fun requireSpaceRejectsInsufficientStorageWithHint() {
    val failure = assertThrows(RuntimeFailure::class.java) {
      StorageGuard.requireSpace(availableBytes = 999, requiredBytes = 1000)
    }
    assertEquals("storage", failure.step)
    assertTrue(failure.message.orEmpty().contains("Not enough free storage"))
    assertTrue(failure.hint.orEmpty().contains("Free up storage"))
  }

  @Test
  fun rejectsNegativeInputs() {
    assertThrows(IllegalArgumentException::class.java) {
      StorageGuard.requiredBytes(-1, 0, 0, 0)
    }
    assertThrows(IllegalArgumentException::class.java) {
      StorageGuard.requiredBytes(0, 0, 0, -1)
    }
  }

  @Test
  fun defaultsCoverPinnedTermuxManifest() {
    val required = StorageGuard.requiredBytes(
      TermuxPackages.totalDownloadBytes,
      TermuxPackages.totalInstalledBytes,
    )
    assertEquals(
      TermuxPackages.totalDownloadBytes +
        TermuxPackages.totalInstalledBytes +
        StorageGuard.OPENCHAMBER_INSTALL_ESTIMATE_BYTES +
        StorageGuard.RESERVE_BYTES,
      required,
    )
    assertTrue(required > 900L * 1024L * 1024L)
  }
}
