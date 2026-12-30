package me.proctor.shieldplayer.cloud

/** Every word about Google on screen, in one place so a test can check them. */
object CloudCopy {
    const val CONNECT = "Connect your Google account"
    const val STEP_1 = "1. On your phone or computer, go to"
    const val STEP_2 = "2. Type this code"
    const val STEP_3 = "3. Pick your Google account and press Allow."
    const val QR = "Or point your phone's camera here, then type the code."
    const val WAITING = "Waiting for you\u2026 The code lasts 30 minutes."

    fun signIn(o: GoogleSignIn.Outcome): String = when (o) {
        GoogleSignIn.Outcome.DONE -> "Connected"
        GoogleSignIn.Outcome.PRESSED_NO -> "You pressed No on your phone. Nothing was connected."
        GoogleSignIn.Outcome.RAN_OUT -> "That code ran out. Nothing was connected."
        GoogleSignIn.Outcome.WORK_ACCOUNT -> "This work or school account doesn't allow it. Use a personal one."
        GoogleSignIn.Outcome.WRONG_ACCOUNT -> "This account can't be used with this version of Cats Eye."
        GoogleSignIn.Outcome.NOT_AVAILABLE -> "Google sync isn't available in this version. Check for an update."
        GoogleSignIn.Outcome.NO_FOLDER -> "Google wasn't allowed to keep files for Cats Eye. Try again and leave that box ticked."
        GoogleSignIn.Outcome.NOT_KEPT -> "This TV couldn't keep the sign-in. Nothing was connected."
        GoogleSignIn.Outcome.CANCELLED -> "Cancelled. Nothing was connected."
    }

    fun problem(e: CloudError): String = when (e) {
        is CloudError.Offline -> "Can't reach Google right now."
        is CloudError.SignInEnded -> "Google needs you to sign in again."
        is CloudError.Full -> "Your Google storage is full."
        is CloudError.SlowDown -> "Google asked this TV to slow down. Try again in a few minutes."
        is CloudError.Blocked -> "Google said no to this version of Cats Eye."
        is CloudError.Missing -> "That file isn't in the Google copy any more."
        is CloudError.Broken -> "Google's answer didn't make sense."
        is CloudError.NoMemory -> "This TV ran out of memory."
    }

    // ---- Settings > Hub and sync (the words of the screens approved 12/29/2026)
    const val TITLE = "Google Drive"
    const val SET_UP = "Set up Google Drive"
    const val SYNC_NOW = "Sync now"
    const val TURN_OFF = "Turn off on this TV"
    const val DELETE = "Delete the Google copy"
    const val SIGN_IN = "Sign in again"
    const val CONNECT_AGAIN = "Connect again"
    const val LEAVE_OFF = "Leave it off"
    const val CHECK_UPDATE = "Check for update"
    const val TRY_AGAIN = "Try again"
    const val OFF = "Off."
    const val OFF_SUB = "Keep your lists the same on every TV, even away from home. Free, with your own Google account."
    const val DELETED_THERE = "Off. The Google copy was deleted on another TV."
    const val STILL_HAS = "This TV still has all its lists."
    const val NOT_YET = "On. This TV checks with Google in a moment."
    const val SYNCING = "Syncing\u2026"
    const val OFFLINE_SUB = "Your changes are kept on this TV and go up later. On hotel Wi-Fi, check that it doesn't need a sign-in page."
    const val SIGN_IN_SUB = "Your lists are safe on this TV. New changes wait here until you do."
    const val FULL_SUB = "This TV can't save new changes there. Free some space in Google, then press Sync now."
    const val GONE = "The Google copy was deleted or started over."
    const val GONE_SUB = "This TV still has all its lists. Nothing is sent until you choose."
    const val UPDATE = "Update Cats Eye on this TV to keep syncing."
    const val UPDATE_SUB = "Another TV has a newer version. Your changes are kept here until then."
    const val TOO_BIG = "There's more here than Google sync can carry. New changes still sync."
    const val DELETING = "Couldn't finish deleting the Google copy."
    const val DELETING_SUB = "Some of it is still in Google. Nothing new is sent there."
    fun saving(names: List<String>) = "Saving ${list(names)}\u2026"
    fun upToDate(agoMs: Long) = "Up to date, " + (agoMs / 60_000).let { m -> when { m < 1 -> "just now"; m < 60 -> "$m min ago"; m < 48 * 60 -> "${m / 60} h ago"; else -> "${m / 1440} days ago" } } + "."
    fun keeping(email: String?, names: List<String>) = (email?.let { "$it. " } ?: "") + "Keeping ${list(names)}."

    /** "Sam", "Sam and Riley", "Sam, Riley and 3 others": never more than three parts, however many live there. */
    fun list(names: List<String>): String = when {
        names.isEmpty() -> "your lists"
        names.size <= 2 -> names.joinToString(" and ")
        names.size == 3 -> "${names[0]}, ${names[1]} and ${names[2]}"
        else -> "${names[0]}, ${names[1]} and ${names.size - 2} others"
    }
    private fun are(names: List<String>) = if (names.size == 1) "is" else "are"

    // ---- turning it on
    const val INTRO = "Keep your lists the same on every TV"
    const val INTRO_BODY = "Cats Eye keeps a small copy in your own Google Drive, in a folder named Cats Eye. It can only see the files it makes there."
    fun facts(names: List<String>) = listOf(
        "Saved" to (if (names.isEmpty()) "Names" else list(names) + ": names") + ", favorites, lists, what you watched, where you stopped, and choices like hidden channels",
        "Never sent" to "Your TV login, passwords and PINs",
        "Who sees it" to "Anyone who can sign in to that Google account, or who you share the files with. Google stores it. It never comes to us.")
    const val CONTINUE = "Continue"
    const val NOT_NOW = "Not now"
    const val CANCEL = "Cancel"
    const val CLOSE = "Close"
    const val DONE = "Done"
    const val ASKING = "Asking Google for a code\u2026"
    const val LOOKING = "Looking in your Google account\u2026"
    const val SAVING_NOTE = "You can close this. It carries on by itself."
    const val NEW_CODE = "New code"
    const val RAN_OUT = "That code ran out"
    const val RAN_OUT_BODY = "Nothing was connected. Get a new code when you have your phone handy."
    const val NOT_CONNECTED = "Not connected"
    const val NOTHING_CONNECTED = "Nothing was connected."
    const val STARTED = "Google Drive is on. It carries on by itself, and Settings says how it's going."
    const val CONNECTED = "Connected"
    fun connected(names: List<String>, made: Boolean) = (if (made) "${list(names)} ${are(names)} saved." else "${list(names)} ${are(names)} here.") + " This TV keeps the copy up to date by itself. Do the same on your other TVs."
    const val NOT_MINE = "Not my account"
    const val UNDOING = "Taking it out of that account\u2026"
    const val NOT_UNDONE = "Couldn't take it all out of that account"

    // ---- who is who
    fun found(names: List<String>) = "${list(names)} ${are(names)} on this account"
    const val FOUND_BODY = "Use them on this TV?"
    const val YES_USE = "Yes, use them"
    const val OTHER_ACCOUNT = "Use a different account"
    const val EMPTY = "Nothing is saved on this account yet"
    const val EMPTY_BODY = "If your other TV uses a different Google account, pick that one."
    const val TYPE_NAME = "Type a name"
    const val FROM_GOOGLE = "Get them from Google Drive"
    const val GUIDE_WHO = "Who's watching on this TV?"
    const val GUIDE_WHO_BODY = "Already use Cats Eye on another TV? Bring your people and lists over."
    fun who(name: String) = "Who is \"$name\" on this TV?"
    fun whoBody(name: String, there: List<String>, favorites: Int) = "This account has ${list(there)}. " +
        if (favorites > 0) "\"$name\" has $favorites favorite${if (favorites == 1) "" else "s"} on this TV." else "\"$name\" has lists on this TV."
    fun isThem(name: String, them: String) = "$name is $them: put the lists together"
    fun someoneElse(name: String) = "Someone else: keep $name too"
    const val WHOSE = "Whose lists go to this account?"
    const val WHOSE_BODY = "It isn't the account this TV used before. Nobody's lists go there until you pick them."
    const val WHOSE_NONE = "Pick at least one person first."
    const val WAS_DELETED = "The copy on this account was deleted"
    const val WAS_DELETED_BODY = "Somebody chose that on one of your TVs. Start a new one with the lists on this TV?"
    const val START_NEW = "Start a new copy"

    // ---- PINs
    fun enterPin(name: String) = "Enter $name's PIN"
    const val ENTER_ANY_PIN = "Enter anyone's PIN"
    fun pinButton(name: String) = "$name's PIN"
    fun usesPin(name: String) = "$name uses a PIN"
    const val PIN_BODY = "PINs are never sent to Google, so make one for this TV. It can be the same one."
    const val PIN_AGAIN = "Type it once more."
    const val PIN_DIFFERENT = "Those two weren't the same. Try again."
    fun pinLater(name: String) = "Later: keep $name locked on this TV"
    fun pinLocked(name: String) = "$name is locked on this TV"
    const val PIN_LOCKED_BODY = "This TV doesn't know the PIN, because PINs are never sent to Google. Sign in to the same Google account once more, then make one here."
    const val MAKE_PIN = "Make a PIN"
    const val PIN_MADE = "PIN made for this TV."
    const val PIN_WRONG_ACCOUNT = "That isn't this TV's Google account"
    const val PIN_WRONG_BODY = "Use the account this TV syncs with, so nobody else can unlock it."

    // ---- turning it off
    const val OFF_ASK = "Turn off Google Drive on this TV?"
    const val OFF_BODY = "This TV forgets the Google sign-in. Its lists stay here, the Google copy stays too, and other TVs keep syncing."
    const val KEEP_ON = "Keep it on"
    const val OFF_YES = "Turn off"
    const val TURNING_OFF = "Turning off\u2026"
    const val TURNING_OFF_BODY = "Sending the last changes first. That can take 15 seconds."
    const val DONT_WAIT = "Don't wait"
    const val OFF_HERE = "Google Drive is off on this TV. Its lists stay."
    const val DELETE_ASK = "Delete the Google copy?"
    const val DELETE_BODY = "Syncing through Google stops on every TV. Each TV keeps the lists it has now. The deleted copy can't be brought back."
    const val KEEP = "Keep it"
    const val DELETE_YES = "Delete it"
    const val DELETING_NOW = "Deleting the Google copy\u2026"
    const val STOP = "Stop"
    const val NOT_DELETED = "Couldn't finish deleting"
    const val DELETED = "The Google copy is deleted"
    const val DELETED_BODY = "Your TVs keep their own lists. The other TVs stop syncing the next time they're on."
    const val DELETED_MORE = "The Cats Eye folder in your Drive now holds only a small note that stops your other TVs. Once they've all stopped you can delete it. To remove Cats Eye from the account too, open myaccount.google.com/connections."

    // ---- another household
    const val HOME = "This TV joined a different home"
    fun homeBody(names: List<String>) = "Google Drive still holds ${if (names.isEmpty()) "the" else list(names) + "'s"} lists from before. Should they mix with this home's lists?"
    const val HOME_NO = "No, turn Google Drive off here"
    const val HOME_STAY_OFF = "No, leave Google Drive off"
    const val HOME_YES = "Yes, it's the same household"
    const val HOME_LINE_SUB = "Nothing goes to Google or comes from it until you choose."
    const val HOME_LATER = "This TV isn't syncing yet. Settings, Hub and sync brings the question back."
    const val HOME_ON_TV = "Paired. One question about Google Drive is on the TV."

    /** What stopped a sign-in: a title, and what to do. */
    fun ended(o: GoogleSignIn.Outcome): Pair<String, String> = when (o) {
        GoogleSignIn.Outcome.RAN_OUT -> RAN_OUT to RAN_OUT_BODY
        else -> NOT_CONNECTED to signIn(o)
    }
}
