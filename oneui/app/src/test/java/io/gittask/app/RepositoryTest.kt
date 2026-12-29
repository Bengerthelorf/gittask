package io.gittask.app

import io.gittask.app.data.CatalogJson
import io.gittask.app.data.readHive
import io.gittask.app.model.*
import org.junit.Assert.*
import org.junit.Test

class RepositoryTest {
    private val original = Task("Plan", id = "item")
    private val root = Repository.create("GitTask")
    private val start = root.save(root.main, original)
    private val forked = start.fork(start.main, "design")
    private val Repository.feature get() = branches.last()
    private val Repository.item get() = tasks(main).getValue(original.id)

    @Test fun forkSharesHistoryButNotLaterEdits() {
        val edited = forked.save(forked.feature, original.copy(status = Status.ACTIVE))
        assertEquals(Status.TODO, edited.item.status)
        assertEquals(Status.ACTIVE, edited.tasks(edited.feature).getValue("item").status)
        assertEquals(1, edited.history(edited.main, original.id).size)
        assertEquals(2, edited.history(edited.feature, original.id).size)
        assertEquals(4, edited.history().size)
        assertSame(edited, edited.save(edited.main, edited.item))
        assertThrows(IllegalArgumentException::class.java) { edited.removeBranch(edited.main) }
        assertThrows(IllegalArgumentException::class.java) { edited.editBranch(edited.main, "master", "") }
        assertThrows(IllegalArgumentException::class.java) { edited.fork(edited.main, " DESIGN ") }
        assertThrows(IllegalArgumentException::class.java) { edited.planMerge(edited.main, edited.main) }
    }

    @Test fun mergeDisjointUpdatesAndRememberSourceHead() {
        var repo = forked.save(forked.main, original.copy(title = "Schedule"))
        repo = repo.save(repo.feature, original.copy(status = Status.DONE))
        val plan = repo.planMerge(repo.feature, repo.main)
        assertTrue(plan.conflicts.isEmpty())
        assertEquals(1, plan.automatic.size)
        val merged = plan.apply(emptyMap())
        assertEquals("Schedule", merged.item.title)
        assertEquals(Status.DONE, merged.item.status)
        assertEquals(repo.feature.head, merged.commits.last().merged)
        assertTrue(merged.planMerge(merged.feature, merged.main).upToDate)
        val after = merged.save(merged.feature, original.copy(status = Status.ACTIVE))
        assertEquals("Schedule", after.planMerge(after.feature, after.main).apply(emptyMap()).item.title)
        val removed = merged.removeBranch(merged.feature)
        assertEquals(merged.commits, removed.commits)
        assertEquals(merged.item, removed.item)
    }

    @Test fun explicitConflictChoicePreservesUnrelatedEditsEvenWithClockSkew() {
        var repo = forked.save(forked.main, original.copy(title = "A", status = Status.DONE), 3000)
        repo = repo.save(repo.feature, original.copy(title = "B", description = "New note"), 1000)
        val plan = repo.planMerge(repo.feature, repo.main)
        assertEquals(original.title, plan.conflicts.single().base!!.title)
        assertThrows(IllegalArgumentException::class.java) { plan.apply(emptyMap()) }
        for (side in Side.entries) {
            val merged = plan.apply(mapOf("item" to side))
            assertEquals(if (side == Side.SOURCE) "B" else "A", merged.item.title)
            assertEquals(Status.DONE, merged.item.status)
            assertEquals("New note", merged.item.description)
            assertEquals(repo.item, merged.commits.last().changes.single().before)
        }
    }

    @Test fun deletionAndEditNeverSilentlyResurrect() {
        val deleted = forked.delete(forked.feature, original.id)
        val merged = deleted.planMerge(deleted.feature, deleted.main).apply(emptyMap())
        assertTrue(merged.tasks(merged.main).isEmpty())
        val divergent = deleted.save(deleted.main, original.copy(description = "Edited"))
        val plan = divergent.planMerge(divergent.feature, divergent.main)
        assertNull(plan.conflicts.single().takeSource)
        val keep = plan.apply(mapOf("item" to Side.TARGET))
        assertEquals("Edited", keep.item.description)
        assertTrue(keep.planMerge(keep.feature, keep.main).upToDate)
        val reverse = divergent.planMerge(divergent.main, divergent.feature)
        assertNull(reverse.conflicts.single().keepTarget)
        val restore = reverse.apply(mapOf("item" to Side.SOURCE))
        assertEquals("Edited", restore.tasks(restore.feature).getValue("item").description)
    }

    @Test fun nestedForksAndSiblingsUseTheCorrectBaseAfterRemovingParent() {
        var repo = forked.save(forked.feature, original.copy(title = "Common"))
        repo = repo.fork(repo.feature, "child")
        repo = repo.fork(repo.branches[1], "sibling")
        repo = repo.removeBranch(repo.branches[1])
        assertEquals(repo.main.id, repo.branches[1].parentId)
        repo = repo.save(repo.branches[1], repo.tasks(repo.branches[1]).getValue("item").copy(title = "Edited"))
        repo = repo.save(repo.feature, repo.tasks(repo.feature).getValue("item").copy(status = Status.ACTIVE))
        val merged = repo.planMerge(repo.feature, repo.branches[1]).apply(emptyMap())
        val result = merged.tasks(merged.branches[1]).getValue("item")
        assertEquals("Edited", result.title)
        assertEquals(Status.ACTIVE, result.status)
        assertEquals(start.item.title, merged.item.title)
    }

    @Test fun nativeJsonRoundtripAndMalformedHistory() {
        val repo = forked.delete(forked.feature, "item")
        val merged = repo.planMerge(repo.feature, repo.main).apply(emptyMap()).copy(pinned = true)
        val text = CatalogJson.encode(listOf(merged))
        assertEquals(merged, CatalogJson.decode(text).single())
        val reversed = CatalogJson.encode(listOf(merged.copy(commits = merged.commits.reversed())))
        assertThrows(IllegalArgumentException::class.java) { CatalogJson.decode(reversed) }
        assertThrows(IllegalArgumentException::class.java) { CatalogJson.decode(text.replace("catalog.v1", "catalog.v9")) }
    }

    @Test fun actualFlutterHiveBoxDeduplicatesCommitsAndHonorsDeletes() {
        val data = javaClass.getResourceAsStream("/flutter.hive")!!.use { it.readBytes() }
        val repo = readHive(data).single()
        assertEquals("迁移演练", repo.name)
        assertEquals(listOf("main", "feature"), repo.branches.map(Branch::name))
        assertEquals(2, repo.tasks(repo.main).size)
        assertEquals(repo.tasks(repo.feature), repo.tasks(repo.main))
        assertEquals(Status.DONE, repo.tasks(repo.main).values.first { it.title == "First task" }.status)
        assertEquals(1, repo.commits.count { it.action == Action.FORK })
        assertEquals(1, repo.commits.count { it.action == Action.MERGE })
        assertEquals(3, repo.commits.count { it.action == Action.CHANGE })
        assertEquals(repo, CatalogJson.decode(CatalogJson.encode(listOf(repo))).single())
        data[48] = 42
        assertThrows(IllegalArgumentException::class.java) { readHive(data) }
    }
}
