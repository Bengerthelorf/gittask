package io.gittask.app

import io.gittask.app.data.Catalog
import io.gittask.app.data.CatalogJson
import io.gittask.app.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class BackupTest {
    private fun read(bytes: ByteArray) = bytes.inputStream().use(Catalog::readBackup)
    private val repo = Repository.create("中文 🌿").run { save(main, Task("拍照", "备忘\n第二行")) }
    private fun serialized() = CatalogJson.encode(listOf(repo))

    @Test fun readsPlainAndBomPrefixedBackupsWithoutLosingUnicode() {
        for (prefix in listOf("", "\uFEFF", " \r\n")) {
            assertEquals(repo, read((prefix + serialized()).toByteArray()).single())
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(CatalogJson.encode(emptyList()).toByteArray())
        }
    }

    @Test fun rejectsUnknownHeadOrAHeadOnAnUnrelatedBranch() {
        val fork = repo.fork(repo.main, "second")
        for (invalid in listOf("missing", repo.main.head)) {
            val json = JSONObject(CatalogJson.encode(listOf(fork)))
            json.getJSONArray("repositories").getJSONObject(0).getJSONArray("branches")
                .getJSONObject(1).put("head", invalid)
            assertThrows(IllegalArgumentException::class.java) { read(json.toString().toByteArray()) }
        }
    }

    @Test fun rejectsDuplicatesAndInvalidSecondParentsBeforeLoading() {
        val c = repo.commits.last()
        val corrupt = listOf(
            repo.copy(commits = repo.commits + c),
            repo.copy(commits = repo.commits.dropLast(1) + c.copy(merged = c.parent)),
            repo.copy(commits = repo.commits.dropLast(1) + c.copy(changes = emptyList())),
            repo.copy(commits = repo.commits.dropLast(1) + c.copy(parent = null)),
            repo.copy(color = "invalid"),
        )
        corrupt.forEach { item ->
            assertThrows(IllegalArgumentException::class.java) {
                read(CatalogJson.encode(listOf(item)).toByteArray())
            }
        }
    }

    @Test fun binaryFrameWhoseLengthStartsWithJsonBraceIsStillHive() {
        val key = repo.id.toByteArray()
        val json = """{"id":"${repo.id}","name":"Film","createdAt":3,"branches":[
            {"id":"main","name":"main","isMain":true,"createdAt":3,"tasks":[],"commits":[]}
        ]}""".toByteArray()
        val rawSize = 15 + key.size + json.size
        val size = rawSize + (123 - rawSize).mod(256)
        val frame = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        frame.putInt(size).put(1).put(key.size.toByte()).put(key)
        frame.put(4).putInt(json.size + size - rawSize).put(json)
        while (frame.remaining() > 4) frame.put(32)
        frame.putInt(CRC32().apply { update(frame.array(), 0, size - 4) }.value.toInt())
        assertEquals('{'.code, frame[0].toInt())
        assertEquals("Film", read(frame.array()).single().name)
    }

    @Test fun actualFlutterMergeKeepsMessageAndRejectsTruncation() {
        val bytes = javaClass.getResourceAsStream("/flutter.hive")!!.use { it.readBytes() }
        val merge = read(bytes).single().commits.single { it.action == Action.MERGE }
        assertEquals("Merge branch: feature -> main", merge.related)
        assertThrows(IllegalArgumentException::class.java) { read(bytes.copyOf(bytes.size - 1)) }
    }
}
