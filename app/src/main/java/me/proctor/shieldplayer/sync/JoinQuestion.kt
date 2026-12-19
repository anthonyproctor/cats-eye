package me.proctor.shieldplayer.sync

/**
 * 1.38: the "which household profile is yours?" question of a join. "Decide later" closes the prompt but the join
 * stays open (the sync loop stays held); Settings > Hub and sync reopens it.
 */
class JoinQuestion {
    var showing: SyncManager.PairResult.Ask? = null; private set
    var waiting = false; private set
    fun asked(a: SyncManager.PairResult.Ask) { showing = a; waiting = true }
    fun decideLater() { showing = null }
    fun reopen(a: SyncManager.PairResult.Ask) = asked(a)
    fun answered() { showing = null; waiting = false }
}
