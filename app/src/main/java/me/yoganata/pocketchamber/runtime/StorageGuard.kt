package me.yoganata.pocketchamber.runtime

/** Conservative free-space gate before downloads, extraction, and OpenChamber npm install. */
object StorageGuard {
  const val OPENCHAMBER_INSTALL_ESTIMATE_BYTES: Long = 450L * 1024 * 1024
  const val RESERVE_BYTES: Long = 200L * 1024 * 1024

  fun requiredBytes(
    downloadBytes: Long,
    installedBytes: Long,
    openChamberBytes: Long = OPENCHAMBER_INSTALL_ESTIMATE_BYTES,
    reserveBytes: Long = RESERVE_BYTES,
  ): Long {
    require(downloadBytes >= 0) { "downloadBytes must not be negative" }
    require(installedBytes >= 0) { "installedBytes must not be negative" }
    require(openChamberBytes >= 0) { "openChamberBytes must not be negative" }
    require(reserveBytes >= 0) { "reserveBytes must not be negative" }
    return downloadBytes + installedBytes + openChamberBytes + reserveBytes
  }

  fun requireSpace(availableBytes: Long, requiredBytes: Long) {
    if (availableBytes < requiredBytes) {
      throw RuntimeFailure(
        "storage",
        "Not enough free storage: need ${FileTrees.formatMegabytes(requiredBytes)}, " +
          "only ${FileTrees.formatMegabytes(availableBytes)} available.",
        "Free up storage and retry.",
      )
    }
  }
}
