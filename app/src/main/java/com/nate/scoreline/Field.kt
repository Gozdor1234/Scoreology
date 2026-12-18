package com.nate.scoreline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import org.json.JSONObject

/** Where the ball is on a live football game, for the field graphic. */
data class FieldSpot(
    val offenseId: String,
    /** Ball spot in yards from the away team's goal line (away end zone on the left), 0..100. */
    val ball: Int,
    val down: Int,
    val distance: Int,
    /** "SEA 45", "50" */
    val spotText: String,
    /** Current drive, e.g. "5 plays, 45 yards, 1:32". */
    val drive: String,
) {
    /** True when the team with the ball is the away team, so it is driving left to right. */
    fun awayHasBall(awayId: String) = offenseId == awayId

    /** "3RD & 5 @ SEA 45", "1ST & GOAL @ SEA 4"; just the spot between downs. */
    fun label(awayId: String): String {
        val toGo = if (awayHasBall(awayId)) 100 - ball else ball
        val at = if (spotText.isNotBlank()) " @ $spotText" else ""
        if (down !in 1..4) return spotText
        val dist = if (distance >= toGo) "GOAL" else distance.toString()
        return "${ordinal(down).uppercase()} & $dist$at"
    }

    private fun ordinal(n: Int) = when (n) { 1 -> "1st"; 2 -> "2nd"; 3 -> "3rd"; else -> "${n}th" }
}

object FieldParse {
    /**
     * Ball spot from the away goal line. yardsToEndzone (from the offense's point of view) wins;
     * otherwise "SEA 45" is read against the two team abbreviations. Null when neither works.
     */
    fun ballFromAwayGoal(awayHasBall: Boolean, yardsToEndzone: Int?, spotText: String, awayAbbr: String, homeAbbr: String): Int? {
        if (yardsToEndzone != null && yardsToEndzone in 0..100) return if (awayHasBall) 100 - yardsToEndzone else yardsToEndzone
        val parts = spotText.trim().split(" ")
        val yard = parts.lastOrNull()?.toIntOrNull()?.takeIf { it in 0..50 } ?: return null
        if (parts.size == 1) return if (yard == 50) 50 else null
        return when (parts.first().uppercase()) {
            awayAbbr.uppercase() -> yard
            homeAbbr.uppercase() -> 100 - yard
            else -> null
        }
    }

    /** "SF 49", "50", "LAC 30" from a spot measured from the away goal line. */
    fun spotName(ball: Int, awayAbbr: String, homeAbbr: String) = when {
        ball == 50 -> "50"
        ball < 50 -> "$awayAbbr $ball"
        else -> "$homeAbbr ${100 - ball}"
    }

    /**
     * The next snap. Reads the newest play's end state in the current drive of the game summary
     * (drives.current, else the last previous drive), plus that drive's summary line.
     */
    fun parse(root: JSONObject, game: Game?): FieldSpot? {
        if (game == null || !game.league.isFootball || !game.isLive) return null
        // No next snap at halftime; the second half starts with a kickoff.
        if (game.detail.contains("Halftime", ignoreCase = true)) return null
        val drives = root.obj("drives") ?: return null
        val drive = drives.obj("current") ?: drives.arr("previous").objects().lastOrNull() ?: return null
        val plays = drive.arr("plays").objects()
        val src = plays.lastOrNull()?.obj("end") ?: drive.obj("start") ?: return null
        val offenseId = src.obj("team")?.str("id")?.ifEmpty { null }
            ?: game.possessionTeamId
            ?: drive.obj("team")?.str("id")?.ifEmpty { null }
            ?: return null
        val awayHasBall = offenseId == game.away.id
        val yte = if (src.has("yardsToEndzone") && !src.isNull("yardsToEndzone")) src.optInt("yardsToEndzone", -1).takeIf { it >= 0 } else null
        val rawSpot = src.str("possessionText").ifEmpty { src.str("text") }
        val ball = ballFromAwayGoal(awayHasBall, yte, rawSpot, game.away.abbr, game.home.abbr) ?: return null
        val spotText = rawSpot.ifEmpty { spotName(ball, game.away.abbr, game.home.abbr) }
        // The drive line only belongs to the team with the ball; after a change of possession
        // the newest drive is still the other team's finished one.
        val driveTeam = drive.obj("team")?.str("id").orEmpty()
        return FieldSpot(
            offenseId = offenseId,
            ball = ball,
            down = src.optInt("down", 0),
            distance = src.optInt("distance", 0),
            spotText = spotText,
            drive = if (driveTeam == offenseId) drive.str("description") else "",
        )
    }
}

private val Grass = Color(0xFF1E8A3C)
private val GrassStripe = Color(0xFF1A7F37)
private val ScrimmageBlue = Color(0xFF2F6BFF)
private val FirstDownYellow = Color(0xFFFFD60A)
private val BallBrown = Color(0xFF8B4A1C)

/** Full-field graphic: both end zones in team colors, ball, line of scrimmage and line to gain. */
@Composable
fun FieldCard(g: Game, spot: FieldSpot, awayHex: String, homeHex: String, modifier: Modifier = Modifier) {
    val awayColor = ColorMath.parseHex(awayHex)?.let { Color(it) } ?: Color(0xFF555555)
    val homeColor = ColorMath.parseHex(homeHex)?.let { Color(it) } ?: Color(0xFF555555)
    val offense = if (spot.awayHasBall(g.away.id)) g.away else g.home
    val offenseColor = if (offense === g.away) awayColor else homeColor
    val measurer = rememberTextMeasurer()
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AsyncImage(
                model = rememberCrispRequest(offense.logo, 28.dp),
                contentDescription = offense.abbr,
                modifier = Modifier.size(28.dp),
            )
            Text(
                spot.label(g.away.id),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
            Chevrons(offenseColor, pointRight = spot.awayHasBall(g.away.id))
            Spacer(Modifier.weight(1f))
            if (spot.drive.isNotBlank()) {
                Text(
                    "Drive: ${spot.drive}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Canvas(
            Modifier.fillMaxWidth().padding(top = 10.dp).aspectRatio(120f / 53.3f),
        ) { drawField(g, spot, awayColor, homeColor, measurer) }
    }
}

@Composable
private fun Chevrons(color: Color, pointRight: Boolean) {
    Canvas(Modifier.size(width = 36.dp, height = 14.dp)) {
        val w = size.width / 3
        for (i in 0 until 3) {
            val a = 0.35f + 0.3f * (if (pointRight) i else 2 - i)
            val x0 = i * w + w * 0.2f
            val x1 = x0 + w * 0.6f
            val p = Path().apply {
                if (pointRight) { moveTo(x0, 0f); lineTo(x1, size.height / 2); lineTo(x0, size.height) }
                else { moveTo(x1, 0f); lineTo(x0, size.height / 2); lineTo(x1, size.height) }
            }
            drawPath(p, color.copy(alpha = a), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.drawField(g: Game, spot: FieldSpot, awayColor: Color, homeColor: Color, measurer: TextMeasurer) {
    val unit = size.width / 120f
    val h = size.height
    fun x(yardFromAwayGoal: Float) = (10f + yardFromAwayGoal) * unit
    val line = 1.dp.toPx()

    // Grass, mowed in 5-yard stripes.
    drawRect(Grass, Offset(x(0f), 0f), Size(100 * unit, h))
    for (i in 0 until 20 step 2) drawRect(GrassStripe, Offset(x(i * 5f), 0f), Size(5 * unit, h))

    // End zones in team colors with the team name, read toward the field like a painted end zone.
    endZone(awayColor, g.away, 0f, unit, h, measurer, rotateDeg = -90f)
    endZone(homeColor, g.home, 110f * unit, unit, h, measurer, rotateDeg = 90f)

    // Yard lines every 5, goal lines heavier; hash marks every yard.
    for (yd in 0..100 step 5) {
        val w = if (yd == 0 || yd == 100) line * 2.5f else line
        drawLine(Color.White.copy(alpha = 0.85f), Offset(x(yd.toFloat()), 0f), Offset(x(yd.toFloat()), h), w)
    }
    val (hashTop, hashBottom) = if (g.league == League.NFL) 0.443f to 0.557f else 0.375f to 0.625f
    val tick = h * 0.025f
    for (yd in 1..99) {
        if (yd % 5 == 0) continue
        val cx = x(yd.toFloat())
        val c = Color.White.copy(alpha = 0.55f)
        drawLine(c, Offset(cx, 0f), Offset(cx, tick), line)
        drawLine(c, Offset(cx, h - tick), Offset(cx, h), line)
        drawLine(c, Offset(cx, h * hashTop - tick), Offset(cx, h * hashTop + tick), line)
        drawLine(c, Offset(cx, h * hashBottom - tick), Offset(cx, h * hashBottom + tick), line)
    }

    // Yard numbers, bottom upright and top upside down.
    val numStyle = TextStyle(color = Color.White.copy(alpha = 0.9f), fontSize = (unit * 2.6f).toSp(), fontWeight = FontWeight.Bold)
    for (yd in 10..90 step 10) {
        val label = (if (yd <= 50) yd else 100 - yd).toString()
        val m = measurer.measure(label, numStyle)
        val cx = x(yd.toFloat())
        drawText(m, topLeft = Offset(cx - m.size.width / 2f, h * 0.86f - m.size.height / 2f))
        rotate(180f, Offset(cx, h * 0.14f)) {
            drawText(m, topLeft = Offset(cx - m.size.width / 2f, h * 0.14f - m.size.height / 2f))
        }
    }

    // Line to gain (not on goal-to-go), line of scrimmage, then the ball.
    val toRight = spot.awayHasBall(g.away.id)
    val los = x(spot.ball.toFloat())
    if (spot.down in 1..4 && spot.distance > 0) {
        val gain = spot.ball + if (toRight) spot.distance else -spot.distance
        if (gain in 1..99) drawLine(FirstDownYellow, Offset(x(gain.toFloat()), 0f), Offset(x(gain.toFloat()), h), line * 2.5f)
    }
    drawLine(ScrimmageBlue, Offset(los, 0f), Offset(los, h), line * 2.5f)
    val bw = unit * 3.4f
    val bh = bw * 0.6f
    val bx = los + if (toRight) -bw * 0.55f else bw * 0.55f // ball sits on the offense's side of the line
    drawOval(BallBrown, Offset(bx - bw / 2, h / 2 - bh / 2), Size(bw, bh))
    drawLine(Color.White, Offset(bx - bw * 0.22f, h / 2), Offset(bx + bw * 0.22f, h / 2), line * 1.2f)
    for (i in -1..1) {
        val lx = bx + i * bw * 0.11f
        drawLine(Color.White, Offset(lx, h / 2 - bh * 0.2f), Offset(lx, h / 2 + bh * 0.2f), line)
    }
}

private fun DrawScope.endZone(color: Color, team: TeamSide, left: Float, unit: Float, h: Float, measurer: TextMeasurer, rotateDeg: Float) {
    val w = 10 * unit
    drawRect(color, Offset(left, 0f), Size(w, h))
    val text = team.shortName.ifBlank { team.abbr }.uppercase()
    val textColor = if (ColorMath.luminance(colorArgb(color)) > 0.6) Color(0xFF111111) else Color.White
    val base = TextStyle(color = textColor, fontSize = 40.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
    val probe = measurer.measure(text, base)
    // Fit the rotated name: its length along the end zone's height, its height across its width.
    val scale = minOf(h * 0.86f / probe.size.width, w * 0.7f / probe.size.height)
    val m = measurer.measure(text, base.copy(fontSize = base.fontSize * scale, letterSpacing = base.letterSpacing * scale))
    val c = Offset(left + w / 2, h / 2)
    rotate(rotateDeg, c) {
        drawText(m, topLeft = Offset(c.x - m.size.width / 2f, c.y - m.size.height / 2f))
    }
}

private fun colorArgb(c: Color): Int =
    android.graphics.Color.argb((c.alpha * 255).toInt(), (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
