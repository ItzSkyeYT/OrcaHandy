package dev.skye.orcahandy.app.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilesHelpersTest {
    @Test
    fun aTimelapsesFileNameLosesTheAppAndTheClock() {
        assertEquals("P2S timelapse Cam wide", TimelapseLibrary.tidy("OrcaHandy P2S timelapse Cam wide 2026-12-13 10.12.33.mp4"))
        assertEquals("P2S timelapse Printer camera", TimelapseLibrary.tidy("OrcaHandy P2S timelapse Printer camera 2026-12-06 18.40.12.mp4"))
        assertEquals("my video", TimelapseLibrary.tidy("my video.mp4"))
    }

    @Test
    fun anEmptyThumbnailEntryPointsAtThePicture() {
        val config = """<plate>
    <metadata key="plater_id" value="1"/>
    <metadata key="thumbnail_file" value=""/>
  </plate>"""
        val out = SlicePicture.withThumbnail(config, "Metadata/plate_1.png")
        assertEquals(config.replace("""value=""/>
  </plate>""", """value="Metadata/plate_1.png"/>
  </plate>"""), out)
        // One that already names a picture is left alone.
        val named = """<metadata key="thumbnail_file" value="Metadata/plate_1.png"/>"""
        assertEquals(named, SlicePicture.withThumbnail(named, "Metadata/other.png"))
    }

    @Test
    fun coloursComeFromThePresetsAndTheAms() {
        assertEquals(0xFFF2754E.toInt(), SlicePicture.colourOf("#F2754E"))
        assertEquals(0xFFF2754E.toInt(), SlicePicture.colourOf("F2754EFF"))
        assertNull(SlicePicture.colourOf("#FFF"))
        assertNull(SlicePicture.colourOf(null))
        assertNull(SlicePicture.colourOf("nope!!"))
    }
}
