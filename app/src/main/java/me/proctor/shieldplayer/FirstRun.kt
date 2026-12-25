package me.proctor.shieldplayer

/**
 * 1.39 first-run guide (ideas desk first-run design A1 to A3, spec.md "1.39"). Pure Kotlin: which step comes next,
 * what Back does, the step line, the name rules and every word the guide shows, so all of it is unit tested
 * (FirstRunFlowTest, SetupCopyTest). The screens live in ui/FirstRunUi.kt.
 */
object FirstRun {
    enum class Step { WELCOME, SIGN_IN, NAME, HOME_HUB, JOIN, PIN, LOGINS, WHO, MAIN_TV, FAVORITES, EXTRAS, BETTING, DONE }

    /** Which way the person went on the first screen. */
    enum class Path { UNDECIDED, ONLY_TV, MORE_TVS, TV_HUB }

    /**
     * What's true right now, read fresh before every move (joining, signing in or making a PIN changes it).
     * [canMakePin]: this TV paired with the setup code, no PIN exists, and its hour isn't over (A3 step 6).
     */
    data class Facts(
        val signedIn: Boolean = false,
        val joined: Boolean = false,
        val builtInHub: Boolean = false,
        val canMakePin: Boolean = false,
        val pinSet: Boolean = false,
        val hubHasLogins: Boolean = true,
        val priorityTvExists: Boolean = true,
        /** 1.45: offer Bring your favorites: this profile has none, and this TV hasn't been asked before. */
        val askFavorites: Boolean = false,
        /** 1.46: ask about betting: a new install that hasn't answered. */
        val askBetting: Boolean = false,
    )

    /** A1: only on a TV with nothing saved: no login of its own, no hub, no profile, and the guide never finished. */
    fun shouldShow(hasLogin: Boolean, hubJoinedOrSelf: Boolean, hasProfiles: Boolean, finishedBefore: Boolean, preview: Boolean): Boolean =
        !hasLogin && !hubJoinedOrSelf && !hasProfiles && !finishedBefore && !preview

    /** The steps this path walks, in order, given what's true now. Steps that don't apply aren't in it (A2). */
    fun steps(path: Path, f: Facts): List<Step> = when (path) {
        Path.UNDECIDED -> listOf(Step.WELCOME)
        Path.ONLY_TV -> listOf(Step.WELCOME, Step.SIGN_IN, Step.WHO, Step.FAVORITES, Step.EXTRAS, Step.BETTING, Step.DONE)
        Path.TV_HUB -> listOf(Step.WELCOME, Step.NAME, Step.HOME_HUB, Step.SIGN_IN, Step.WHO, Step.FAVORITES, Step.EXTRAS, Step.BETTING, Step.DONE)
        Path.MORE_TVS -> buildList {
            add(Step.WELCOME); add(Step.NAME); add(Step.HOME_HUB); add(Step.JOIN)
            if (f.canMakePin) add(Step.PIN)
            if (f.joined && !f.hubHasLogins) add(Step.LOGINS)
            // A joined TV signs in through the hub; one that skipped joining (or whose hub has no logins) types its own.
            if (!f.joined || !f.hubHasLogins) add(Step.SIGN_IN)
            add(Step.WHO)
            if (f.joined && !f.builtInHub && f.pinSet && !f.priorityTvExists) add(Step.MAIN_TV)
            add(Step.FAVORITES); add(Step.EXTRAS); add(Step.BETTING); add(Step.DONE)
        }
    }.filter { (it != Step.FAVORITES || f.askFavorites) && (it != Step.BETTING || f.askBetting) }

    /** "Step 2 of 5": Done isn't counted, and neither is a step that doesn't apply. Null on Done. */
    fun stepLine(path: Path, f: Facts, at: Step): String? {
        if (at == Step.DONE) return null
        val counted = steps(path, f).filter { it != Step.DONE }
        val i = counted.indexOf(at)
        // Before the path is chosen the count isn't known yet, so the first screen shows no step line.
        if (path == Path.UNDECIDED || i < 0) return null
        return "Step ${i + 1} of ${counted.size}"
    }

    /** The step after [at] on [path], or Done. */
    fun next(path: Path, f: Facts, at: Step): Step {
        val s = steps(path, f)
        val i = s.indexOf(at)
        return if (i < 0) s.firstOrNull { it.ordinal > at.ordinal && it != Step.WELCOME } ?: Step.DONE else s.getOrElse(i + 1) { Step.DONE }
    }

    // ------------------------------------------------------------------ naming (A3 step 3)

    val ROOM_NAMES = listOf("Living room", "Bedroom", "Kitchen", "Family room", "Basement", "Office")
    const val NAME_MAX = 32

    /** The pills: the TV's own name from Android settings first (when set and valid), then the rooms. No repeats. */
    fun namePills(deviceName: String?): List<String> {
        val own = deviceName?.trim()?.takeIf { nameProblem(it) == null }
        return (listOfNotNull(own) + ROOM_NAMES).distinctBy { it.lowercase() }
    }

    /** 1 to 32 characters: letters, digits, spaces and ' - . only. Null when fine, else what to say. */
    fun nameProblem(name: String): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "Type a name for this TV."
            n.length > NAME_MAX -> "Keep it to $NAME_MAX characters."
            !n.all { it.isLetterOrDigit() || it == ' ' || it == '\'' || it == '-' || it == '.' } -> "Use letters, numbers, spaces and ' - . only."
            else -> null
        }
    }

    /** A code typed or pasted with spaces or dashes (F18): just the digits, at most 8. */
    fun cleanCode(s: String): String = s.filter { it.isDigit() }.take(8)

    // ------------------------------------------------------------------ Done (A3 step 11)

    /** One line on the Done screen: what's set, or what was skipped and where to find it later. */
    data class DoneLine(val text: String, val skipped: Boolean)

    fun doneLines(name: String?, hubName: String?, joined: Boolean, signedIn: Boolean, skipped: Set<Step>, teams: Int, favorites: Int = 0, bettingLines: Boolean = false): List<DoneLine> = buildList {
        name?.let { add(DoneLine("This TV: $it", false)) }
        when {
            joined -> add(DoneLine("Hub: ${hubName ?: "your home hub"}, joined", false))
            Step.HOME_HUB in skipped || Step.JOIN in skipped -> add(DoneLine("Hub: skipped. Later: Settings > Hub and sync > Set up more TVs", true))
        }
        if (Step.PIN in skipped) add(DoneLine("Household PIN: skipped. Later: Settings > Hub and sync", true))
        if (Step.LOGINS in skipped) add(DoneLine("Hub logins: skipped. Later: Settings > Hub and sync", true))
        add(DoneLine(if (signedIn) "Signed in" else "Not signed in yet", !signedIn))
        if (Step.WHO in skipped) add(DoneLine("Profiles: skipped. Later: the profile button at the top right", true))
        if (Step.MAIN_TV in skipped) add(DoneLine("Main TV: skipped. Later: Settings > Hub and sync", true))
        if (favorites > 0) add(DoneLine("Favorites: $favorites added", false)) else if (Step.FAVORITES in skipped) add(DoneLine(BringCopy.DONE_LATER, true))
        add(if (teams > 0) DoneLine("Your teams: $teams", false) else DoneLine("Your teams: skipped. Later: Settings > Sports and scores", true))
        if (bettingLines) add(DoneLine("Betting: just the lines", false)) else if (Step.BETTING in skipped) add(DoneLine("Betting: off. Later: Settings > Sports and scores", true))
    }
}

/**
 * Every word the guide shows (design "Error copy"; spec.md "1.39"). Rule: what happened, then what to do, in plain
 * words; "this TV", never "the Shield"; no raw code ever reaches the screen (an unknown code gets [generic]).
 */
object SetupCopy {
    /** [buttons]: what the screen offers, first one focused. [keepsInput]: true for every error but the PIN mismatch. */
    data class Err(val title: String, val body: String?, val buttons: List<String>, val keepsInput: Boolean = true)

    const val WELCOME_TITLE = "Welcome to Cats Eye"
    const val WELCOME_BODY = "Is this the only TV that will use Cats Eye?"
    const val ONLY_TV = "Yes, just this one"
    const val MORE_TVS = "No, there are more"
    const val LOOK_AROUND = "Look around first"
    fun foundTitle(hub: String) = "Found $hub on your network."
    const val JOIN_IT = "Join it"
    const val NOT_MINE = "That's not mine"
    const val NONE_OF_THESE = "None of these"
    const val LOOKING = "Looking for your home hub\u2026"

    const val NAME_TITLE = "What should we call this TV?"
    const val NAME_BODY = "Other TVs and the hub show this name."
    const val TYPE_A_NAME = "Type a name"
    fun nameTaken(name: String) = Err("Another TV is already called $name.", "Pick another name.", listOf("Back to names"))

    const val HUB_TITLE = "Do you have a Cats Eye home hub?"
    const val HUB_BODY = "A hub shares your logins between TVs, and lets the main TV go first when every login is busy."
    const val HUB_YES = "Yes, join it"
    const val HUB_HOWTO = "Not yet, show me how"
    const val HUB_THIS_TV = "Make this TV the hub"
    const val HUB_THIS_TV_LINE = "A TV hub can't pick a main TV. A Raspberry Pi or computer hub can."
    const val HUB_HOWTO_LINE = "When the installer finishes, it shows a setup code. Come back here and choose Yes."
    const val HUB_INSTALL_URL = "https://github.com/anthonyproctor/cats-eye/blob/main/hub/README.md"

    const val JOIN_TITLE = "Type the code your hub's installer showed."
    const val JOIN_BODY = "Lost it? On the hub run: catseye_hub.py code"
    const val JOIN_OTHER_TV = "On a TV that's already set up: Settings > Hub and sync > Add a TV."
    const val TYPE_ADDRESS = "Type the hub's address"

    const val PIN_TITLE = "Make a household PIN"
    const val PIN_BODY = "4 to 8 digits. You'll need it to add logins, add TVs, or pick the main TV. Anyone who knows it can do those things."
    const val SAVE_PIN = "Save PIN"
    const val PIN_SKIP_LINE = "You can make one later from this TV within the hour, or any time with the catseye tool."

    const val LOGINS_TITLE = "Add your TV service login"
    const val LOGINS_BODY = "The hub keeps it encrypted. Other TVs use it without seeing it."
    const val TYPE_IT_HERE = "Type it on this TV"
    const val ADD_ANOTHER = "Add another"

    const val WHO_TITLE = "Who's watching?"
    const val WHO_BODY = "Each person gets their own lists and Continue Watching."
    const val JUST_ME = "Just me"
    const val PICK_ONE = "Pick who's watching"
    const val ADD_PEOPLE = "Add people"

    const val MAIN_TITLE = "Is this the main TV?"
    const val MAIN_BODY = "When every login is busy, the main TV gets a stream first. The other TV stops and says why."
    const val MAIN_YES = "Yes, this is the main TV"
    const val NO = "No"

    const val EXTRAS_TITLE = "A few extras"
    const val EXTRAS_BODY = "Each one is optional. You can find them all in Settings later."
    const val TEAMS = "Your teams"
    const val TEAMS_LINE = "Scores and Coming Up for the teams you follow."
    const val SET_UP = "Set up"
    /**
     * F7. The 1.30 intro finder was removed in 1.36 (owner, 2026-12-14), so this promises only what the app still does:
     * the file's chapter markers and the shows where the viewer skipped the intro before (1.28 IntroLearn).
     */
    const val SKIP_INTRO = "Skip intro"
    const val SKIP_INTRO_LINE = "Works by itself: from chapter markers in the video, and on shows where you've skipped the intro before. Nothing to set up."
    const val FANTASY = "Fantasy"
    const val FANTASY_LINE = "Connect your ESPN league on the hub. Nothing to type on this TV."
    const val FANTASY_CONNECTED = "Connected through your hub."

    /** 1.46: asked once, on a new install only, right after the extras. */
    const val BETTING_TITLE = "Do you want betting on this TV?"
    const val BETTING_BODY = "Point spreads and other betting lines beside a game. Change it any time in Settings > Sports and scores."
    const val BETTING_LINES = "Just the lines"

    const val DONE_TITLE = "You're set up."
    const val START_WATCHING = "Start watching"
    const val ANOTHER_TV = "Set up another TV"
    const val ANOTHER_TV_LINE = "On the new TV: open Cats Eye, choose No, there are more, then type a code from Settings > Hub and sync > Add a TV on this TV."

    const val SKIP = "Skip this step"
    const val NEXT = "Next"
    const val CHANGE = "Change"
    const val TRY_AGAIN = "Try again"
    const val OK = "OK"

    /** Settings > Profiles and account (A1), and Settings > Hub and sync. */
    const val SETTINGS_GUIDE = "Set-up guide"
    const val SETTINGS_GUIDE_LINE = "Walk through setting up this TV again. Nothing you've set is cleared."
    const val SETTINGS_MORE_TVS = "Set up more TVs"
    /** F7: one Settings line for Skip intro (Settings > Playback). */
    const val SETTINGS_SKIP_INTRO = "Skip intro: $SKIP_INTRO_LINE"

    // ------------------------------------------------------------------ the error table

    val NO_HUB = Err("No hub found yet.", "Make sure the hub is on and on the same network. Or type its address.", listOf("Look again", TYPE_ADDRESS, SKIP))
    fun unreachable(addr: String) = Err("Can't reach a hub at ${shortAddr(addr)}.", "Check the address, and that the hub is on.", listOf(TRY_AGAIN, "Change address"))
    val NOT_HOME = Err("That address isn't on your home network.", "Cats Eye only joins a hub in your home or on your Tailscale.", listOf("Change address"))
    val NOT_A_HUB = Err("That isn't a Cats Eye hub.", "Check the address and the port (usually 8765).", listOf("Change address"))
    val HUB_TOO_OLD = Err("Your hub needs an update first.", "This TV needs hub 1.38 or newer. Run the installer again on the hub.", listOf(OK))
    val WRONG_CODE = Err("That code didn't match.", "Check the 8 digits and try again. Codes last 10 minutes.", listOf(TRY_AGAIN))
    val CODE_GONE = Err("That code has run out.", "Get a new one: on the hub run catseye_hub.py code, or use Add a TV on another TV.", listOf("Type a new code"))
    // 1.38.0 as published (re-check R1): both ways to reopen, a Pi or computer hub and a TV that is the hub.
    val PAIRING_CLOSED = Err("Your hub has paused pairing.", "There were too many wrong codes. On a Raspberry Pi or computer hub, run catseye_hub.py code. On a TV that is the hub, press New code in its Settings > Hub and sync.", listOf(OK))
    val TOO_MANY = Err("Too many tries for a moment.", "Wait a minute, then try again.", listOf(TRY_AGAIN))
    val UNTRUSTED = Err("That hub couldn't prove it's yours.", "Cats Eye stopped before sending anything. If you have two hubs, pick the other one.", listOf("Pick another hub"))
    val WRONG_ROLE = Err("That code isn't a TV code.", "It's for the catseye tool or a hub move. On the hub run catseye_hub.py code for a TV code.", listOf("Type a new code"))
    val BAD_TIME = Err("This TV's clock is off.", "Fix the date and time in the TV's settings, then try again.", listOf(TRY_AGAIN))
    val PIN_SHORT = Err("Use 4 to 8 digits.", null, emptyList())
    val PIN_MISMATCH = Err("Those didn't match.", "Type it again.", emptyList(), keepsInput = false)
    val PIN_EXISTS = Err("This household already has a PIN.", "Type it to carry on, or ask whoever made it.", listOf(OK))
    val SETUP_EXPIRED = Err("The time to make a PIN from this TV has passed.", "On the hub run catseye_hub.py code --setup and join again, or make it with the catseye tool.", listOf(OK))
    val PIN_ADMIN_ONLY = Err("Only the TV you set up with the setup code can make the PIN.", "Or make it with the catseye tool.", listOf(OK))
    val NO_PIN = Err("There's no household PIN yet.", "Make one first, on the setup TV or with the catseye tool.", listOf(OK))
    val WRONG_PIN = Err("That PIN isn't right.", "Check it and try again. After 10 wrong tries in an hour, PIN entry locks.", listOf(TRY_AGAIN))
    val PIN_LOCKED = Err("PIN entry is locked for now.", "Too many wrong PINs. It opens again within the hour.", listOf(OK))
    val NO_LOGINS = Err("Your hub has no logins yet.", "Add one now, or on another TV.", listOf("Add a login", SKIP))
    val ALL_BUSY = Err("Every login is in use right now.", "You're joined. Cats Eye will sign in when one frees up.", listOf(TRY_AGAIN, OK))
    /** Review 1.39 M1: a joined TV that was signed out here doesn't take the household login back by itself. */
    val SIGNED_OUT = Err("You signed this TV out.", "It stays signed out until you sign in again.", listOf("Use my home hub"))
    /** The lead's 1.39 round: these three get their own words, not the generic line. */
    val BAD_LOGIN = Err("The hub couldn't take that login.", "Check the server address and the username, then add it again.", listOf(TRY_AGAIN))
    val ID_TAKEN = Err("Another TV already shared a login under that name.", "Add it again: the hub gives it a new one.", listOf(TRY_AGAIN))
    val CODE_BUSY = Err("Your hub is showing a code for something else.", "It's for the catseye tool or a hub move. Finish or cancel that on the hub, then try again.", listOf(OK))
    /** 1.39.1 F6: the hub answered the sign-in and said no. */
    val HUB_REFUSED = Err("Your hub turned this TV away.", "Pair it again: Settings > Hub and sync > Set up more TVs. Or sign in with a login of this TV's own.", listOf(TRY_AGAIN))
    val HUB_LOST = Err("Lost touch with your hub.", "Your answers are saved. Check the hub, then try again.", listOf(TRY_AGAIN, SKIP))
    val PHONE_NO_NET = Err("Phone sign-in needs Wi-Fi or Ethernet.", null, listOf("Type on this TV"))
    val PHONE_EXPIRED = Err("The phone code ran out.", "Here's a new one.", emptyList())
    val PREVIEW_FULL = Err("There's no room to start the preview.", "Free some space in the TV's settings, or sign in instead.", listOf("Sign in", OK))
    // 1.38.0 re-check R2: Report a problem lives in Settings > Advanced > Updates and help.
    val GENERIC = Err("Something went wrong.", "Try again. If it keeps happening, use Report a problem in Settings > Advanced > Updates and help.", listOf(TRY_AGAIN))

    /**
     * A hub's name as anyone on the network can set it (mDNS, /v1/hello): only ASCII letters, digits, spaces and ' - . kept,
     * spaces collapsed, at most 32 characters (the same set as a TV's name; 1.39 second opinion Q1-3). Nothing left:
     * "Cats Eye hub".
     */
    fun safeHubName(raw: String?): String {
        // ASCII letters and digits only: a look-alike letter from another alphabet can't pass for the real hub's name.
        val kept = raw.orEmpty().map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '\'' || it == '-' || it == '.') it else ' ' }.joinToString("")
        return kept.trim().replace(Regex(" +"), " ").take(FirstRun.NAME_MAX).trim().ifEmpty { "Cats Eye hub" }
    }

    /** What the guide says about a hub before pairing (display only: the pin comes from the signed run). */
    // Re-check R6: a fingerprint shown before pairing can prove a mismatch, never a match, so the words ask for that only.
    fun peekLine(name: String, fingerprint: String) = "$name, fingerprint $fingerprint. If it doesn't match what your hub shows, pick another hub."

    /** An address shown in a title: the host and port only (never a path or anything after it). */
    fun shortAddr(addr: String): String = addr.trim().substringAfter("://").substringBefore('/').take(40)

    /** A hub's error code while pairing, naming, or making the PIN. Unknown codes get [GENERIC]; no code is ever shown. */
    fun forHubCode(code: String?, name: String? = null): Err = when (code) {
        "wrong_code", "bad_code", "proof_failed" -> WRONG_CODE
        "run_gone", "expired", "code_used", "no_code" -> CODE_GONE
        "pairing_closed" -> PAIRING_CLOSED
        "too_many_attempts", "rate_limited", "slow_down" -> TOO_MANY
        "bad_time", "clock_skew" -> BAD_TIME
        "name_taken" -> nameTaken(name ?: "that")
        "pin_exists" -> PIN_EXISTS
        "setup_expired" -> SETUP_EXPIRED
        "pin_admin_only" -> PIN_ADMIN_ONLY
        "no_pin_set" -> NO_PIN
        "wrong_pin" -> WRONG_PIN
        "pin_locked" -> PIN_LOCKED
        "bad_pin" -> PIN_SHORT
        "no_logins" -> NO_LOGINS
        "untrusted" -> UNTRUSTED
        "not_private" -> NOT_HOME
        "not_a_hub" -> NOT_A_HUB
        "too_old", "not_found" -> HUB_TOO_OLD
        "wrong_role" -> WRONG_ROLE
        "unreachable" -> HUB_LOST
        "bad_login" -> BAD_LOGIN
        "id_taken" -> ID_TAKEN
        "code_busy" -> CODE_BUSY
        else -> GENERIC
    }

    /** One line for a toast or a note (title, then the line under it). */
    fun line(e: Err): String = if (e.body == null) e.title else "${e.title} ${e.body}"

    /** F11: the sign-in errors in this table's words ("this TV", never "the Shield"). */
    fun signIn(kind: ErrorKind, status: String? = null): Friendly = when (kind) {
        ErrorKind.BAD_LOGIN -> Friendly(kind, "Wrong username or password.", "Check them with your TV service.", "Edit sign-in")
        ErrorKind.ACCOUNT_INACTIVE -> Friendly(kind, "Your account isn\u2019t active.", "Your TV service says it\u2019s ${status?.lowercase() ?: "not active"}.")
        ErrorKind.UNREACHABLE -> Friendly(kind, "Can\u2019t reach your TV service.", "Check this TV\u2019s internet connection.")
        ErrorKind.BAD_ADDRESS, ErrorKind.NOT_XTREAM -> Friendly(kind, "That server address doesn\u2019t look right.", "It usually looks like http://name.com:8080.", "Edit server")
        ErrorKind.STREAM_LIMIT -> Friendly(kind, "This login is in use on another device.", "Stop it there, or add another login.")
        else -> Errors.friendly(kind, status)
    }
}
