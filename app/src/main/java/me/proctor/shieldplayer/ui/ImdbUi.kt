package me.proctor.shieldplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.Imdb

/** The IMDb rating for a library title ("m:<id>" or "s:<id>"); learns [imdbId] when it's known. Null: no rating yet. */
@Composable
fun rememberImdb(libraryKey: String, imdbId: String?): Imdb.Rating? {
    val ctx = LocalContext.current
    val r by produceState<Imdb.Rating?>(null, libraryKey, imdbId, Imdb.version) {
        value = withContext(Dispatchers.IO) { Imdb.learn(ctx, libraryKey, imdbId); Imdb.rating(ctx, libraryKey) }
    }
    return r
}

/** "IMDb 8.4": IMDb's yellow tag, then the rating. */
@Composable
fun ImdbBadge(r: Imdb.Rating?, modifier: Modifier = Modifier) {
    r ?: return
    val t = theme
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text("IMDb", color = Color.Black, fontSize = 16.sp, fontWeight = FontWeight.Black, fontFamily = t.font,
            modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFF5C518)).padding(horizontal = 6.dp, vertical = 1.dp))
        Spacer(Modifier.width(6.dp))
        Text(r.label, color = Color.White, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font)
    }
}
