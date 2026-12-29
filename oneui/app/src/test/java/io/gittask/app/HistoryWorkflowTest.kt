package io.gittask.app

import androidx.test.core.app.ApplicationProvider
import io.gittask.app.data.CatalogState
import io.gittask.app.model.Repository
import io.gittask.app.model.Task
import io.gittask.app.sync.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryWorkflowTest {
    @Test fun primaryReplicasPartialFailurePromotionAndRestore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<GitTask>()
        val catalog = context.catalog
        catalog.state.first { it is CatalogState.Ready }
        val stores = Destination.entries.associateWith { MemoryStore() }
        val manager = SyncManager(context, catalog, openStore = stores::getValue)
        val a = Destination.WEBDAV
        val b = Destination.DRIVE
        val c = Destination.ONEDRIVE
        val r = Repository.create("Multi")
        catalog.replace(null, r)
        manager.exclusive {
            for (d in listOf(a, b, c)) manager.sync(r, d)
            assertEquals(a, manager.config(r.id).primary)
            val before = stores.getValue(c).versions().single()
            val updated = r.save(r.main, Task("New task"))
            catalog.replace(r, updated)
            stores.getValue(c).offline = true
            val error = runCatching { manager.sync(updated) }.exceptionOrNull() as SyncFailure
            assertEquals(Issue.PARTIAL, error.issue)
            assertEquals(setOf(c), manager.config(r.id).failed)
            assertEquals(2, stores.getValue(b).versions().size)
            stores.getValue(c).offline = false
            assertTrue(runCatching { manager.promote(updated, c, false) }.isFailure)
            manager.sync(updated)
            manager.promote(updated, c, false)
            assertEquals(listOf(c, a, b), manager.config(r.id).destinations)
            manager.disconnect(r.id, b)
            assertEquals(2, stores.getValue(b).versions().size)
            manager.restore(stores.getValue(b).open(before))
            assertEquals(2, catalog.items.size)
            assertEquals(updated, catalog.items.first())
            assertTrue(catalog.items.last().tasks(catalog.items.last().main).isEmpty())
            assertNull(manager.config(catalog.items.last().id).primary)
            catalog.replace(updated, null)
            assertNull(manager.config(r.id).primary)
        }
    }
}
