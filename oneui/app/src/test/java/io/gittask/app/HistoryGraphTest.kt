package io.gittask.app

import io.gittask.app.model.*
import org.junit.Assert.*
import org.junit.Test

class HistoryGraphTest {
    @Test fun sharedHistoryHasOneNodeAndAlignedEdges() {
        var repo = Repository.create("Studio")
        repo = repo.save(repo.main, Task("Parent"))
        repo = repo.fork(repo.main, "layout")
        repo = repo.save(repo.main, Task("Main"))
        repo = repo.save(repo.branches.last(), Task("Branch"))
        repo = repo.planMerge(repo.branches.last(), repo.main).apply(emptyMap())
        val rows = historyGraph(repo.history())
        assertEquals(6, rows.size)
        assertEquals(2, rows.first().below.size)
        assertEquals(setOf(0, 1), rows.first().below.map { it.edge }.toSet())
        assertEquals(1, rows.first { it.commit.action == Action.FORK }.lane)
        rows.zipWithNext { upper, lower ->
            assertEquals(upper.below.map { it.edge }.toSet(), lower.above.map { it.edge }.toSet())
        }
        assertTrue(rows.last().below.isEmpty())
        assertTrue(rows.first().above.isEmpty())
        val filtered = historyGraph(repo.history().filter { it.action == Action.MERGE })
        assertTrue(filtered.single().below.isEmpty())
    }

    @Test fun twoBranchesMayBeIdenticalButStillNeedAMergeRecord() {
        var repo = Repository.create("Demo")
        repo = repo.fork(repo.main, "test")
        val plan = repo.planMerge(repo.branches.last(), repo.main)
        assertFalse(plan.upToDate)
        assertTrue(plan.changes(emptyMap()).isEmpty())
        val merged = plan.apply(emptyMap())
        assertTrue(merged.planMerge(merged.branches.last(), merged.main).upToDate)
        assertEquals(3, merged.commits.size)
    }

    @Test fun updatesToBothSidesOfAFieldAreNeverOverwrittenByTimestamp() {
        var repo = Repository.create("Demo")
        val task = Task("Hello")
        repo = repo.save(repo.main, task)
        repo = repo.fork(repo.main, "copy")
        repo = repo.save(repo.main, task.copy(status = Status.ACTIVE))
        repo = repo.save(repo.branches.last(), task.copy(status = Status.DONE))
        val plan = repo.planMerge(repo.branches.last(), repo.main)
        val conflict = plan.conflicts.single()
        assertEquals(Status.ACTIVE, conflict.keepTarget?.status)
        assertEquals(Status.DONE, conflict.takeSource?.status)
        val resolved = plan.apply(mapOf(task.id to Side.SOURCE))
        assertEquals(Status.DONE, resolved.tasks(resolved.main).getValue(task.id).status)
        assertEquals(5, resolved.history(resolved.main).count { it.action != Action.ROOT })
    }

    @Test fun noDanglingLanesWhenParentBranchWasRemoved() {
        var repo = Repository.create("Demo")
        repo = repo.fork(repo.main, "parent")
        repo = repo.fork(repo.branches.last(), "child")
        repo = repo.removeBranch(repo.branches[1])
        val sequence = historyGraph(repo.history(repo.branches.last()))
        assertEquals(listOf("child", "parent", "main"), sequence.map { it.commit.branchName })
        assertEquals(repo.main.id, repo.branches.last().parentId)
    }

    @Test fun sequentialForksReuseLanesWithoutLosingTheirColors() {
        var repo = Repository.create("Film")
        repeat(20) { count ->
            repo = repo.fork(repo.main, "take-$count")
            repo = repo.save(repo.branches.last(), Task("Frame $count"))
            repo = repo.planMerge(repo.branches.last(), repo.main).apply(emptyMap())
            repo = repo.save(repo.main, Task("Review $count"))
        }
        val graph = historyGraph(repo.history())
        assertTrue(graph.all { it.lanes == 2 })
        val forks = graph.filter { it.commit.action == Action.FORK }
        assertEquals(20, forks.size)
        assertEquals(20, forks.map { it.commit.branchId }.distinct().size)
        assertTrue(forks.all { it.lane == 1 })
        graph.zipWithNext { upper, lower ->
            assertEquals(upper.below.map { it.edge to it.branchId }.toSet(),
                lower.above.map { it.edge to it.branchId }.toSet())
        }
    }

    @Test fun overlappingBranchesUseDistinctLanesAndCollapseOnlyBeyondBudget() {
        var repo = Repository.create("Film")
        repeat(7) { repo = repo.fork(repo.main, "idea-$it") }
        val graph = historyGraph(repo.history())
        assertEquals(8, graph.map { it.lane }.distinct().size)
        assertEquals(7, graph.last().above.size)
        assertTrue(historyGraph(repo.history(), 6).all { it.above.isEmpty() && it.below.isEmpty() })
        assertEquals(2, historyGraph(repo.history(repo.branches.last()), 6).first().lanes)
    }
}
