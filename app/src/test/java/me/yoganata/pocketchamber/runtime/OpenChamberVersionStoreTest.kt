package me.yoganata.pocketchamber.runtime

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenChamberVersionStoreTest {
  @get:Rule
  val temp = TemporaryFolder()

  private lateinit var layout: RuntimeLayout
  private lateinit var store: OpenChamberVersionStore
  private val shaA = "a".repeat(64)
  private val shaB = "b".repeat(64)

  @Before
  fun setUp() {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    layout = RuntimeLayout(filesRoot)
    layout.ensureBaseDirectories()
    store = OpenChamberVersionStore(layout)
  }

  private fun sampleState(): InstalledOpenChamberState =
    InstalledOpenChamberState(
      activeVersion = "2.12.0",
      previousVersion = "2.11.2",
      versions = listOf(
        store.record("2.12.0", shaA, 1234L, "New notes", "https://example.com/releases/2.12.0", false),
        store.record("2.11.2", shaB, 4321L, "Old notes", "https://example.com/releases/2.11.2", true),
      ),
    )

  @Test
  fun savesLoadsAndClearsVersionState() {
    assertNull(store.load())
    val state = sampleState()
    store.save(state)
    val loaded = store.load()
    assertNotNull(loaded)
    assertEquals("2.12.0", loaded!!.activeVersion)
    assertEquals("2.11.2", loaded.previousVersion)
    assertEquals(listOf("2.12.0", "2.11.2"), loaded.versions.map { it.version })
    assertEquals("New notes", loaded.active().changelog)
    assertEquals("https://example.com/releases/2.12.0", loaded.active().releaseUrl)
    assertFalse(loaded.active().bundled)
    assertTrue(loaded.previous()!!.bundled)
    assertEquals(shaA, loaded.active().lockSha256)

    val slot = store.slotDir("2.12.0")
    assertTrue(slot.mkdirs() || slot.isDirectory)
    store.clear()
    assertNull(store.load())
    assertFalse(slot.exists())
  }

  @Test
  fun rejectsMalformedOrInconsistentRecords() {
    store.save(sampleState())
    val valid = JSONObject(layout.versionStoreMarker.readText())

    fun assertRejected(label: String, mutate: (JSONObject) -> Unit) {
      val copy = JSONObject(valid.toString())
      mutate(copy)
      layout.versionStoreMarker.writeText(copy.toString())
      assertNull(label, store.load())
    }

    layout.versionStoreMarker.writeText("not json")
    assertNull(store.load())
    assertRejected("schema") { it.put("schema", 2) }
    assertRejected("missing active") { it.remove("activeVersion") }
    assertRejected("invalid active") { it.put("activeVersion", "2.x") }
    assertRejected("unknown previous") { it.put("previousVersion", "2.10.0") }
    assertRejected("active previous") { it.put("previousVersion", "2.12.0") }
    assertRejected("missing versions") { it.remove("versions") }
    assertRejected("empty versions") { it.put("versions", JSONArray()) }
    assertRejected("duplicate versions") {
      val versions = it.getJSONArray("versions")
      versions.put(JSONObject(versions.getJSONObject(0).toString()))
    }
    assertRejected("invalid sha") { json ->
      val versions = json.getJSONArray("versions")
      versions.getJSONObject(0).put("lockSha256", "not-a-sha")
    }
    assertRejected("zero size") { json ->
      val versions = json.getJSONArray("versions")
      versions.getJSONObject(0).put("sizeBytes", 0L)
    }
    assertRejected("insecure release link") { json ->
      val versions = json.getJSONArray("versions")
      versions.getJSONObject(0).put("releaseUrl", "http://example.com/release")
    }
    assertRejected("oversized release link") { json ->
      val versions = json.getJSONArray("versions")
      versions.getJSONObject(0).put("releaseUrl", "https://example.com/" + "x".repeat(2048))
    }
    assertRejected("missing active record") { it.put("activeVersion", "2.13.0") }
  }

  @Test
  fun recordValidatesInputAndCapsChangelog() {
    val longNotes = "n".repeat(OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS + 50)
    val record = store.record("v2.12.0", shaA.uppercase(), 10L, longNotes, null, false)
    assertEquals("2.12.0", record.version)
    assertEquals(shaA, record.lockSha256)
    assertEquals(OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS, record.changelog.length)
    assertThrows(RuntimeFailure::class.java) {
      store.record("2.12", shaA, 10L, "notes", null, false)
    }
    assertThrows(RuntimeFailure::class.java) {
      store.record("2.12.0", "bad-sha", 10L, "notes", null, false)
    }
    assertThrows(RuntimeFailure::class.java) {
      store.record("2.12.0", shaA, 0L, "notes", null, false)
    }
  }
}
