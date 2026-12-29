package io.gittask.app

import io.gittask.app.model.*
import io.gittask.app.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

internal class MemoryStore : HistoryStore {
    val files = mutableMapOf<Version, ByteArray>()
    var offline = false
    override fun versions() = files.keys.toList().also { if (offline) throw IOException() }
    override fun read(version: Version) = checkNotNull(files[version])
    override fun create(version: Version, bytes: ByteArray) {
        check(version !in files)
        files[version] = bytes
    }
}

class SyncTest {
    private val disk = MemoryStore()
    private val engine = History(disk)
    private val base = Repository.create("Example")
    private val t = Task("Night", "Shadows", Status.ACTIVE)
    private val repo = base.save(base.main, t)
    private val binding = Binding(Provider.GOOGLE, "list", "Tasks", "device")
    private fun edited(title: String) = repo.save(repo.main, t.copy(title = title))

    @Test fun completeVersionIncludesSourceAndMergeAndCanRestoreOffline() {
        val fork = repo.fork(repo.main, "export")
        val source = fork.save(fork.branches.last(), Task("Thumbnail"))
        val merged = source.planMerge(source.branches.last(), source.main).apply(emptyMap())
        val s1 = engine.sync(Payload(source), null)
        val s2 = engine.sync(Payload(merged, binding), s1.version.id)
        assertEquals(s2.version, Version.parse(s2.version.filename))
        assertEquals(listOf(s1.version.id), s2.version.parents)
        val backup = MemoryStore()
        History(backup).replicate(s2)
        disk.offline = true
        assertEquals(s2, backup.open(s2.version))
        assertEquals(merged.commits.last().merged, backup.open(s2.version).data.repository.branches.last().head)
        assertEquals(1, backup.files.size)
        assertFalse(String(s2.encode()).contains("password"))
    }

    @Test fun alreadyPublishedDoesNotEchoOrUseDeviceTime() {
        val first = engine.sync(Payload(repo), null)
        val second = engine.sync(Payload(edited("Other")), first.version.id)
        assertEquals(second, engine.sync(Payload(repo), first.version.id))
        assertEquals(second, engine.sync(second.data, second.version.id))
        assertEquals(2, disk.files.size)
    }

    @Test fun deletionOfPrimaryFileDoesNotSilentlyInitialize() {
        val first = engine.sync(Payload(repo), null)
        disk.files.clear()
        val e = assertThrows(SyncFailure::class.java) { engine.sync(Payload(repo), first.version.id) }
        assertEquals(Issue.MISSING, e.issue)
        assertTrue(disk.files.isEmpty())
    }

    @Test fun concurrentChangesCreateReviewableBranch() {
        val first = engine.sync(Payload(repo), null)
        engine.sync(Payload(edited("Tablet")), first.version.id)
        val merged = engine.sync(Payload(edited("Phone")), first.version.id)
        val result = merged.data.repository
        assertEquals(2, result.branches.size)
        assertEquals("Tablet", result.tasks(result.main)[t.id]?.title)
        val local = result.branches.last()
        assertEquals("Phone", result.tasks(local)[t.id]?.title)
        assertEquals(1, result.planMerge(local, result.main).conflicts.size)
        assertEquals(merged, disk.open(merged.version))
    }

    @Test fun twoPublishedTipsAreRetainedEvenWithSameTimestamp() {
        val root = engine.sync(Payload(repo), null)
        val versions = listOf("Phone", "Tablet").map {
            val v = Version(repo.id, parents = listOf(root.version.id), time = 10)
            Snapshot(v, Payload(edited(it))).also(disk::putVerified)
        }
        val merged = engine.sync(root.data, root.version.id)
        assertEquals(versions.map { it.version.id }.toSet(), merged.version.parents.toSet())
        assertEquals(2, merged.data.repository.branches.size)
        assertEquals(merged, engine.sync(merged.data, merged.version.id))
    }

    @Test fun malformedOrReplacedVersionStopsPublishing() {
        val first = engine.sync(Payload(repo), null)
        disk.files[first.version] = Snapshot(Version(repo.id), Payload(repo)).encode()
        assertThrows(SyncFailure::class.java) { engine.sync(Payload(edited("Other")), first.version.id) }
        assertNull(Version.parse("../" + first.version.filename))
        assertNull(Version.parse("gittask_...json"))
        assertEquals(1, disk.files.size)
    }

    @Test fun independentBackupFailureAndRetry() {
        val s = engine.sync(Payload(repo), null)
        val copy = MemoryStore()
        val other = MemoryStore()
        copy.offline = true
        assertThrows(IOException::class.java) { History(copy).replicate(s) }
        History(other).replicate(s)
        assertEquals(s, other.open(s.version))
        copy.offline = false
        repeat(2) { History(copy).replicate(s) }
        assertEquals(1, copy.files.size)
    }

    @Test fun externalTitleEditPreservesActiveAndNoEcho() {
        val view = t.fields().project(Provider.GOOGLE)
        val renamed = view.copy(title = "New")
        val merged = combine(Provider.GOOGLE, t.fields(), t.fields(), renamed)
        assertEquals(Status.ACTIVE, merged.status)
        assertEquals(merged, combine(Provider.GOOGLE, merged, merged, renamed))
        assertEquals(Status.DONE, combine(Provider.GOOGLE, merged, merged, renamed.copy(status = Status.DONE)).status)
        val both = combine(Provider.GOOGLE, t.fields(), t.fields().copy(notes = "Local"), renamed)
        assertEquals(merged.copy(notes = "Local"), both)
        assertThrows(SyncFailure::class.java) {
            combine(Provider.GOOGLE, t.fields(), t.fields().copy(title = "Local"), renamed)
        }
    }

    private class FakeTasks : TaskService {
        override val provider = Provider.GOOGLE
        val remote = mutableListOf<RemoteTask>()
        var timeout = false
        override fun lists() = listOf(RemoteList("list", "Tasks"))
        override fun fetch(list: String) = remote.toList()
        override fun create(list: String, fields: Fields): RemoteTask {
            val result = RemoteTask(newId(), fields)
            remote += result
            if (timeout) throw IOException()
            return result
        }
        override fun patch(list: String, old: RemoteTask, fields: Fields): RemoteTask =
            old.copy(fields = fields).also { remote[remote.indexOf(old)] = it }
    }

    @Test fun syncMainOnlyAndKeepHiddenItems() = runBlocking {
        val service = FakeTasks()
        val fork = repo.fork(repo.main, "secret")
        val privateRepo = fork.save(fork.branches.last(), Task("private"))
        val first = TaskPlan(privateRepo, binding, service, emptyList())
        assertEquals(1, first.outgoing)
        val next = first.apply { _, _ -> }
        assertEquals("Night", service.remote.single().fields.title)
        val after = TaskPlan(privateRepo, next.binding!!, service, service.fetch("list"))
        assertEquals(0, after.incoming + after.outgoing)
        val absent = TaskPlan(privateRepo, next.binding, service, emptyList())
        assertEquals(1, absent.skipped)
        assertEquals(0, absent.outgoing)
        val remote = service.remote.single()
        service.remote[0] = remote.copy(fields = remote.fields.copy(title = "Edited"))
        val updated = TaskPlan(privateRepo, next.binding, service, service.fetch("list")).apply { _, _ -> }
        val tasks = updated.repository.tasks(updated.repository.main)
        assertEquals("Edited", tasks[t.id]?.title)
        assertEquals(Status.ACTIVE, tasks[t.id]?.status)
        assertEquals(privateRepo.commits.size + 1, updated.repository.commits.size)
    }

    @Test fun changedAfterPreviewStopsWritesAndUncertainCreateKeepsJournal() {
        val service = FakeTasks()
        val first = TaskPlan(repo, binding, service, emptyList())
        service.remote += RemoteTask("a", t.fields())
        assertThrows(SyncFailure::class.java) { runBlocking { first.apply { _, _ -> } } }
        assertEquals(1, service.remote.size)
        service.remote.clear()
        service.timeout = true
        var pending: String? = null
        assertThrows(IOException::class.java) { runBlocking { first.apply { _, id -> pending = id } } }
        assertEquals(t.id, pending)
    }

    @Test fun calDavTextRoundTripFoldingAndPreservation() {
        val text = Fields("摄影📷".repeat(24), "A,B\nC;D\\E", Status.ACTIVE)
        val raw = VTodo.encode("id", text).replace("END:VTODO", "DUE;VALUE=DATE:20300101\r\nEND:VTODO")
        assertTrue(raw.lines().all { it.toByteArray().size <= 75 })
        val task = VTodo.decode("/tasks/abc.ics", "\"1\"", raw)
        assertEquals(text, task.fields)
        assertTrue(task.editable)
        val changed = VTodo.encode("", text.copy(status = Status.DONE), task)
        assertTrue(changed.contains("DUE;VALUE=DATE:20300101"))
        assertTrue(changed.contains("STATUS:COMPLETED"))
        assertTrue(changed.contains("UID:id"))
        assertFalse(VTodo.decode("id", "\"1\"", raw.replace("END:VTODO", "RRULE:FREQ=DAILY\r\nEND:VTODO")).editable)
    }

    @Test fun backupCatchesUpWithoutCreatingOldRoots() {
        val backup = MemoryStore()
        val replica = History(backup)
        var snap = engine.sync(Payload(repo), null)
        replica.replicate(snap, disk)
        for (i in 1..4) {
            val current = snap.data.repository
            snap = engine.sync(Payload(current.save(current.main, t.copy(title = "Version $i"))), snap.version.id)
        }
        replica.replicate(snap, disk)
        assertEquals(5, backup.files.size)
        assertEquals(snap, replica.sync(snap.data, snap.version.id))
    }

    @Test fun conflictingTitleCanBeResolvedWithoutLosingIndependentDescription() = runBlocking {
        val service = FakeTasks()
        val b = binding.copy(links = listOf(Link(t.id, "r", t.fields())))
        val local = repo.save(repo.main, t.copy(title = "Android", description = "Keep me"))
        service.remote += RemoteTask("r", Fields("Tablet", t.description, Status.TODO))
        val plan = TaskPlan(local, b, service, service.fetch("list"))
        assertEquals(1, plan.conflicts.size)
        plan.resolve(false)
        val outcome = plan.apply { _, _ -> }.repository
        val item = outcome.tasks(outcome.main).getValue(t.id)
        assertEquals("Tablet", item.title)
        assertEquals("Keep me", item.description)
        assertEquals(Status.ACTIVE, item.status)
    }
}
