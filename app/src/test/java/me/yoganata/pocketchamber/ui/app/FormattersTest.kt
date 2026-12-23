package me.yoganata.pocketchamber.ui.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {
  @Test
  fun fileCountLabelUsesSingularAndPlural() {
    assertEquals("0 files", fileCountLabel(0))
    assertEquals("1 file", fileCountLabel(1))
    assertEquals("12 files", fileCountLabel(12))
  }

  @Test
  fun symbolicLinkCountLabelUsesSingularAndPlural() {
    assertEquals("1 symbolic link", symbolicLinkCountLabel(1))
    assertEquals("2 symbolic links", symbolicLinkCountLabel(2))
  }

  @Test
  fun projectSizeUsesReadableUnits() {
    assertEquals("0 B", formatProjectSize(0))
    assertEquals("1023 B", formatProjectSize(1023))
    assertEquals("1.0 KB", formatProjectSize(1024))
    assertEquals("1.5 MB", formatProjectSize(1572864))
    assertEquals("0 B", formatProjectSize(-5))
  }

  @Test
  fun exportFileNameReplacesUnsafeCharacters() {
    assertEquals("my_project.zip", exportFileName("my/project"))
    assertEquals("a_b_c.zip", exportFileName("a:b*c"))
    assertEquals("project.zip", exportFileName("..."))
    assertEquals("project.zip", exportFileName("   "))
  }
}
