package de.kumpelfunk.app.ui

import de.kumpelfunk.app.data.ChatBackground
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Bausteine der Motive. Bewusst ohne Android, damit man sie auf dem PC prüfen kann. Farben sind ARGB. */
sealed interface Shape {
    /** Verlauf von oben nach unten über [top] bis [bottom]. */
    class Gradient(val top: Float, val bottom: Float, val from: Long, val to: Long) : Shape
    /** x und y abwechselnd. */
    class Polygon(val points: List<Float>, val color: Long) : Shape
    class Disc(val x: Float, val y: Float, val radius: Float, val color: Long) : Shape
    class Ring(val x: Float, val y: Float, val radius: Float, val width: Float, val color: Long) : Shape
    class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float, val color: Long) : Shape
}

internal fun Shape.colors(): List<Long> = when (this) {
    is Shape.Gradient -> listOf(from, to)
    is Shape.Polygon -> listOf(color)
    is Shape.Disc -> listOf(color)
    is Shape.Ring -> listOf(color)
    is Shape.Line -> listOf(color)
}

/** Leer, wenn [background] kein Motiv ist oder die Fläche keine Größe hat. [ink] färbt das Muster. */
fun motif(background: ChatBackground, w: Float, h: Float, dark: Boolean, ink: Long): List<Shape> = if (w < 1 || h < 1) emptyList() else when (background) {
    ChatBackground.MINE -> mine(w, h, dark)
    ChatBackground.HEAPS -> heaps(w, h, dark)
    ChatBackground.GALLERY -> gallery(w, h, dark)
    ChatBackground.SEAM_FISH -> seamFish(w, h, dark)
    ChatBackground.SMELTER -> smelter(w, h, dark)
    ChatBackground.MINE_TRAIN -> mineTrain(w, h, dark)
    ChatBackground.HAMMERS -> hammers(w, h, dark)
    ChatBackground.FOREST -> forest(w, h, dark)
    ChatBackground.LAKE -> lake(w, h, dark)
    ChatBackground.MOUNTAINS -> mountains(w, h, dark)
    ChatBackground.STARS -> stars(w, h, dark)
    ChatBackground.WAVES -> waves(w, h, dark, ink)
    ChatBackground.NEON_CITY -> neonCity(w, h, dark)
    else -> emptyList()
}

/** Weiche Hügelkette aus überlagerten Wellen. */
internal fun hills(w: Float, h: Float, base: Float, height: Float, phase: Float, color: Long) = Shape.Polygon(
    buildList {
        add(0f); add(h)
        for (i in 0..60) {
            val x = i / 60f
            add(x * w)
            add(h * (base - height * (.6f * sin(x * 4.2f + phase) + .4f * sin(x * 9.1f + phase * 2.3f))))
        }
        add(w); add(h)
    }, color,
)

private fun mine(w: Float, h: Float, dark: Boolean): List<Shape> {
    val near = if (dark) 0xFF1B1512 else 0xFFA98A74
    val u = w
    val ground = h * .88f
    val x = w * .64f
    val top = ground - u * .62f
    val beam = u * .016f
    return buildList {
        add(if (dark) Shape.Gradient(0f, h, 0xFF14161D, 0xFF45291C) else Shape.Gradient(0f, h, 0xFFE3E8EC, 0xFFDDD3CA))
        add(Shape.Disc(w * .24f, h * .6f, u * .09f, if (dark) 0xFF7A4A2E else 0xFFFBE3CB))
        // Halden, wie sie im Mansfelder Land stehen.
        val far = if (dark) 0xFF33241D else 0xFFE0BFA5
        val middle = if (dark) 0xFF271C17 else 0xFFCBA68B
        add(Shape.Polygon(listOf(-.1f * w, ground, .2f * w, ground - .3f * u, .28f * w, ground - .3f * u, .62f * w, ground), far))
        add(Shape.Polygon(listOf(.5f * w, ground, .86f * w, ground - .2f * u, .93f * w, ground - .2f * u, 1.2f * w, ground), middle))
        // Förderturm: Gerüst, schräge Streben und Seilscheibe.
        for (side in listOf(-1, 1)) add(Shape.Line(x + side * u * .045f, ground, x + side * u * .035f, top, beam, near))
        add(Shape.Line(x + u * .3f, ground, x + u * .03f, top + u * .03f, beam * 1.2f, near))
        add(Shape.Line(x + u * .22f, ground, x + u * .03f, top + u * .14f, beam, near))
        for (i in 0..4) {
            val y = top + (ground - top) * i / 5f
            val next = top + (ground - top) * (i + 1) / 5f
            add(Shape.Line(x - u * .04f, y, x + u * .04f, y, beam * .7f, near))
            add(Shape.Line(x - u * .04f, y, x + u * .042f, next, beam * .5f, near))
        }
        val wheel = u * .075f
        val wy = top - wheel * .7f
        add(Shape.Ring(x, wy, wheel, beam * .8f, near))
        for (i in 0..3) {
            val dx = cos(i * PI / 4).toFloat() * wheel
            val dy = sin(i * PI / 4).toFloat() * wheel
            add(Shape.Line(x - dx, wy - dy, x + dx, wy + dy, beam * .35f, near))
        }
        add(Shape.Line(x - wheel, wy, x - u * .3f, ground - u * .1f, beam * .3f, near))
        // Maschinenhaus mit Schornstein.
        add(Shape.Polygon(listOf(x - u * .44f, ground, x - u * .44f, ground - u * .12f, x - u * .33f, ground - u * .18f, x - u * .22f, ground - u * .12f, x - u * .22f, ground), near))
        add(Shape.Polygon(listOf(x - u * .5f, ground, x - u * .493f, ground - u * .32f, x - u * .467f, ground - u * .32f, x - u * .46f, ground), near))
        val glow = if (dark) 0xFFC98A4B else 0xFFF6DCC2
        for (i in 0..2) {
            val wx = x - u * (.405f - i * .06f)
            add(Shape.Polygon(listOf(wx, ground - u * .045f, wx, ground - u * .09f, wx + u * .03f, ground - u * .09f, wx + u * .03f, ground - u * .045f), glow))
        }
        add(Shape.Polygon(listOf(0f, h, 0f, ground - 1f, w, ground - 1f, w, h), near))
    }
}

private fun firs(w: Float, h: Float, base: Float, size: Float, seed: Int, color: Long): List<Shape> = buildList {
    val random = Random(seed)
    var x = -size * w * .2f
    while (x < w * 1.05f) {
        val tall = size * w * (.75f + random.nextFloat() * .5f)
        val half = tall * .2f
        val foot = h * base + random.nextFloat() * w * .03f
        for (tier in 0..3) {
            val peak = foot - tall * (1f - tier * .2f)
            val low = foot - tall * (.62f - tier * .19f)
            val wide = half * (.45f + tier * .185f)
            add(Shape.Polygon(listOf(x, peak, x + wide, low, x - wide, low), color))
        }
        x += half * (1.1f + random.nextFloat() * .8f)
    }
    add(Shape.Polygon(listOf(0f, h, 0f, h * base - w * .03f, w, h * base - w * .03f, w, h), color))
}

private fun forest(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    add(if (dark) Shape.Gradient(0f, h, 0xFF0F1716, 0xFF1D302A) else Shape.Gradient(0f, h, 0xFFEAF1EA, 0xFFCFE0D0))
    add(Shape.Disc(w * .74f, h * .2f, w * .08f, if (dark) 0xFF33483F else 0xFFF8F6E4))
    addAll(firs(w, h, .7f, .28f, 3, if (dark) 0xFF20342D else 0xFFBCD2BF))
    addAll(firs(w, h, .82f, .42f, 8, if (dark) 0xFF182822 else 0xFF9FBCA4))
    addAll(firs(w, h, .97f, .6f, 21, if (dark) 0xFF101B17 else 0xFF7FA287))
}

private fun lake(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val shore = h * .56f
    add(if (dark) Shape.Gradient(0f, shore, 0xFF101722, 0xFF2B3A50) else Shape.Gradient(0f, shore, 0xFFDDEBF4, 0xFFFBEBDC))
    val sun = if (dark) 0xFFB9C4D4 else 0xFFFFF6DF
    add(Shape.Disc(w * .32f, h * .4f, w * .075f, sun))
    add(hills(w, shore + 1f, .9f, .07f, 1.2f, if (dark) 0xFF243144 else 0xFFC3D3DC))
    add(hills(w, shore + 1f, .97f, .05f, 3.9f, if (dark) 0xFF1B2636 else 0xFFA4BCC8))
    add(if (dark) Shape.Gradient(shore, h, 0xFF24344A, 0xFF0E151F) else Shape.Gradient(shore, h, 0xFFD3E3EC, 0xFF9FBFD1))
    // Spiegelung der Sonne und ruhige Wellen.
    val random = Random(5)
    for (i in 0..13) {
        val y = shore + h * (.012f + i * .017f)
        val half = w * (.035f + i * .006f) * (.6f + random.nextFloat() * .6f)
        val shift = (random.nextFloat() - .5f) * w * .03f
        add(Shape.Line(w * .32f + shift - half, y, w * .32f + shift + half, y, h * .0035f, (0x90L shl 24) or (sun and 0xFFFFFF)))
    }
    for (i in 0..26) {
        val y = shore + h * .03f + random.nextFloat() * h * .4f
        val x = random.nextFloat() * w
        val long = w * (.04f + random.nextFloat() * .1f)
        add(Shape.Line(x, y, x + long, y, h * .002f, if (dark) 0x40B9C4D4 else 0x80FFFFFF))
    }
    val reed = if (dark) 0xFF0A1017 else 0xFF6F93A3
    for (i in 0..17) {
        val x = w * (.72f + random.nextFloat() * .3f)
        val tall = h * (.09f + random.nextFloat() * .11f)
        val lean = (random.nextFloat() - .5f) * w * .05f
        add(Shape.Line(x, h, x + lean, h - tall, w * .006f, reed))
        if (i % 3 == 0) add(Shape.Line(x + lean * .8f, h - tall * .8f, x + lean, h - tall, w * .016f, reed))
    }
}

/** Zackige Kette mit Schnee, sobald [snow] gesetzt ist. */
private fun range(w: Float, h: Float, base: Float, height: Float, peaks: Int, seed: Int, color: Long, snow: Long?): List<Shape> = buildList {
    val random = Random(seed)
    val step = w / peaks
    val floor = h * base
    for (i in -1..peaks) {
        val x = step * (i + .5f + (random.nextFloat() - .5f) * .5f)
        val tall = w * height * (.65f + random.nextFloat() * .5f)
        val left = step * (.95f + random.nextFloat() * .3f)
        val right = step * (.95f + random.nextFloat() * .3f)
        add(Shape.Polygon(listOf(x - left, floor, x, floor - tall, x + right, floor), color))
        if (snow != null) add(
            Shape.Polygon(
                listOf(
                    x, floor - tall, x + right * .28f, floor - tall * .72f, x + right * .12f, floor - tall * .77f,
                    x + right * .02f, floor - tall * .68f, x - left * .1f, floor - tall * .78f, x - left * .26f, floor - tall * .74f,
                ), snow,
            ),
        )
    }
    add(Shape.Polygon(listOf(0f, h, 0f, floor - 1f, w, floor - 1f, w, h), color))
}

private fun mountains(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    add(if (dark) Shape.Gradient(0f, h, 0xFF12141F, 0xFF34344C) else Shape.Gradient(0f, h, 0xFFE3E9F4, 0xFFF6E6E2))
    add(Shape.Disc(w * .76f, h * .24f, w * .07f, if (dark) 0xFF8A8CA8 else 0xFFFFF3E0))
    addAll(range(w, h, .68f, .5f, 3, 4, if (dark) 0xFF2C2E44 else 0xFFC5CDDF, if (dark) 0xFF5B5E7C else 0xFFF7F9FD))
    addAll(range(w, h, .8f, .32f, 4, 11, if (dark) 0xFF222438 else 0xFFA9B4CC, null))
    add(hills(w, h, .88f, .03f, .7f, if (dark) 0xFF191B2A else 0xFF8D9BB7))
}

private fun stars(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    add(if (dark) Shape.Gradient(0f, h, 0xFF080B18, 0xFF1F2347) else Shape.Gradient(0f, h, 0xFFCBD3EC, 0xFFEFE3EE))
    val random = Random(17)
    val color = if (dark) 0xFFFFFF else 0xFFFFFF
    for (i in 0..150) {
        val alpha = (if (dark) 70L else 130L) + random.nextInt(110)
        val radius = w * (.0016f + random.nextFloat() * random.nextFloat() * .0045f)
        add(Shape.Disc(random.nextFloat() * w, random.nextFloat() * h * .9f, radius, (alpha shl 24) or color.toLong()))
    }
    // Der Große Wagen.
    val wagon = listOf(.16f to .2f, .27f to .185f, .36f to .215f, .45f to .235f, .47f to .285f, .62f to .29f, .64f to .235f)
    val points = wagon.map { (x, y) -> x * w to h * .13f + (y - .2f) * w * 1.6f }
    val thread = if (dark) 0x38FFFFFFL else 0x90FFFFFFL
    for ((a, b) in points.zipWithNext() + (points[6] to points[3])) {
        add(Shape.Line(a.first, a.second, b.first, b.second, w * .0025f, thread))
    }
    for ((x, y) in points) add(Shape.Disc(x, y, w * .0075f, 0xFFFFFFFF))
    add(hills(w, h, .92f, .02f, 2.1f, if (dark) 0xFF0B0E1C else 0xFFB3B9D6))
}

/** Überlappende Bögen in der Akzentfarbe. */
private fun waves(w: Float, h: Float, dark: Boolean, ink: Long): List<Shape> = buildList {
    add(if (dark) Shape.Gradient(0f, h, 0xFF101316, 0xFF101316) else Shape.Gradient(0f, h, 0xFFF4F0EC, 0xFFF4F0EC))
    val radius = w / 6f
    val color = ((if (dark) 0x38L else 0x30L) shl 24) or (ink and 0xFFFFFF)
    var row = 0
    while (row * radius * .5f < h + radius) {
        val y = row * radius * .5f
        var x = if (row % 2 == 0) 0f else radius
        while (x <= w + radius) {
            // Nur die obere Kuppe, darunter liegt die nächste Reihe.
            for (scale in listOf(1f, .7f, .4f)) {
                val r = radius * scale
                var before: Pair<Float, Float>? = null
                for (i in 0..12) {
                    val angle = PI * (1.0 + (.17 + .66 * i / 12))
                    val point = x + (cos(angle) * r).toFloat() to y + (sin(angle) * r).toFloat()
                    before?.let { add(Shape.Line(it.first, it.second, point.first, point.second, w * .0035f, color)) }
                    before = point
                }
            }
            x += radius * 2
        }
        row++
    }
}

/** Hochhäuser mit bunten Fenstern, Lichtspuren am Himmel und auf der Straße. Im Hellen als Abendstimmung. */
private fun neonCity(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val dusk = h * .55f
    val street = h * .86f
    if (dark) {
        add(Shape.Gradient(0f, dusk, 0xFF0A0A35L, 0xFF45208CL)); add(Shape.Gradient(dusk, street, 0xFF45208CL, 0xFFA0458FL))
        add(Shape.Gradient(street, h, 0xFF120C3CL, 0xFF060720L))
    } else {
        add(Shape.Gradient(0f, dusk, 0xFFCFCBF5L, 0xFFE9CDEEL)); add(Shape.Gradient(dusk, street, 0xFFE9CDEEL, 0xFFFFD9DFL))
        add(Shape.Gradient(street, h, 0xFFC9C4ECL, 0xFFB9B6E4L))
    }
    val random = Random(41)
    val lights = if (dark) listOf(0xFF4FA8D8L, 0xFFC98A54L, 0xFF9A58CCL) else listOf(0xFFF6FBFFL, 0xFFFFF0D8L, 0xFFF3DDFFL)
    trail(w, h, .30f, .16f, if (dark) 0x66C45CFFL else 0x60A35CE0L)
    trail(w, h, .36f, .13f, if (dark) 0x665AD8FFL else 0x604C9BE0L)
    for (front in listOf(false, true)) {
        val wall = if (dark) { if (front) 0xFF141A58L else 0xFF2A2C86L } else if (front) 0xFFA7A9E0L else 0xFFC0BFECL
        var x = -w * .04f
        while (x < w) {
            val width = w * (.09f + random.nextFloat() * .08f)
            val top = h * ((if (front) .52f else .36f) + random.nextFloat() * .2f)
            val roof = top - w * .05f * random.nextInt(3)
            add(Shape.Polygon(listOf(x, street, x, top, x + width / 2, roof, x + width, top, x + width, street), wall))
            val step = w * .026f
            var y = top + step
            while (y < street - step) {
                for (column in 1..3) if (random.nextInt(5) < 2) {
                    val left = x + width * (column * .26f - .08f)
                    add(Shape.Line(left, y, left + width * .08f, y, w * .008f, lights[random.nextInt(3)]))
                }
                y += step
            }
            x += width + w * .006f
        }
    }
    val lane = if (dark) listOf(0x805AD8FFL, 0x80C45CFFL) else listOf(0x704C9BE0L, 0x70A35CE0L)
    for (i in -4..4) add(Shape.Line(w / 2 + i * w * .03f, street, w / 2 + i * w * .28f, h, w * .005f, lane[(i + 4) % 2]))
}

/** Ein flacher Bogen quer über den Himmel. */
private fun MutableList<Shape>.trail(w: Float, h: Float, base: Float, height: Float, color: Long) {
    val points = (0..24).map { it / 24f }.map { x -> x * w to h * (base - height * sin(x * PI.toFloat())) }
    for ((a, b) in points.zipWithNext()) add(Shape.Line(a.first, a.second, b.first, b.second, w * .007f, color))
}
