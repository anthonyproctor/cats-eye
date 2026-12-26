package me.proctor.shieldplayer.shots

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import kotlinx.coroutines.CancellationException

/**
 * The app's setContent for tests: import this one instead of androidx.activity.compose.setContent.
 *
 * An endless animation (a long name scrolling on its focused card, the guide's title) never ends on the tests' clock, which
 * stands still after a capture: the main looper then runs frames for ever inside one settle or press, until the heap is
 * full and the screen is dead. On 2026-12-26 that took 22 minutes and read as "Back doesn't work". Here endless animations
 * don't start, as in Compose's own test rule: a long name stays at its beginning. Nothing changes in the app.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun ComponentActivity.setContent(content: @Composable () -> Unit) =
    setContent(parent = window.decorView.createLifecycleAwareWindowRecomposer(NoEndlessAnimations, lifecycle), content = content)

private object NoEndlessAnimations : InfiniteAnimationPolicy {
    override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R = throw CancellationException("no endless animations in tests")
}
