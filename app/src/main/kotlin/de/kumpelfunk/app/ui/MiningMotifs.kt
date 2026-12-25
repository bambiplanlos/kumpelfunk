package de.kumpelfunk.app.ui

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

// Motive aus dem Mansfelder Revier. Vorlage: docs/design/hintergruende-1.17.

private fun poly(color: Long, vararg points: Float) = Shape.Polygon(points.toList(), color)
private fun tinted(alpha: Long, color: Long) = (alpha shl 24) or (color and 0xFFFFFF)
private fun sky(h: Float, dark: Boolean, nightTop: Long, nightLow: Long, dayTop: Long, dayLow: Long) =
    if (dark) Shape.Gradient(0f, h, nightTop, nightLow) else Shape.Gradient(0f, h, dayTop, dayLow)

/** Spitzkegelhalden mit Förderband, davor Birken. */
internal fun heaps(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val ground = h * .84f
    add(sky(h, dark, 0xFF141A26, 0xFF5A3524, 0xFFDCE6EC, 0xFFF6E3D0))
    add(Shape.Disc(w * .7f, h * .47f, w * .11f, if (dark) 0xFF9A5A35 else 0xFFFFF1DC))
    fun cone(x: Float, tall: Float, half: Float, color: Long, shade: Long) {
        add(poly(color, x - half, ground, x - tall * .03f, ground - tall, x + tall * .03f, ground - tall, x + half, ground))
        add(poly(shade, x + tall * .03f, ground - tall, x + half, ground, x + half * .25f, ground, x + tall * .06f, ground - tall * .55f))
        for (i in 0..2) {
            val f = .3f + i * .2f
            add(
                Shape.Line(
                    x - half * f * .75f, ground - tall * (.98f - f), x - half * (f + .17f) * .8f, ground - tall * (.81f - f), w * .003f, shade,
                ),
            )
        }
    }
    if (dark) cone(w * .83f, w * .36f, w * .33f, 0xFF3E2A24, 0xFF34231E) else cone(w * .83f, w * .36f, w * .33f, 0xFFDFC3AE, 0xFFD5B59E)
    if (dark) cone(w * .3f, w * .62f, w * .52f, 0xFF2E211D, 0xFF261B18) else cone(w * .3f, w * .62f, w * .52f, 0xFFC9A58D, 0xFFBC967D)
    val belt = if (dark) 0xFF1B1412 else 0xFFA07F6A
    add(Shape.Line(w * .3f, ground - w * .62f, w * .72f, ground - w * .02f, w * .008f, belt))
    for (i in 1..5) {
        val x = w * (.3f + .07f * i)
        add(Shape.Line(x, ground - w * (.62f - .1f * i), x, ground, w * .004f, belt))
    }
    add(hills(w, h, .835f, .012f, .6f, if (dark) 0xFF1C1513 else 0xFFA58871))
    val random = Random(4)
    val tree = if (dark) 0xFF120D0C else 0xFF8B705C
    for (i in 0..8) {
        val x = w * (.04f + i * .117f + random.nextFloat() * .04f)
        val foot = h * (.875f + random.nextFloat() * .03f)
        val tall = w * (.09f + random.nextFloat() * .07f)
        add(Shape.Line(x, foot, x, foot - tall, w * .006f, tree))
        for (j in 0..3) add(Shape.Disc(x + (random.nextFloat() - .5f) * tall * .35f, foot - tall * (.55f + j * .14f), tall * (.2f - j * .025f), tree))
    }
    add(hills(w, h, .93f, .01f, 2.2f, tree))
}

/** Blick in den Stollen: Türstöcke, Gleis und Lampen. */
internal fun gallery(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    class Frame(val half: Float, val up: Float, val down: Float, val scale: Float)
    add(sky(h, dark, 0xFF17120F, 0xFF0E0B0A, 0xFFCDBBAB, 0xFFB7A28F))
    val cx = w * .5f
    val cy = h * .47f
    val tones = if (dark) listOf(0xFF1D1613, 0xFF241B16, 0xFF2D211A, 0xFF3A2A1F, 0xFF4D3726, 0xFF6B4B30)
    else listOf(0xFFD0BDAC, 0xFFD8C7B7, 0xFFE0D1C2, 0xFFE8DBCE, 0xFFF0E6DB, 0xFFFBF3E8)
    val wood = if (dark) 0xFF0C0908 else 0xFF9C8069
    val rail = if (dark) 0xFF7A6657 else 0xFF7E6A5B
    val frames = tones.indices.map { val s = .68f.pow(it); Frame(w * .52f * s, h * .4f * s, h * .42f * s, s) }
    for ((frame, tone) in frames.zip(tones)) add(
        poly(tone, cx - frame.half, cy + frame.down, cx - frame.half * .8f, cy - frame.up, cx + frame.half * .8f, cy - frame.up, cx + frame.half, cy + frame.down),
    )
    val end = cy + frames.last().down
    for (side in listOf(-1, 1)) add(Shape.Line(cx + side * w * .2f, h, cx + side * w * .012f, end, w * .01f, rail))
    for (i in 0..10) {
        val f = .72f.pow(i)
        val y = end + (h - end) * f
        val half = w * (.012f + .24f * f)
        add(Shape.Line(cx - half, y, cx + half, y, w * (.018f * f + .001f), wood))
    }
    for (frame in frames) {
        val beam = w * .034f * frame.scale
        for (side in listOf(-1, 1)) add(Shape.Line(cx + side * frame.half, cy + frame.down, cx + side * frame.half * .8f, cy - frame.up, beam, wood))
        add(Shape.Line(cx - frame.half * .92f, cy - frame.up, cx + frame.half * .92f, cy - frame.up, beam * 1.15f, wood))
    }
    for (frame in frames.take(4)) {
        val x = cx + frame.half * .45f
        val y = cy - frame.up + h * .05f * frame.scale
        val radius = w * .03f * frame.scale
        add(Shape.Line(x, cy - frame.up, x, y, w * (.004f * frame.scale + .001f), wood))
        for ((size, alpha) in listOf(5f to 0x14L, 3.2f to 0x22L, 1.9f to 0x38L)) {
            add(Shape.Disc(x, y + radius, radius * size, tinted(alpha, if (dark) 0xF0A860 else 0xFFF8E6)))
        }
        add(Shape.Disc(x, y + radius, radius, if (dark) 0xFFF2B872 else 0xFFFFF6E0))
    }
}

/** Gesteinsschichten mit Kupferadern und einem Fisch, wie man ihn versteinert im Kupferschiefer findet. */
internal fun seamFish(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val tones = if (dark) listOf(0xFF23282B, 0xFF1D2225, 0xFF282A2A, 0xFF191D20, 0xFF211F1E, 0xFF15181A, 0xFF1E2224, 0xFF121416)
    else listOf(0xFFE9E3DA, 0xFFDDD6CC, 0xFFE3D8C9, 0xFFCFCBC5, 0xFFD9CCBD, 0xFFC3C2BF, 0xFFD1C8BC, 0xFFB9B9B7)
    val copper = if (dark) 0xFFB56F3E else 0xFFC98A5C
    fun level(layer: Float, x: Float) =
        h * .12f * layer + w * (.035f * sin(x * 3.1f + layer * .55f) + .014f * sin(x * 8 + layer * 1.7f) + .1f * x)
    add(Shape.Gradient(0f, h, tones[0], tones[0]))
    for (layer in 1..8) add(
        Shape.Polygon(
            buildList {
                add(0f); add(max(h, level(layer.toFloat(), 0f)))
                for (j in 0..60) { add(j / 60f * w); add(level(layer.toFloat(), j / 60f)) }
                add(w); add(max(h, level(layer.toFloat(), 1f)))
            }, tones[layer % 8],
        ),
    )
    for ((layer, thick) in listOf(3f to .01f, 5f to .016f, 5.22f to .005f, 7f to .007f)) for (j in 0..59) {
        val a = j / 60f
        val b = (j + 1) / 60f
        add(Shape.Line(a * w, level(layer, a), b * w, level(layer, b), w * thick * (.7f + .3f * sin(a * 11 + layer)), copper))
    }
    val random = Random(9)
    repeat(46) {
        val x = random.nextFloat()
        add(Shape.Disc(x * w, level(random.nextFloat() * 8, x), w * (.002f + random.nextFloat() * .004f), tinted(0xB0, copper)))
    }
    val x = w * .6f
    val y = level(4.45f, .6f)
    val u = w * .17f
    val fish = if (dark) 0xFF6A4B36 else 0xFFA78B74
    add(
        Shape.Polygon(
            buildList {
                for (j in 0..24) { add(x - u + 2 * u * j / 24); add(y - u * .26f * sin(PI.toFloat() * (j / 24f).pow(.8f))) }
                for (j in 24 downTo 0) { add(x - u + 2 * u * j / 24); add(y + u * .24f * sin(PI.toFloat() * (j / 24f).pow(.8f))) }
            }, fish,
        ),
    )
    add(poly(fish, x + u * .86f, y, x + u * 1.35f, y - u * .36f, x + u * 1.18f, y, x + u * 1.3f, y + u * .26f))
    add(poly(fish, x + u * .12f, y - u * .2f, x + u * .42f, y - u * .42f, x + u * .45f, y - u * .12f))
    add(poly(fish, x + u * .2f, y + u * .16f, x + u * .46f, y + u * .36f, x + u * .5f, y + u * .08f))
    for (i in 0..6) {
        val bone = x - u * .45f + i * u * .2f
        add(Shape.Line(bone, y - u * .14f, bone + u * .07f, y + u * .13f, w * .003f, tones[4]))
    }
    add(Shape.Disc(x - u * .72f, y - u * .05f, u * .045f, tones[4]))
}

/** Schmelzhütte mit Schornsteinen und erleuchteten Hallen. */
internal fun smelter(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val ground = h * .86f
    val near = if (dark) 0xFF17110F else 0xFFA68A76
    val far = if (dark) 0xFF2C1D18 else 0xFFCDB09B
    val glow = if (dark) 0xFFE0843F else 0xFFF9D9B4
    add(sky(h, dark, 0xFF12131B, 0xFF6A3520, 0xFFE2E5E8, 0xFFF5DCC6))
    for ((size, alpha) in listOf(.42f to 0x18L, .3f to 0x22L, .19f to 0x30L)) {
        add(Shape.Disc(w * .55f, ground - w * .05f, w * size, tinted(alpha, if (dark) 0xF08A3C else 0xFFFFFF)))
    }
    fun chimney(x: Float, tall: Float, foot: Float, top: Float, color: Long) =
        add(poly(color, w * (x - foot), ground, w * (x - top), ground - w * tall, w * (x + top), ground - w * tall, w * (x + foot), ground))
    chimney(.12f, .62f, .026f, .016f, far)
    chimney(.9f, .5f, .026f, .016f, far)
    add(poly(far, w * .02f, ground, w * .02f, ground - w * .2f, w * .98f, ground - w * .24f, w * .98f, ground))
    for ((x, tall) in listOf(.3f to .95f, .44f to .78f)) {
        chimney(x, tall, .036f, .02f, near)
        add(Shape.Line(w * (x - .026f), ground - w * tall, w * (x + .026f), ground - w * tall, w * .012f, near))
        for (i in 0..5) add(
            Shape.Disc(
                w * (x + .03f + i * .075f), ground - w * (tall + .05f + i * .035f + .012f * (i % 2)), w * (.03f + i * .011f),
                tinted(0x42L - i * 8, if (dark) 0xC9A08A else 0xFFFFFF),
            ),
        )
    }
    add(
        Shape.Polygon(
            buildList {
                add(w * .5f); add(ground); add(w * .5f); add(ground - w * .2f)
                for (i in 0..3) { add(w * (.5f + i * .12f)); add(ground - w * .31f); add(w * (.62f + i * .12f)); add(ground - w * .2f) }
                add(w * .98f); add(ground)
            }, near,
        ),
    )
    add(poly(near, w * .04f, ground, w * .04f, ground - w * .15f, w * .14f, ground - w * .21f, w * .24f, ground - w * .15f, w * .24f, ground))
    fun window(x: Float, low: Float, high: Float, wide: Float) =
        add(poly(glow, w * x, ground - w * low, w * x, ground - w * high, w * (x + wide), ground - w * high, w * (x + wide), ground - w * low))
    for (i in 0..6) window(.54f + i * .06f, .05f, .13f, .03f)
    for (i in 0..2) window(.07f + i * .055f, .04f, .1f, .028f)
    add(poly(near, 0f, h, 0f, ground - 1, w, ground - 1, w, h))
}

/** Schmalspurbahn mit Kipploren voll Erz, dahinter eine Halde. */
internal fun mineTrain(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val ground = h * .8f
    val near = if (dark) 0xFF14110F else 0xFF94796A
    val far = if (dark) 0xFF2A2220 else 0xFFC9B2A0
    add(sky(h, dark, 0xFF131B27, 0xFF4B3A35, 0xFFDDE8EE, 0xFFF4E8DA))
    add(Shape.Disc(w * .22f, h * .3f, w * .07f, if (dark) 0xFFC9B9A0 else 0xFFFFF5E2))
    add(poly(if (dark) 0xFF2B2628 else 0xFFE2CFC0, w * .45f, ground, w * .74f, ground - w * .4f, w * .78f, ground - w * .4f, w * 1.1f, ground))
    add(hills(w, h, .77f, .02f, 1.4f, far))
    add(poly(near, 0f, h, 0f, ground, w, ground, w, h))
    add(Shape.Line(0f, ground - w * .004f, w, ground - w * .004f, w * .008f, near))
    val low = ground - w * .03f
    fun wheel(x: Float, radius: Float) {
        add(Shape.Disc(x, ground - radius - w * .006f, radius, near))
        add(Shape.Disc(x, ground - radius - w * .006f, radius * .35f, far))
    }
    // Lok, von der Rückseite des Führerhauses aus gemessen. Sie fährt nach links.
    val back = w * .4f
    fun box(from: Float, to: Float, bottom: Float, top: Float, color: Long = near) =
        add(poly(color, back - w * from, low - w * bottom, back - w * from, low - w * top, back - w * to, low - w * top, back - w * to, low - w * bottom))
    box(0f, .34f, 0f, .035f)
    box(.12f, .33f, .035f, .115f)
    add(Shape.Disc(back - w * .325f, low - w * .075f, w * .04f, near))
    box(0f, .12f, .03f, .185f)
    add(Shape.Line(back + w * .012f, low - w * .188f, back - w * .132f, low - w * .188f, w * .013f, near))
    box(.03f, .09f, .1f, .155f, if (dark) 0xFFE2A257 else 0xFFFBE6C8)
    add(poly(near, back - w * .28f, low - w * .11f, back - w * .268f, low - w * .205f, back - w * .322f, low - w * .205f, back - w * .31f, low - w * .11f))
    add(Shape.Disc(back - w * .2f, low - w * .118f, w * .022f, near))
    for (x in listOf(.07f, .16f, .25f)) wheel(back - w * x, w * .03f)
    for (i in 0..6) add(
        Shape.Disc(
            back - w * (.29f - i * .035f - .004f * i * i), low - w * (.24f + i * .055f), w * (.026f + i * .012f),
            tinted(0x70L - i * 13, if (dark) 0xB9A79C else 0xFFFFFF),
        ),
    )
    for (j in 0..3) {
        val x = w * (.445f + j * .155f)
        add(Shape.Line(x - w * .03f, low - w * .012f, x, low - w * .012f, w * .007f, near))
        add(poly(near, x + w * .012f, low - w * .005f, x - w * .004f, low - w * .085f, x + w * .129f, low - w * .085f, x + w * .113f, low - w * .005f))
        add(
            poly(
                if (dark) 0xFFA9683C else 0xFFC98F66, x + w * .005f, low - w * .084f, x + w * .035f, low - w * .112f, x + w * .065f, low - w * .1f,
                x + w * .09f, low - w * .116f, x + w * .12f, low - w * .084f,
            ),
        )
        wheel(x + w * .035f, w * .017f)
        wheel(x + w * .09f, w * .017f)
    }
    val random = Random(3)
    repeat(40) {
        val x = random.nextFloat() * w
        val y = ground + w * .03f + random.nextFloat() * (h - ground)
        add(Shape.Line(x, y, x + w * .02f, y, w * .004f, tinted(0x50, far)))
    }
}

/** Ruhiges Muster aus gekreuzten Hämmern, einzelne kupferfarben. */
internal fun hammers(w: Float, h: Float, dark: Boolean): List<Shape> = buildList {
    val area = if (dark) 0xFF14191C else 0xFFF3EFEA
    add(Shape.Gradient(0f, h, area, area))
    val quiet = if (dark) 0xFF2C2A28 else 0xFFE3D2C4
    val copper = if (dark) 0xFF4A3426 else 0xFFE3BE9F
    fun hammer(x: Float, y: Float, size: Float, side: Int, color: Long, pointed: Boolean) {
        val ux = sin(PI / 4 * side).toFloat()
        val uy = -cos(PI / 4 * side).toFloat()
        add(Shape.Line(x - ux * size, y - uy * size, x + ux * size * .8f, y + uy * size * .8f, size * .13f, color))
        val outline = if (pointed) listOf(-.36f to -.15f, .12f to -.15f, .58f to 0f, .12f to .15f, -.36f to .15f)
        else listOf(-.42f to -.17f, .42f to -.17f, .42f to .17f, -.42f to .17f)
        add(
            Shape.Polygon(
                outline.flatMap { (along, up) ->
                    listOf(x + ux * size * (.78f + up) - uy * size * along, y + uy * size * (.78f + up) + ux * size * along)
                }, color,
            ),
        )
    }
    val step = w / 4
    for (row in 0..(h / (step * .9f)).toInt() + 1) for (i in 0..5) {
        val x = i * step + (if (row % 2 == 1) step / 2 else 0f) - step / 4
        val y = row * step * .9f + step * .3f
        val color = if ((row * 3 + i) % 7 == 0) copper else quiet
        hammer(x, y, step * .24f, 1, color, pointed = false)
        hammer(x, y, step * .24f, -1, color, pointed = true)
    }
}
