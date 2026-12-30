package me.proctor.shieldplayer.cloud

/** What can be pressed under Google Drive's line in Settings. */
enum class CloudAct(val label: String) {
    SET_UP(CloudCopy.SET_UP), SYNC_NOW(CloudCopy.SYNC_NOW), TURN_OFF(CloudCopy.TURN_OFF), DELETE(CloudCopy.DELETE), SIGN_IN(CloudCopy.SIGN_IN), CONNECT_AGAIN(CloudCopy.CONNECT_AGAIN),
    LEAVE_OFF(CloudCopy.LEAVE_OFF), UPDATE(CloudCopy.CHECK_UPDATE), DELETE_AGAIN(CloudCopy.TRY_AGAIN), HOME_NO(CloudCopy.HOME_NO), HOME_YES(CloudCopy.HOME_YES),
}

/** Google Drive in Settings > Hub and sync: one plain line for every [CloudState], what it means, and what can be done. [primary]: the first press is the one to make. */
data class CloudLine(val text: String, val sub: String?, val acts: List<CloudAct>, val warn: Boolean = false, val primary: Boolean = false) {
    companion object {
        private val ON = listOf(CloudAct.SYNC_NOW, CloudAct.TURN_OFF, CloudAct.DELETE)

        /** [status]: null while Drive is off. [deleted]: it went off because the copy was deleted on another TV. [syncing]: Sync now was pressed, and nothing has come of it yet. */
        fun of(status: CloudSync.Status?, now: Long, email: String?, names: List<String>, deleted: Boolean = false, syncing: Boolean = false): CloudLine {
            val who = CloudCopy.keeping(email, names)
            fun wrong(text: String, sub: String, vararg acts: CloudAct) = CloudLine(text, sub, acts.toList(), warn = true, primary = true)
            return when (status?.state) {
                null, CloudState.OFF, CloudState.CODE, CloudState.CHOOSING ->
                    if (deleted) CloudLine(CloudCopy.DELETED_THERE, CloudCopy.STILL_HAS, listOf(CloudAct.SET_UP), primary = true) else CloudLine(CloudCopy.OFF, CloudCopy.OFF_SUB, listOf(CloudAct.SET_UP), primary = true)
                CloudState.SAVING -> CloudLine(CloudCopy.saving(names), who, ON)
                CloudState.ON -> CloudLine(if (syncing) CloudCopy.SYNCING else if (status.lastOk <= 0) CloudCopy.NOT_YET else CloudCopy.upToDate(now - status.lastOk), who, ON)
                CloudState.WAITING -> CloudLine(if (syncing) CloudCopy.SYNCING else CloudCopy.problem(CloudError.Offline()), CloudCopy.OFFLINE_SUB, ON, warn = !syncing)
                CloudState.FULL -> CloudLine(if (syncing) CloudCopy.SYNCING else CloudCopy.problem(CloudError.Full()), CloudCopy.FULL_SUB, ON, warn = !syncing)
                CloudState.TOO_BIG -> CloudLine(if (syncing) CloudCopy.SYNCING else CloudCopy.TOO_BIG, who, ON, warn = !syncing)
                CloudState.SIGN_IN -> wrong(CloudCopy.problem(CloudError.SignInEnded()), CloudCopy.SIGN_IN_SUB, CloudAct.SIGN_IN, CloudAct.TURN_OFF)
                CloudState.GONE -> wrong(CloudCopy.GONE, CloudCopy.GONE_SUB, CloudAct.CONNECT_AGAIN, CloudAct.LEAVE_OFF)
                CloudState.OTHER_HOME -> wrong(CloudCopy.HOME + ".", CloudCopy.homeBody(names) + " " + CloudCopy.HOME_LINE_SUB, CloudAct.HOME_NO, CloudAct.HOME_YES)
                CloudState.UPDATE -> wrong(CloudCopy.UPDATE, CloudCopy.UPDATE_SUB, CloudAct.UPDATE, CloudAct.TURN_OFF)
                CloudState.DELETING -> wrong(CloudCopy.DELETING, CloudCopy.DELETING_SUB, CloudAct.DELETE_AGAIN, CloudAct.TURN_OFF)
            }
        }
    }
}
