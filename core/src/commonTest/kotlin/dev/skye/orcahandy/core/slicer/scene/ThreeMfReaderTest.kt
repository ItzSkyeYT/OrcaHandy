package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThreeMfReaderTest {
    private fun mesh(size: Int) = """<mesh><vertices>
        <vertex x="0" y="0" z="0"/><vertex x="$size" y="0" z="0"/><vertex x="0" y="$size" z="0"/><vertex x="0" y="0" z="$size"/>
        </vertices><triangles><triangle v1="0" v2="2" v3="1"/><triangle v1="0" v2="1" v3="3"/><triangle v1="0" v2="3" v3="2"/><triangle v1="1" v2="2" v3="3"/></triangles></mesh>"""

    private fun model(resources: String, build: String, unit: String = "millimeter") =
        """<?xml version="1.0"?><model unit="$unit" xmlns:p="x"><metadata name="Title">a > b</metadata><resources>$resources</resources><build>$build</build></model>"""

    private fun read(vararg files: Pair<String, String>) = files.toMap().let { f -> ThreeMfReader.read { f[it]?.encodeToByteArray() } }

    /** As Bambu Studio saves two plates: each mesh in its own file, a modifier, a copy. */
    private val bambu = arrayOf(
        "3D/3dmodel.model" to model(
            """<object id="2" type="model"><components>
                <component p:path="/3D/Objects/a.model" objectid="1" transform="1 0 0 0 1 0 0 0 1 0 0 0"/>
                <component p:path="/3D/Objects/a.model" objectid="5" transform="1 0 0 0 1 0 0 0 1 50 0 0"/></components></object>
               <object id="4" type="model"><components><component p:path="/3D/Objects/b.model" objectid="3"/></components></object>""",
            """<item objectid="2" transform="1 0 0 0 1 0 0 0 1 100 100 0" printable="1"/>
               <item objectid="2" transform="1 0 0 0 1 0 0 0 1 140 100 0" printable="1"/>
               <item objectid="4" transform="0 1 0 -1 0 0 0 0 1 400 100 0" printable="1"/>
               <item objectid="4" transform="1 0 0 0 1 0 0 0 1 0 0 0" printable="0"/>""",
        ),
        "3D/Objects/a.model" to model("""<object id="1" type="model">${mesh(10)}</object><object id="5" type="model">${mesh(3)}</object>""", ""),
        "3D/Objects/b.model" to model("""<object id="3" type="model">${mesh(20)}</object>""", ""),
        "Metadata/model_settings.config" to """<config>
            <object id="2"><metadata key="name" value="Case &amp; lid"/><part id="1" subtype="normal_part"><metadata key="name" value="not this"/></part>
              <part id="5" subtype="modifier_part"><metadata key="name" value="nor this"/></part></object>
            <object id="4"><metadata key="name" value="Labyrinth"/></object>
            <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="2"/><metadata key="instance_id" value="0"/></model_instance>
              <model_instance><metadata key="object_id" value="2"/><metadata key="instance_id" value="1"/></model_instance></plate>
            <plate><metadata key="plater_id" value="3"/><model_instance><metadata key="object_id" value="4"/><metadata key="instance_id" value="0"/></model_instance></plate>
            </config>""",
    )

    @Test
    fun bambusFilesKeepNamesPlatesAndCopiesAndLoseModifiers() {
        val objects = read(*bambu)
        assertEquals(listOf("Case & lid", "Case & lid", "Labyrinth"), objects.map { it.name })
        assertEquals(listOf(1, 1, 3), objects.map { it.plate })
        assertEquals(listOf(4, 4, 4), objects.map { it.mesh.triangleCount })
        assertTrue(objects[0].mesh === objects[1].mesh)
        assertEquals(10f, objects[0].mesh.bounds.max.x)
    }

    @Test
    fun eachObjectsFilamentIsRead() {
        val settings = bambu.toMap().getValue("Metadata/model_settings.config")
        val first = Regex("<object id=\"(\\d+)\">").find(settings)!!
        val files = bambu.toMap() + mapOf(
            // The first object in the third filament; a part's own number isn't the object's.
            "Metadata/model_settings.config" to settings.replaceFirst(first.value, first.value + """<metadata key="extruder" value="3"/>"""),
            "Metadata/project_settings.config" to """{"filament_colour": ["#00ae42", "#FFFFFF", "#C12E1FFF"], "filament_type": ["PLA", "PLA", "PETG"], "version": "02.06"}""",
        )
        val objects = read(*files.toList().toTypedArray())
        assertEquals(listOf(FilamentWish("PETG", "#C12E1F"), FilamentWish("PETG", "#C12E1F"), FilamentWish("PLA", "#00AE42")), objects.map { it.filament })
        assertEquals(listOf(null, null, null), read(*bambu).map { it.filament })
        // The preset each filament was set up with comes along when the file names it (a colour no spool matches gets
        // its own entry in that preset, 16 Dec).
        val named = read(*(files + mapOf(
            "Metadata/project_settings.config" to """{"filament_colour": ["#00ae42", "#FFFFFF", "#C12E1FFF"], "filament_type": ["PLA", "PLA", "PETG"], "filament_settings_id": ["Bambu PLA Basic @BBL P2S", "", "Bambu PETG HF @BBL P2S"], "version": "02.06"}""",
        )).toList().toTypedArray())
        assertEquals("Bambu PETG HF @BBL P2S", named.first().filament?.preset)
        assertEquals("Bambu PLA Basic @BBL P2S", named.last().filament?.preset)
    }

    @Test
    fun onThePlatesTheyStandAsInTheFile() {
        val p = ThreeMfPlates.of(read(*bambu))
        assertEquals(2, p.meshes.size)
        assertEquals(listOf(0, 0, 1), p.parts.map { it.mesh })
        // The plates are numbered without gaps, each around its own middle.
        assertEquals(listOf(1, 1, 2), p.parts.map { it.plate })
        assertEquals(listOf(-20f, 20f, 0f), p.parts.map { it.dx })
        // Turned a quarter: what pointed along x points along y.
        assertEquals(-20f, p.meshes[1].bounds.min.x, 0.001f)
        assertEquals(20f, p.meshes[1].bounds.max.y, 0.001f)
        assertTrue(p.meshes.all { it.volume > 0 })
    }

    @Test
    fun otherProgramsFilesInInchesAndMirrored() {
        val o = read("3D/3dmodel.model" to model("""<object id="1" name="Knob" type="model">${mesh(1)}</object>""", """<item objectid="1" transform="-1 0 0 0 1 0 0 0 1 2 0 0"/>""", unit = "inch")).single()
        assertEquals("Knob", o.name)
        assertEquals(1, o.plate)
        val m = ThreeMfPlates.of(listOf(o)).meshes.single()
        assertEquals(25.4f, m.bounds.size.x, 0.001f)
        assertTrue(m.volume > 0, "a mirrored one still faces out")
    }

    @Test
    fun aFileWithoutShapesOrBrokenGivesNone() {
        assertTrue(read().isEmpty())
        assertTrue(read("3D/3dmodel.model" to model("", "")).isEmpty())
        assertTrue(read("3D/3dmodel.model" to "<model><resources><object id=\"1\"><mesh><vertices><vertex x=\"").isEmpty())
        // An object made of itself doesn't go on for ever.
        assertTrue(read("3D/3dmodel.model" to model("""<object id="1"><components><component objectid="1"/></components></object>""", """<item objectid="1"/>""")).isEmpty())
    }

    @Test
    fun anStlWrittenIsReadBackTheSame() {
        val mesh = TestMeshes.box(-1.5f, 2f, 0f, 10f, 20f, 30f)
        assertContentEquals(mesh.positions, StlReader.read(StlWriter.write(mesh)).positions)
        assertTrue(abs(mesh.volume - 11.5f * 18f * 30f) < 1f)
    }

    @Test
    fun plateGridAsOrcaLaysItOut() {
        // Orca's compute_colum_count: 1 plate one column, 2 to 4 plates two, 5 to 9 three.
        assertEquals(listOf(1, 2, 2, 2, 3, 3, 3, 3, 3, 4), (1..10).map { ThreeMfProject.columns(it) })
        val p2s = ThreeMfProject(Vec2(0f, 0f), Vec2(256f, 256f), 3, listOf(Vec2(15f, 220f), Vec2(165f, 230f), null))
        assertEquals(Vec2(0f, 0f), p2s.plateOrigin(0))
        assertEquals(Vec2(307.2f, 0f), p2s.plateOrigin(1))
        assertEquals(Vec2(0f, -307.2f), p2s.plateOrigin(2))
    }

    @Test
    fun aProjectsThingsStandWhereItsDesignerPutThemWithTheirTower() {
        // A MakerWorld kit: plate 2's things were moved to the middle and the tower was left at our own corner,
        // over the designer's parts. Two plates of a P2S project: plate 2 starts 307.2 mm along.
        val box = TestMeshes.box(0f, 0f, 0f, 10f, 10f, 5f)
        fun at(x: Float, y: Float, plate: Int) = ThreeMfObject("$x,$y", "part", box, Mat4.translation(x, y, 0f), plate)
        val project = ThreeMfProject(Vec2(0f, 0f), Vec2(256f, 256f), 2, listOf(Vec2(15f, 220f), Vec2(200f, 30f)))
        val plates = ThreeMfPlates.of(listOf(at(20f, 20f, 1), at(307.2f + 100f, 50f, 2), at(307.2f + 236f, 236f, 2)), project)
        // From the bed's middle (128, 128): a 10 mm box at (100, 50) has its middle at (105, 55).
        val second = plates.parts.filter { it.plate == 2 }
        assertEquals(listOf(105f - 128f, 241f - 128f), second.map { it.dx }.map { kotlin.math.round(it * 10) / 10 })
        assertEquals(listOf(55f - 128f, 241f - 128f), second.map { it.dy }.map { kotlin.math.round(it * 10) / 10 })
        assertEquals(Vec2(200f - 128f, 30f - 128f), plates.towers[2])
        assertEquals(Vec2(15f - 128f, 220f - 128f), plates.towers[1])
        // A thing outside every plate's bed (another program's layout): each plate kept together around the middle.
        val loose = ThreeMfPlates.of(listOf(at(20f, 20f, 1), at(900f, 50f, 1)), project)
        assertTrue(loose.towers.isEmpty())
        assertEquals(0f, loose.parts.sumOf { it.dx.toDouble() }.toFloat(), 0.01f)
    }
}
