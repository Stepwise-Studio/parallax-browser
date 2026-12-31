package dev.parallax.browser

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class HomeArtFramesTest {
    private fun artworkFile(art: HomeArtwork): File =
        listOf(File("src/main/assets/home-art/${art.id}.bin"),File("app/src/main/assets/home-art/${art.id}.bin"))
            .firstOrNull { it.isFile } ?: error("Missing artwork ${art.id}")

    @Test fun stableRegistryAndUserChosenDefault() {
        assertEquals(listOf("rings","crescent","tempest","eclipse"),HomeArtwork.entries.map{it.id})
        assertEquals(HomeArtwork.TEMPEST,HomeArtwork.Default)
        assertEquals(HomeArtwork.Default,HomeArtwork.fromId(null))
        assertEquals(HomeArtwork.Default,HomeArtwork.fromId("invalid"))
        for (old in listOf("leviathan","ray","orrery","dunes")) assertEquals(HomeArtwork.Default,HomeArtwork.fromId(old))
        HomeArtwork.entries.forEach { assertEquals(it,HomeArtwork.fromId(it.id)) }
        val actual=artworkFile(HomeArtwork.Default).parentFile.listFiles()!!.map{it.name}.toSet()
        assertEquals(HomeArtwork.entries.map{"${it.id}.bin"}.toSet(),actual)
    }

    @Test fun assetsAreSmallActualPrintableAsciiAndAnimated() {
        val distinct=mutableSetOf<List<String>>()
        var bytes=0L
        HomeArtwork.entries.forEach { art ->
            val file=artworkFile(art)
            bytes+=file.length()
            val frames=HomeArtFrames.read(file.inputStream())
            assertEquals(listOf(48 to 13,64 to 17,96 to 25),frames.grids.map{it.columns to it.rows})
            for(grid in frames.grids) {
                assertEquals(homeArtPeriod,grid.frameCount)
                assertSame(grid.frame(0),grid.frame(homeArtPeriod))
                assertSame(grid.frame(homeArtPeriod-1),grid.frame(-1))
                val known=mutableSetOf<List<String>>()
                for(i in 0 until homeArtPeriod) {
                    val rows=grid.frame(i)
                    assertEquals(grid.rows,rows.size)
                    for(line in rows) {
                        assertEquals(grid.columns,line.length)
                        assertTrue(line.all{it in ' '..'~'})
                    }
                    assertTrue(rows.sumOf{row->row.count{it!=' '}}>60)
                    known.add(rows)
                }
                assertTrue("Animated ${art.id}",known.size>=24)
            }
            distinct.add(frames.grids.last().frame(0))
        }
        assertEquals(4,distinct.size)
        assertTrue("Compressed glyph data should stay small",bytes<100_000)
    }

    @Test fun adaptiveMobileGridAndStaticChooser() {
        for(art in HomeArtwork.entries) {
            val file=artworkFile(art)
            val full=HomeArtFrames.read(file.inputStream())
            assertEquals(48,full.choose(200f,85f).columns)
            assertEquals(64,full.choose(320f,145f).columns)
            assertEquals(64,full.choose(360f,160f).columns)
            assertEquals(96,full.choose(600f,300f).columns)
            val preview=HomeArtFrames.read(file.inputStream(),previewOnly=true)
            assertEquals(1,preview.grids.size)
            assertEquals(1,preview.grids.first().frameCount)
            assertEquals(full.grids.first().frame(0),preview.grids.first().frame(0))
        }
    }

    private fun compress(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(bytes) } }.toByteArray()

    @Test fun rejectCorruptNonAsciiAndTrailingResources() {
        val plain=GZIPInputStream(artworkFile(HomeArtwork.Default).inputStream()).use{it.readBytes()}
        for(bad in listOf(
            plain.copyOf(11),plain.copyOf().apply{this[0]=0},plain.copyOf().apply{this[9]=0},
            plain.copyOf().apply{this[12]=0},plain.copyOf().apply{this[12]=127},
            plain.copyOf().apply{this[12]=(-1).toByte()},plain+byteArrayOf(0)
        )) assertTrue(runCatching{HomeArtFrames.read(ByteArrayInputStream(compress(bad)))}.isFailure)
    }

    @Test fun motionRequiresVisibilityForegroundAndSystemPermission() {
        for(visible in listOf(false,true)) for(resumed in listOf(false,true)) for(system in listOf(false,true))
            assertEquals(visible && resumed && system,homeArtShouldAnimate(visible,resumed,system))
    }
}
