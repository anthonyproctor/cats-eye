package me.proctor.shieldplayer.preview

/**
 * A made-up scoreboard and summary in ESPN's shape, so the Game Companion and Sports Now's game cards work with no
 * network (gc-fix; 1.37 ships it for "Look around first"). One live NFL game, Broncos at Chiefs, kicked off 50 minutes
 * before preview started, plus an NBA game; a play is added every minute. The teams are real (design pick D4); every
 * player, number and play is made up, and the broadcast line says "Made-up game".
 */
object PreviewScores {
    const val LABEL = "Made-up game"
    @Volatile internal var kickMs = System.currentTimeMillis() - 50 * 60_000L
    fun install() {
        kickMs = System.currentTimeMillis() - 50 * 60_000L
        me.proctor.shieldplayer.game.GameData.reset()
        me.proctor.shieldplayer.game.GameData.fetch = { url, _ -> answer(url) }
    }

    private fun minutes() = ((System.currentTimeMillis() - kickMs) / 60_000L).toInt().coerceAtLeast(0)
    private val playTexts = listOf(
        "J.Doe pass short right to A.Smith for 7 yards", "B.Lee left end for 3 yards", "J.Doe pass deep left incomplete",
        "C.Park right guard for 11 yards", "J.Doe sacked for -6 yards", "K.Ray 42 yard field goal is GOOD",
        "M.Ortiz kicks 65 yards, touchback", "T.Hale pass short middle to D.Fox for 14 yards", "R.Cole up the middle for 2 yards",
        "T.Hale pass deep right to N.Gray for 31 yards, TOUCHDOWN",
    )
    private val nbaPlays = listOf("N.Varga makes 8-foot jumper", "G.Okafor makes driving layup", "J.Moreau misses 26-foot three point jumper",
        "D.Lindqvist makes free throw 1 of 2", "A.Garrow dunk (N.Varga assists)", "Bucks defensive rebound")
    private fun nbaScore(m: Int) = Pair(2 * m + 3 * (m / 5), 2 * m + 2 + 3 * (m / 6))
    private fun scoreOf(m: Int) = Pair(7 + 3 * (m / 9), 10 + 7 * (m / 13))

    private fun team(id: String, abbr: String, name: String, city: String, score: Int, home: Boolean, rec: String) =
        """{"homeAway":"${if (home) "home" else "away"}","score":"$score","records":[{"summary":"$rec"}],"team":{"id":"$id","abbreviation":"$abbr","name":"$name","shortDisplayName":"$name","displayName":"$city $name","location":"$city"}}"""

    fun answer(url: String): String? {
        val m = minutes()
        val (den, kc) = scoreOf(m)
        val q = (1 + m / 15).coerceAtMost(4)
        val clock = "%d:%02d".format(14 - (m % 15), 59 - (m * 7 % 60))
        val iso = java.time.Instant.ofEpochMilli(kickMs).toString().substringBefore('.').let { if (it.endsWith("Z")) it else "${it}Z" }
        return when {
            url.contains("/football/nfl/scoreboard") -> """{"events":[{"id":"900001","date":"$iso","name":"Denver Broncos at Kansas City Chiefs","shortName":"DEN @ KC",
                "status":{"displayClock":"$clock","period":$q,"type":{"state":"in","shortDetail":"$clock - ${listOf("1st", "2nd", "3rd", "4th")[q - 1]}"}},
                "competitions":[{"competitors":[${team("12", "KC", "Chiefs", "Kansas City", kc, true, "8-3")},${team("7", "DEN", "Broncos", "Denver", den, false, "7-4")}],
                "situation":{"possession":"${if (m % 2 == 0) "7" else "12"}","downDistanceText":"${1 + m % 4}${listOf("st", "nd", "rd", "th")[m % 4]} & ${3 + m % 8} at KC ${20 + m % 30}","lastPlay":{"text":"${playTexts[m % playTexts.size]}"}},
                "odds":[{"details":"KC -3.5","overUnder":"44.5","homeTeamOdds":{"moneyLine":"-180"},"awayTeamOdds":{"moneyLine":"+155"},"provider":{"name":"Made-up odds"}}],
                "broadcasts":[{"names":["$LABEL"]}]}]}]}"""
            url.contains("/football/nfl/summary") -> {
                val plays = (0..minOf(m, 40)).joinToString(",") { i ->
                    """{"text":"${playTexts[i % playTexts.size]}","clock":{"displayValue":"${14 - (i % 15)}:${"%02d".format(59 - (i * 7 % 60))}"},"period":{"number":${(1 + i / 15).coerceAtMost(4)}},"scoringPlay":${i % playTexts.size == 5 || i % playTexts.size == 9}}"""
                }
                val names = mapOf("Total Yards" to "totalYards", "Passing" to "netPassingYards", "Rushing" to "rushingYards", "Turnovers" to "turnovers", "3rd Down" to "thirdDownEff", "Possession" to "possessionTime")
                fun stats(base: Int) = listOf("First Downs" to 8 + base, "Total Yards" to 180 + base * 12, "Passing" to 120 + base * 9, "Rushing" to 60 + base * 3,
                    "Turnovers" to base % 2, "Penalties" to 3 + base % 3, "3rd Down" to 4 + base % 5, "Possession" to 14 + base % 10)
                    .joinToString(",") { (l, v) -> """{"label":"$l","name":"${names[l] ?: l}","displayValue":"$v"}""" }
                // stadium: the Full view's sections (made up): header line scores, leaders, win probability, scoring plays.
                fun lead(abbr: String, id: Int, rows: List<Triple<String, String, String>>) = """{"team":{"abbreviation":"$abbr"},"leaders":[""" +
                    rows.mapIndexed { i, (cat, who, v) -> """{"name":"$cat","leaders":[{"displayValue":"$v","mainStat":{"value":"${v.substringBefore(' ')}","label":"${v.substringAfter(' ')}"},"athlete":{"shortName":"$who","position":{"abbreviation":"${listOf("QB", "RB", "WR", "LB", "S")[i]}"}}}]}""" }.joinToString(",") + "]}"
                val qs = (1..q).map { qq -> val (a0, h0) = scoreOf(((qq - 1) * 15).coerceAtMost(m)); val (a1, h1) = scoreOf(minOf(m, qq * 15)); (a1 - a0 + if (qq == 1) a0 else 0) to (h1 - h0 + if (qq == 1) h0 else 0) }
                val scoring = (0..minOf(m, 40)).filter { it % 9 == 0 || it % 13 == 0 }.drop(1).joinToString(",") { i -> val (a1, h1) = scoreOf(i)
                    """{"text":"${playTexts[i % playTexts.size]}","awayScore":$a1,"homeScore":$h1,"period":{"number":${(1 + i / 15).coerceAtMost(4)}},"clock":{"displayValue":"${14 - (i % 15)}:00"},"team":{"abbreviation":"${if (i % 9 == 0) "DEN" else "KC"}"}}""" }
                val wp = (0..minOf(m, 40)).joinToString(",") { i -> val (a1, h1) = scoreOf(i); """{"homeWinPercentage":${"%.3f".format(java.util.Locale.US, (0.5 + (h1 - a1) * 0.03).coerceIn(0.05, 0.95))}}""" }
                """{"boxscore":{"teams":[{"team":{"abbreviation":"DEN"},"statistics":[${stats(m % 7)}]},{"team":{"abbreviation":"KC"},"statistics":[${stats(m % 5 + 1)}]}]},
                "header":{"competitions":[{"competitors":[{"homeAway":"home","score":"$kc","team":{"id":"12","abbreviation":"KC","color":"e31837"},"linescores":[${qs.joinToString(",") { """{"displayValue":"${it.second}"}""" }}]},
                  {"homeAway":"away","score":"$den","team":{"id":"7","abbreviation":"DEN","color":"fb4f14"},"linescores":[${qs.joinToString(",") { """{"displayValue":"${it.first}"}""" }}]}]}]},
                "leaders":[${lead("DEN", 7, listOf(Triple("passingYards", "J. Doe", "${120 + m} YDS"), Triple("rushingYards", "B. Lee", "${30 + m / 2} YDS"), Triple("receivingYards", "A. Smith", "${40 + m} YDS"), Triple("sacks", "R. Cole", "1 SACKS"), Triple("totalTackles", "D. Fox", "${2 + m / 6} TCKL")))},
                  ${lead("KC", 12, listOf(Triple("passingYards", "W. Kerr", "${140 + m} YDS"), Triple("rushingYards", "C. Park", "${35 + m / 2} YDS"), Triple("receivingYards", "N. Gray", "${50 + m} YDS"), Triple("sacks", "S. Vale", "2 SACKS"), Triple("totalTackles", "O. Reed", "${3 + m / 5} TCKL")))}],
                "winprobability":[$wp],"scoringPlays":[$scoring],
                "plays":[$plays],"pickcenter":[{"details":"KC -3.5","overUnder":"44.5","homeTeamOdds":{"moneyLine":"-180"},"awayTeamOdds":{"moneyLine":"+155"},"provider":{"name":"Made-up odds"}}]}"""
            }
            // 1.36: a second made-up live game (NBA), so two tiles each have a companion in multiview previews and soaks.
            url.contains("/basketball/nba/scoreboard") -> {
                val (mil, dnv) = nbaScore(m)
                val bq = (1 + m / 12).coerceAtMost(4)
                val bclock = "%d:%02d".format(11 - (m % 12), 59 - (m * 11 % 60))
                // Ten minutes after the NFL game, so Sports Now keeps DEN @ KC first (GcShotsTest).
                val nbaIso = java.time.Instant.ofEpochMilli(kickMs + 10 * 60_000L).toString().substringBefore('.').let { if (it.endsWith("Z")) it else "${it}Z" }
                """{"events":[{"id":"900002","date":"$nbaIso","name":"Denver Nuggets at Milwaukee Bucks","shortName":"DEN @ MIL",
                "status":{"displayClock":"$bclock","period":$bq,"type":{"state":"in","shortDetail":"$bclock - ${listOf("1st", "2nd", "3rd", "4th")[bq - 1]}"}},
                "competitions":[{"competitors":[${team("15", "MIL", "Bucks", "Milwaukee", mil, true, "15-9")},${team("7", "DEN", "Nuggets", "Denver", dnv, false, "17-7")}],
                "situation":{"lastPlay":{"text":"${nbaPlays[m % nbaPlays.size]}"}},
                "broadcasts":[{"names":["$LABEL"]}]}]}]}"""
            }
            url.contains("/basketball/nba/summary") -> {
                val plays = (0..minOf(m, 40)).joinToString(",") { i ->
                    """{"text":"${nbaPlays[i % nbaPlays.size]}","clock":{"displayValue":"${11 - (i % 12)}:${"%02d".format(59 - (i * 11 % 60))}"},"period":{"number":${(1 + i / 12).coerceAtMost(4)}},"scoringPlay":${i % 2 == 0}}"""
                }
                fun st(base: Int) = listOf("Field Goal %" to "${44 + base}", "Rebounds" to "${20 + base}", "Assists" to "${12 + base}", "Turnovers" to "${4 + base % 3}")
                    .joinToString(",") { (l, v) -> """{"label":"$l","name":"$l","displayValue":"$v"}""" }
                """{"boxscore":{"teams":[{"team":{"abbreviation":"DEN"},"statistics":[${st(m % 6)}]},{"team":{"abbreviation":"MIL"},"statistics":[${st(m % 4 + 1)}]}]},"plays":[$plays]}"""
            }
            url.contains("/scoreboard") -> """{"events":[]}"""
            else -> null
        }
    }
}
