package dev.parallax.browser

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal const val homeArtPeriod = 64
internal const val homeArtFrameMillis = 180L

internal fun homeArtShouldAnimate(visible: Boolean, resumed: Boolean, motionAllowed: Boolean) =
    visible && resumed && motionAllowed

// An original orbital chart. The ring and crescent are fixed; a small moon and a few stars move.
internal fun homeArtFrame(columns: Int, rows: Int, frame: Int): List<String> {
    require(columns > 0 && rows > 0)
    val phase = Math.floorMod(frame, homeArtPeriod)
    val angle = 2 * PI * phase / homeArtPeriod
    val moonX = .77 * cos(angle)
    val moonY = .29 * sin(angle) - .25 * moonX
    return List(rows) { row ->
        buildString(columns) {
            for (column in 0 until columns) {
                val x = 2.0 * (column + .5) / columns - 1
                val y = 1.3 * (row + .5) / rows - .65
                val planet = hypot(x + .12, y - .01)
                val ringY = y + .25 * x
                val orbit = hypot(x / .77, ringY / .29)
                val lit = x + .12 - y * .42
                val grain = (column * 37 + row * 71 + column * row * 13) % 101
                append(
                    when {
                        hypot(x - moonX, y - moonY) < .049 && (planet >= .37 || sin(angle) > 0) -> 'o'
                        abs(orbit - 1) < .073 && (planet >= .37 || ringY > .13) ->
                            if (ringY > 0) '-' else '.'
                        abs(planet - .37) < .030 && lit > -.19 ->
                            if (lit < .05) ':' else if (y < 0) '/' else 92.toChar()
                        planet < .37 && lit > .13 && grain % 5 == 0 -> '+'
                        planet < .37 && lit > -.03 && grain % 4 == 0 -> ':'
                        planet < .37 && grain % 9 == 0 -> '.'
                        planet >= .41 && grain == 3 -> if ((phase / 8 + row) % 3 == 0) '*' else '.'
                        planet >= .44 && (grain == 0 || grain == 7 || grain == 19) -> '.'
                        else -> ' '
                    }
                )
            }
        }
    }
}
