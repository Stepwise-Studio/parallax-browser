package dev.parallax.browser

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

internal const val homeArtworkPreferenceKey = "appearance.home_artwork"
internal const val homeArtPeriod = 48
internal const val homeArtFrameMillis = 120L
internal const val homeArtRowEm = 1.02f
internal const val homeArtGlyphEm = .60f

/** Selection IDs are stable; previous rejected-art IDs safely migrate to Jovian Tempest. */
internal enum class HomeArtwork(val id: String, val title: String, val subtitle: String) {
    RINGS("rings", "Rings of Vesper", "A ringed world and drifting moons"),
    CRESCENT("crescent", "The Terminator", "A cratered, half-lit world"),
    TEMPEST("tempest", "Jovian Tempest", "Turbulent planetary belts and orbiting moons"),
    ECLIPSE("eclipse", "Syzygy", "A stellar eclipse and its corona");

    companion object {
        val Default = TEMPEST
        fun fromId(id: String?): HomeArtwork = entries.firstOrNull { it.id == id } ?: Default
    }
}

internal fun homeArtShouldAnimate(visible: Boolean, resumed: Boolean, motionAllowed: Boolean) =
    visible && resumed && motionAllowed

internal class HomeArtGrid(
    val columns: Int,
    val rows: Int,
    private val frames: List<List<String>>,
) {
    val frameCount: Int get() = frames.size
    fun frame(index: Int): List<String> = frames[Math.floorMod(index,frameCount)]
}

/** Procedural glyphs only, from scripts/generate_home_art.py; no raster or external assets. */
internal class HomeArtFrames(val grids: List<HomeArtGrid>) {
    fun choose(widthDp: Float, heightDp: Float): HomeArtGrid {
        // Readability beats density on narrow devices; preview has only one small grid.
        return grids.lastOrNull {
            minOf(widthDp / (it.columns * homeArtGlyphEm),
                heightDp / (it.rows * homeArtRowEm + .4f)) >= 6.3f
        } ?: grids.first()
    }

    companion object {
        private val dimensions = listOf(48 to 13,64 to 17,96 to 25)
        private const val allowedGlyphs = " .,:;-=+*#%@oO0/\\|!"
        fun read(input: InputStream, previewOnly: Boolean = false): HomeArtFrames =
            DataInputStream(GZIPInputStream(input.buffered())).use { source ->
                val magic=ByteArray(8)
                source.readFully(magic)
                require(magic.decodeToString()=="PARASC02")
                require(source.readUnsignedByte()==dimensions.size)
                val result=ArrayList<HomeArtGrid>(if(previewOnly) 1 else dimensions.size)
                for ((expectedColumns,expectedRows) in dimensions) {
                    val columns=source.readUnsignedByte()
                    val rows=source.readUnsignedByte()
                    val frames=source.readUnsignedByte()
                    require(columns==expectedColumns && rows==expectedRows && frames==homeArtPeriod)
                    val count=if(previewOnly) 1 else frames
                    val cells=ByteArray(columns)
                    val text=List(count) {
                        List(rows) {
                            source.readFully(cells)
                            require(cells.all { it.toInt().toChar() in allowedGlyphs })
                            cells.decodeToString()
                        }
                    }
                    result.add(HomeArtGrid(columns,rows,text))
                    if(previewOnly) return@use HomeArtFrames(result)
                }
                require(source.read()==-1) { "Trailing ASCII artwork data" }
                HomeArtFrames(result)
            }

        // Cosmetic resources never prevent opening a tab. A restrained ASCII world
        // is solely a corruption fallback, not a fourth/fifth selectable art.
        fun fallback(): HomeArtFrames {
            val rows=listOf(
                "        .                 .          *          ",
                "              .         .                        ",
                "                    .--.                         ",
                "                 .-+###*=.                      ",
                "                 +#%@#+-:.                      ",
                "        .        #%@#*=: .            .         ",
                "                 +#*+=:.                        ",
                "                 .-=-:..                        ",
                "          .          '..                .       ",
                "   *                    .                       ",
                "                                    .           ",
                "                            .                   ",
                "              .                         .       ",
            ).map { it.take(48).padEnd(48,' ') }
            return HomeArtFrames(listOf(HomeArtGrid(48,13,listOf(rows))))
        }
    }
}
