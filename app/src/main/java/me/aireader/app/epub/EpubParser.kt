package me.aireader.app.epub

import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

class EpubParser(private val limits: EpubLimits = EpubLimits()) {
    /** Local inputs remain owned by the caller and must remain stable while the session is open. */
    suspend fun openFile(file: File, displayName: String = file.name): EpubBookSession =
        open(displayName) { check -> EpubArchive.open(file, false, limits, check) }

    /** The parser owns only the generated file. The input stream is consumed and closed here. */
    suspend fun openStream(directory: File, displayName: String, openInput: () -> InputStream): EpubBookSession =
        open(displayName) { check ->
            val temporary = EpubCache.reserve(directory)
            try {
                EpubCache.copy(temporary, limits, check, openInput)
                EpubArchive.open(temporary, true, limits, check)
            } catch (failure: Throwable) {
                EpubCache.release(temporary)
                throw failure
            }
        }

    private suspend fun open(displayName: String, acquire: (check: () -> Unit) -> EpubArchive): EpubBookSession {
        val parent = currentCoroutineContext()
        var acquired: EpubArchive? = null
        try {
            // Assign ownership before the dispatcher can discard a successful value on cancellation.
            runInterruptible(Dispatchers.IO) { acquired = acquire { parent.ensureActive() } }
            val archive = checkNotNull(acquired)
            return withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                val budget = EpubBudget(limits.taskBytes) { context.ensureActive() }
                val book = loadPackage(archive, displayName.takeIf(String::isNotBlank) ?: "EPUB", limits, budget)
                val directory = loadDirectory(archive, book, limits, budget)
                budget.check()
                EpubBookSession(archive, book, directory, limits)
            }
        } catch (failure: Throwable) {
            // Closing an archive has no externally visible effects on caller-owned files.
            acquired?.let { runCatching { it.close() } }
            when (failure) {
                is IOException, is SecurityException -> throw EpubException(EpubError.ACCESS, cause = failure)
                else -> throw failure
            }
        }
    }
}
