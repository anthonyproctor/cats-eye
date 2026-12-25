package me.proctor.shieldplayer

/**
 * 1.45: the phone's side of "Bring your favorites", served by [PhoneSignInServer] at the same one-time address. Plain
 * HTML forms, no script (the page's security policy allows none), so any phone's browser will do. Everything typed and
 * every channel name is escaped. It carries channel and section names only: never a channel's id, address or login.
 */
object BringPages {
    private fun e(s: String) = PhoneLink.escapeHtml(s)

    private const val MORE_STYLE = """
:root{--warn:#ffb27a;--card:#171e30}@media (prefers-color-scheme: light){:root{--warn:#9a4a00;--card:#fff}}
main{padding-bottom:120px}button{font-family:inherit}::placeholder{color:var(--muted);opacity:.85}h2{font-size:20px;margin:28px 0 8px}textarea{width:100%;font:18px/1.5 -apple-system,system-ui,sans-serif;padding:14px;border-radius:12px;border:1px solid var(--line);background:var(--field);color:var(--fg)}
.sum{color:var(--fg);font-size:18px}.warn{color:var(--warn);font-weight:600}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px;margin:0 0 12px}.card b{display:block;margin-bottom:6px;overflow-wrap:anywhere}
label.o{display:flex;gap:12px;align-items:flex-start;font-weight:400;margin:0;padding:12px 0;border-top:1px solid var(--line);min-height:48px;overflow-wrap:anywhere}
label.o:first-of-type{border-top:0}label.o input{width:24px;height:24px;flex:none;margin:1px 0 0;padding:0;accent-color:var(--accent)}label.o span{min-width:0}
small{display:block;color:var(--muted);font-size:15px}
.two{background:none;color:var(--accent);border:1px solid var(--line);margin-top:14px}
.bar{position:fixed;left:0;right:0;bottom:0;background:var(--bg);border-top:1px solid var(--line);padding:12px 16px calc(12px + env(safe-area-inset-bottom))}.bar button{margin:0 auto;display:block;max-width:428px}
"""

    private fun doc(title: String, body: String) = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><title>${e(title)}</title><style>${PhoneSignInServer.STYLE}$MORE_STYLE</style></head>
<body><main>$body</main></body></html>"""

    private const val NOTE = "This page talks only to your TV over your home network. Nothing goes to the internet."

    private fun box(rows: Int, placeholder: String, name: String = "names", max: Int = BringNames.MAX_TEXT) =
        """<textarea id="$name" name="$name" rows="$rows" maxlength="$max" autocapitalize="words" autocorrect="off" autocomplete="off" spellcheck="false" placeholder="$placeholder"></textarea>"""

    /** First page: the box to type or paste in. */
    fun ask(note: String? = null): String = doc("Bring your favorites", """<h1>Bring your favorites</h1>
<p>Type or paste what you had in the other app, one on each line. Put your favorites first.</p>
${note?.let { "<p class=\"warn\">${e(it)}</p>" } ?: ""}
<form method="post" autocomplete="off"><label for="names">Your channels</label>
${box(7, "ESPN&#10;Fox News&#10;Food Network&#10;NBC Denver")}
<label for="titles">Movies and shows (optional)</label>
${box(7, "A Movie You Like (2024)&#10;A Show You Watch", "titles", BringTitles.MAX_TEXT)}
<p class="note">The year helps when two have the same name.</p>
<div class="bar"><button type="submit" name="act" value="send">Find them</button></div></form>
<p class="note">No need to be exact. You check the list before anything is added. $NOTE</p>""")

    /**
     * The list to check: what needs an answer first, then what wasn't found, then what was. `c<row>` is a pick, `f<row>`
     * another name, `k<row>` a tick to keep one. Row numbers and option numbers only; the TV looks them up.
     */
    fun check(l: BringList, note: String? = null, t: BringList = BringList(), version: Int = l.version): String {
        val both = listOf(l, t)
        val b = StringBuilder()
        b.append("<h1>").append(BringCopy.LIST_TITLE).append("</h1><p class=\"sum\">").append(e(BringCopy.summary(l, t))).append("</p>")
        (note ?: BringCopy.CUT.takeIf { l.cut } ?: BringCopy.CUT_TITLES.takeIf { t.cut })?.let { b.append("<p class=\"warn\">").append(e(it)).append("</p>") }
        b.append("<form method=\"post\" autocomplete=\"off\"><input type=\"hidden\" name=\"v\" value=\"").append(version).append("\">")
        // Enter in a text box presses the form's first button: look the names up again, never add.
        b.append("<button type=\"submit\" name=\"act\" value=\"again\" hidden></button>")
        fun option(name: String, value: String, checked: Boolean, type: String, title: String, sub: String) {
            b.append("<label class=\"o\"><input type=\"$type\" name=\"$name\" value=\"$value\"").append(if (checked) " checked" else "").append("><span>")
                .append(e(title)).append(if (sub.isEmpty()) "" else "<small>${e(sub)}</small>").append("</span></label>")
        }
        val picks = both.flatMap { it.rows }.filter { it.on && it.options.isNotEmpty() && (it.pick == null || it.options.size > 1) }
        if (picks.isNotEmpty()) {
            b.append("<h2>Which one?</h2>")
            picks.forEach { r ->
                b.append("<div class=\"card\"><b>").append(e(r.typed)).append("</b>")
                r.options.forEachIndexed { i, o -> option("c${r.id}", "$i", r.pick == i, "radio", o.name, o.section) }
                option("c${r.id}", "-", false, "radio", "None of these", "")
                if (r.more > 0) b.append(if (r.id > BringTitles.ROW_BASE) "<small>${r.more} more like it. To see them, search on the TV.</small>" else "<small>${r.more} more like it. To see them, type it below with your city.</small>")
                b.append("</div>")
            }
        }
        val missing = both.flatMap { it.missing }
        if (missing.isNotEmpty()) {
            b.append("<h2>Not found</h2><p>Try another name, or leave it.</p>")
            missing.forEach { r -> b.append("<label for=\"f${r.id}\">${e(r.typed)}</label><input id=\"f${r.id}\" name=\"f${r.id}\" maxlength=\"${if (r.id > BringTitles.ROW_BASE) BringTitles.MAX_LEN else BringNames.MAX_LEN}\" autocorrect=\"off\" autocomplete=\"off\" spellcheck=\"false\" placeholder=\"Another name\">") }
        }
        both.forEachIndexed { which, one ->
            val found = one.rows.filter { it.options.size == 1 && it.pick != null }
            if (found.isEmpty()) return@forEachIndexed
            b.append(if (which == 0) "<h2>Found</h2>" else "<h2>${BringCopy.TITLES}</h2>").append("<div class=\"card\">")
            found.forEach { r ->
                val same = r.typed.equals(r.hit!!.name, true)
                option("k${r.id}", "1", r.on, "checkbox", r.hit!!.name, listOfNotNull("You typed: ${r.typed}".takeIf { !same }, (if (which == 0) BringCopy.ALREADY else BringCopy.ALREADY_TITLE).takeIf { r.already }).joinToString(". "))
            }
            b.append("</div>")
        }
        b.append("<label for=\"names\">More channels</label>").append(box(3, "One on each line"))
        b.append("<label for=\"titles\">More movies and shows</label>").append(box(3, "One on each line", "titles", BringTitles.MAX_TEXT))
        b.append("<button class=\"two\" type=\"submit\" name=\"act\" value=\"again\">Look again</button>")
        b.append("<div class=\"bar\"><button type=\"submit\" name=\"act\" value=\"save\">${if (t.rows.isEmpty()) "Add to my favorites" else "Add to my lists"}</button></div></form><p class=\"note\">$NOTE</p>")
        return doc(BringCopy.LIST_TITLE, b.toString())
    }

    fun saved(n: Int, clash: List<String> = emptyList(), titles: Int = 0): String = PhoneSignInServer.page(BringCopy.addedAll(n, clash.size, titles), (if (clash.isEmpty()) "" else BringCopy.clash(clash) + " ") + "You can put your phone away. To take them back out, press Undo on the TV.", true)

    /** The page after it's over: used, or the code ran out. */
    fun closed(done: Boolean): String = if (done) PhoneSignInServer.page("All done here", "To bring more, open Bring your favorites on the TV again.", null)
        else PhoneSignInServer.page("This code has expired", "Use the new code on your TV.", null)
}
