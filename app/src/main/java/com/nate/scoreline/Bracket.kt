package com.nate.scoreline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

/** The 12-team College Football Playoff, round by round. Slots are null until ESPN posts the game. */
data class Bracket(
    val firstRound: List<Game?>,
    val quarterfinals: List<Game?>,
    val semifinals: List<Game?>,
    val final: Game?,
) {
    val anyLive get() = (firstRound + quarterfinals + semifinals + final).any { it?.isLive == true }
    val isEmpty get() = (firstRound + quarterfinals + semifinals + final).all { it == null }
}

object BracketData {
    /** Round of a playoff game from ESPN's label, or null for any other game. 0 first round .. 3 final. */
    fun round(note: String): Int? {
        val n = note.lowercase()
        val cfp = "college football playoff" in n || Regex("\\bcfp\\b").containsMatchIn(n)
        if (!cfp) return null
        return when {
            "first round" in n -> 0
            "quarterfinal" in n -> 1
            "semifinal" in n -> 2
            "championship" in n -> 3
            else -> null
        }
    }

    private fun ids(g: Game?) = listOfNotNull(g?.away, g?.home)
        .filter { it.id.isNotBlank() && !it.name.contains("TBD", ignoreCase = true) && !it.abbr.equals("TBD", ignoreCase = true) }
        .map { it.id }.toSet()

    /** A team in both games means the earlier game fed the later one (its winner moved on). */
    private fun feeds(earlier: Game, later: Game?) = later != null && (ids(earlier) intersect ids(later)).isNotEmpty()

    /**
     * Lays the games out like a bracket: each semifinal above its two quarterfinals' slots, each
     * quarterfinal beside the first-round game that fed it. Games not linked yet fill open slots by date.
     */
    fun build(games: List<Game>): Bracket {
        val byRound = games.groupBy { round(it.note) }.mapValues { (_, v) -> v.distinctBy { it.id }.sortedBy { it.date } }
        val final = byRound[3]?.firstOrNull()
        val semis = (byRound[2].orEmpty() + List(2) { null }).take(2)
        val qfs = place(byRound[1].orEmpty(), semis.flatMap { listOf(it, it) })
        val frs = place(byRound[0].orEmpty(), qfs)
        return Bracket(frs, qfs, semis, final)
    }

    /** Puts each game next to the later-round slot it feeds; the rest go in the open slots in date order. */
    private fun place(games: List<Game>, nextSlots: List<Game?>): List<Game?> {
        val out = MutableList<Game?>(nextSlots.size) { null }
        val left = games.toMutableList()
        nextSlots.forEachIndexed { i, next ->
            val g = left.firstOrNull { feeds(it, next) } ?: return@forEachIndexed
            out[i] = g
            left.remove(g)
        }
        for (i in out.indices) if (out[i] == null && left.isNotEmpty()) out[i] = left.removeAt(0)
        return out
    }

    /** All postseason games from Dec 1 through Jan 31 of this season, plus ESPN's postseason week. */
    suspend fun load(): Bracket = supervisorScope {
        val today = LocalDate.now()
        val year = if (today.monthValue >= 8) today.year else today.year - 1
        val path = League.CFB.path
        val urls = listOf(
            "https://site.api.espn.com/apis/site/v2/sports/$path/scoreboard?dates=${year}1201-${year + 1}0131&groups=80&limit=300",
            "https://site.api.espn.com/apis/site/v2/sports/$path/scoreboard?seasontype=3&week=1&groups=80&limit=300",
        )
        val parts = urls.map { u -> async { runCatching { Espn.parseScoreboard(Net.getJson(u), League.CFB).games } } }.awaitAll()
        val games = parts.mapNotNull { it.getOrNull() }.flatten()
        if (games.isEmpty()) parts.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        build(games)
    }
}

private val CardW = 196.dp
private val CardH = 92.dp
private val Gap = 28.dp
private val Slot = 112.dp
private val HeaderH = 28.dp

@Composable
fun BracketScreen(modifier: Modifier, open: (Route) -> Unit) {
    val polled = rememberPolled<Bracket>(
        key = "cfp-bracket",
        intervalMs = { b -> if (b?.anyLive == true) LIVE_MS else IDLE_MS },
    ) { BracketData.load() }
    Column(modifier.fillMaxSize()) {
        Text(
            "College Football Playoff",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
        )
        LoadableContent(polled) { b ->
            if (b.isEmpty) {
                Text(
                    "The playoff bracket shows up once ESPN posts the playoff games.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(24.dp),
                )
            } else {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                    BracketBoard(b) { g -> open(Route.GameDetail(League.CFB, g.id)) }
                }
            }
        }
    }
}

@Composable
private fun BracketBoard(b: Bracket, onGame: (Game) -> Unit) {
    val cols = listOf(
        "First Round" to b.firstRound.mapIndexed { i, g -> g to (i + 0.5f) },
        "Quarterfinals" to b.quarterfinals.mapIndexed { i, g -> g to (i + 0.5f) },
        "Semifinals" to b.semifinals.mapIndexed { i, g -> g to (i * 2 + 1f) },
        "Championship" to listOf(b.final to 2f),
    )
    val width = CardW * 4 + Gap * 3 + 32.dp
    val height = HeaderH + Slot * 4 + 16.dp
    val lineColor = MaterialTheme.colorScheme.outline
    Box(Modifier.size(width, height).padding(horizontal = 16.dp)) {
        // Connectors: first round -> quarterfinal straight across; pairs join into the next round.
        Canvas(Modifier.size(width - 32.dp, height)) {
            val stroke = 1.5.dp.toPx()
            fun colX(c: Int) = (CardW + Gap).toPx() * c
            fun y(slot: Float) = (HeaderH + Slot * slot).toPx()
            for (i in 0 until 4) {
                drawLine(lineColor, Offset(colX(0) + CardW.toPx(), y(i + 0.5f)), Offset(colX(1), y(i + 0.5f)), stroke)
            }
            fun join(fromCol: Int, a: Float, bSlot: Float, to: Float) {
                val x0 = colX(fromCol) + CardW.toPx()
                val xm = x0 + Gap.toPx() / 2
                drawLine(lineColor, Offset(x0, y(a)), Offset(xm, y(a)), stroke)
                drawLine(lineColor, Offset(x0, y(bSlot)), Offset(xm, y(bSlot)), stroke)
                drawLine(lineColor, Offset(xm, y(a)), Offset(xm, y(bSlot)), stroke)
                drawLine(lineColor, Offset(xm, y(to)), Offset(colX(fromCol + 1), y(to)), stroke)
            }
            join(1, 0.5f, 1.5f, 1f)
            join(1, 2.5f, 3.5f, 3f)
            join(2, 1f, 3f, 2f)
        }
        cols.forEachIndexed { c, (title, games) ->
            val x = (CardW + Gap) * c
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.offset(x = x).width(CardW),
            )
            games.forEach { (g, slot) ->
                Box(Modifier.offset(x = x, y = HeaderH + Slot * slot - CardH / 2)) { BracketCard(g, onGame) }
            }
        }
    }
}

@Composable
private fun BracketCard(g: Game?, onGame: (Game) -> Unit) {
    Card(
        onClick = { g?.let(onGame) },
        modifier = Modifier.size(CardW, CardH),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
            if (g == null) {
                Text("TBD", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            BracketTeam(g.away, g)
            BracketTeam(g.home, g)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (g.isLive) LiveBadge()
                val status = when (g.state) {
                    "pre" -> formatLocal(g.date).ifEmpty { g.detail }
                    "in" -> "  ${g.detail}"
                    else -> g.detail
                }
                val where = BowlLogos.searchName(g.note)?.takeIf { it != "College Football Playoff" }
                Text(
                    status + (where?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BracketTeam(t: TeamSide, g: Game) {
    val lost = g.state == "post" && !t.winner
    val alpha = if (lost) 0.5f else 1f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (t.logo.isNotBlank()) {
            AsyncImage(model = rememberCrispRequest(t.logo, 20.dp), contentDescription = t.abbr, modifier = Modifier.size(20.dp), alpha = alpha)
        } else {
            Box(Modifier.size(20.dp))
        }
        t.rank?.let {
            Text("$it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        }
        Text(
            t.shortName.ifBlank { t.abbr }.ifBlank { "TBD" },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (t.winner) FontWeight.Bold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (g.state != "pre") {
            Text(
                t.score,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (t.winner) FontWeight.Bold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
        }
    }
}
