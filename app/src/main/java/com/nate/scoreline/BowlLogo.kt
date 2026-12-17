package com.nate.scoreline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Bowl logos. ESPN sends the bowl's name but no logo, so the logo is the lead image of the
 * bowl's Wikipedia article (non-free logos included). Bowls without one show the name only.
 */
object BowlLogos {
    private val cache = ConcurrentHashMap<String, String>()

    private const val CFP_ARTICLE = "College Football Playoff"

    private fun isCfp(note: String) =
        note.contains(CFP_ARTICLE, ignoreCase = true) || note.startsWith("CFP ", ignoreCase = true)

    /**
     * The bowl to look up: "CFP Quarterfinal at the Rose Bowl Presented by X" -> "Rose Bowl".
     * Playoff games with no bowl ("College Football Playoff First Round Game") use the CFP logo.
     */
    fun searchName(note: String): String? {
        if (!note.contains("Bowl", ignoreCase = true)) return if (isCfp(note)) CFP_ARTICLE else null
        return note.substringAfter(" at the ", note).substringBefore(" Presented by").substringBefore(" presented by").trim()
    }

    suspend fun url(note: String): String? {
        val q = searchName(note) ?: return null
        cache[q]?.let { return it.ifEmpty { null } }
        val found = runCatching {
            // The CFP article's lead image is the CFP logo, so look it up by exact title; bowls by search.
            val pick = if (q == CFP_ARTICLE) "&titles=" else "&generator=search&gsrlimit=1&gsrsearch="
            val root = Net.getJson(
                "https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2" +
                    "&prop=pageimages&piprop=thumbnail&pithumbsize=240&pilicense=any" + pick +
                    URLEncoder.encode(q, "UTF-8"),
            )
            root.obj("query")?.arr("pages").objects().firstOrNull()?.obj("thumbnail")?.str("source").orEmpty()
        }.getOrNull() ?: return null // network error: try again next time
        cache[q] = found
        return found.ifEmpty { null }
    }
}

/** Bowl logo and name, centered above the score on the game page. */
@Composable
fun BowlTitle(note: String) {
    val logo by produceState<String?>(null, note) { value = BowlLogos.url(note) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(bottom = 6.dp)) {
        logo?.let { url ->
            AsyncImage(
                model = rememberCrispRequest(url, 40.dp) {
                    setHeader("User-Agent", "Scoreology/1.0 (Android app; https://github.com/Gozdor1234/Scoreology)")
                },
                contentDescription = note,
                filterQuality = FilterQuality.High,
                modifier = Modifier.size(40.dp),
            )
        }
        Text(
            note,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
