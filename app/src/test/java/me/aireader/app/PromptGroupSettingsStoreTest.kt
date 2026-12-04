package me.aireader.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PromptGroupSettingsStoreTest {
    @Test fun groupsStartCollapsedAndPersistIndependently() = runBlocking {
        val file = File.createTempFile("aireader-groups-", ".preferences_pb")
        file.delete()
        val firstScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val first = PromptGroupSettingsStore(PreferenceDataStoreFactory.create(
                scope = firstScope, produceFile = { file }))
            assertTrue(first.expanded.first().isEmpty())
            first.setExpanded(PromptGroup.COMMON, true)
            first.setExpanded(PromptGroup.ARGUMENT, true)
            first.setExpanded(PromptGroup.COMMON, false)
            assertEquals(setOf(PromptGroup.ARGUMENT), first.expanded.first())
            firstScope.coroutineContext[Job]!!.cancelAndJoin()

            val secondScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            try {
                val second = PromptGroupSettingsStore(PreferenceDataStoreFactory.create(
                    scope = secondScope, produceFile = { file }))
                assertEquals(setOf(PromptGroup.ARGUMENT), second.expanded.first())
            } finally { secondScope.coroutineContext[Job]!!.cancelAndJoin() }
        } finally {
            if (firstScope.coroutineContext[Job]!!.isActive)
                firstScope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }
}
