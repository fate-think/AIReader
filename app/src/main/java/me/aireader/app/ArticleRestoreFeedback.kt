package me.aireader.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException

/** UI feedback scoped to the reading page, including when the document changes during a restore. */
internal class ArticleRestoreFeedback {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    fun clearError() {
        error = null
    }

    suspend fun run(restore: suspend () -> Boolean): Boolean {
        if (busy) return false
        busy = true
        clearError()
        return try {
            restore().also { restored ->
                if (!restored) error = R.string.split_restore_incomplete
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ArticleSplitException) {
            error = if (failure.issue == SplitIssue.TOO_LARGE) R.string.split_too_large else R.string.split_failed
            false
        } catch (_: Exception) {
            error = R.string.split_failed
            false
        } finally {
            busy = false
        }
    }
}
