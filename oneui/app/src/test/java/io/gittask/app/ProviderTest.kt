package io.gittask.app

import io.gittask.app.model.Repository
import io.gittask.app.model.Status
import io.gittask.app.sync.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProviderTest {
    private val server = MockWebServer()
    private val root = server.url("/private/")
    private val net = Transport(root, "Bearer fake-for-loopback")

    @After fun close() = server.shutdown()

    private fun reply(data: String = "", status: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(data))
    }

    @Test fun davBackupEnumeratesPutsAndReadsItBack() {
        val data = Payload(Repository.create("Test"))
        val s = Snapshot(Version(data.repository.id), data)
        val name = s.version.filename
        reply("""<d:multistatus xmlns:d="DAV:"><d:response><d:href>/private/$name</d:href>
            <d:propstat><d:prop/><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>""", 207)
        reply(status = 201)
        reply(s.encode().decodeToString())
        val remote = WebDav(net)
        assertEquals(listOf(s.version), remote.versions())
        remote.putVerified(s)
        server.takeRequest().also {
            assertEquals("PROPFIND", it.method)
            assertEquals("1", it.getHeader("Depth"))
        }
        server.takeRequest().also {
            assertEquals("PUT", it.method)
            assertEquals("/private/$name", it.path)
            assertEquals("*", it.getHeader("If-None-Match"))
        }
        assertEquals("GET", server.takeRequest().method)
    }

    @Test fun rejectCrossOriginRedirectsAndXmlEntities() {
        assertThrows(SyncFailure::class.java) { endpoint("http://example.test/insecure") }
        assertThrows(SyncFailure::class.java) { endpoint("https://u:p@example.test/root") }
        assertThrows(SyncFailure::class.java) { net.checkUrl("https://example.test/elsewhere".toHttpUrl()) }
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location","https://example.test/"))
        assertThrows(SyncFailure::class.java) { net.call(root) }
        reply("""<!DOCTYPE root><d:multistatus xmlns:d="DAV:"/>""", 207)
        assertThrows(SyncFailure::class.java) { WebDav(net).versions() }
        assertEquals(2, server.requestCount)
    }

    @Test fun googleHistoryUsesAppFolderAndPages() {
        val repo = Repository.create("A")
        val s = Snapshot(Version(repo.id), Payload(repo))
        val drive = DriveStore(net)
        reply("""{"nextPageToken":"next","files":[]}""")
        reply("""{"files":[]}""")
        reply("""{"id":"file-id"}""")
        reply(s.encode().decodeToString())
        assertTrue(drive.versions().isEmpty())
        drive.putVerified(s)
        assertEquals("appDataFolder", server.takeRequest().requestUrl?.queryParameter("spaces"))
        assertEquals("next", server.takeRequest().requestUrl?.queryParameter("pageToken"))
        val request = server.takeRequest()
        assertTrue(request.body.readUtf8().contains("appDataFolder"))
        assertEquals("/private/drive/v3/files/file-id?alt=media", server.takeRequest().path)
    }

    @Test fun oneDriveUsesOnlyAppRootAndConditionalCreation() {
        val store = OneDriveStore(net)
        val r = Repository.create("A")
        val snap = Snapshot(Version(r.id), Payload(r))
        reply("""{"value":[]}""")
        reply(status = 201)
        reply(snap.encode().decodeToString())
        store.versions()
        store.putVerified(snap)
        assertTrue(server.takeRequest().path!!.startsWith("/private/drive/special/approot/children"))
        val create = server.takeRequest()
        assertEquals("*", create.getHeader("If-None-Match"))
        assertEquals("fail", create.requestUrl!!.queryParameter("@microsoft.graph.conflictBehavior"))
        assertEquals("/private/drive/special/approot:/${snap.version.filename}:/content", server.takeRequest().path)
    }

    @Test fun googleTaskPagesAndPartialPatchesDoNotReplaceNotesDatesOrPrivateMetadata() {
        val api = CloudTasks(net, Provider.GOOGLE)
        reply("""{"items":[{"id":"r","title":"A","notes":"x","status":"needsAction","etag":"etag1"}],"nextPageToken":"more"}""")
        reply("""{"items":[]}""")
        val task = api.fetch("list").single()
        reply("""{"id":"r","title":"B","notes":"x","status":"needsAction"}""")
        api.patch("list", task, task.fields.copy(title = "B"))
        assertEquals("true", server.takeRequest().requestUrl?.queryParameter("showHidden"))
        assertEquals("more", server.takeRequest().requestUrl?.queryParameter("pageToken"))
        val req = server.takeRequest()
        assertEquals("etag1", req.getHeader("If-Match"))
        assertEquals("PATCH", req.method)
        assertEquals("""{"title":"B"}""", req.body.readUtf8())
    }

    @Test fun microsoftPreservesRichTextAndReadsAllTaskPages() {
        val api = CloudTasks(net, Provider.MICROSOFT)
        val next = server.url("/private/todo/lists/a/tasks?p=2")
        reply("""{"value":[{"id":"r","title":"A","body":{"contentType":"html","content":"<b>x</b>"},"status":"completed"}],"@odata.nextLink":"$next"}""")
        reply("""{"value":[{"id":"s","title":"B","status":"inProgress"}]}""")
        val tasks = api.fetch("a")
        assertFalse(tasks[0].editable)
        assertEquals(Status.ACTIVE, tasks[1].fields.status)
        reply("""{"title":"C","status":"inProgress","id":"q"}""",201)
        api.create("a", Fields("C", "", Status.ACTIVE))
        repeat(2) { server.takeRequest() }
        assertEquals("inProgress", JSONObject(server.takeRequest().body.readUtf8()).getString("status"))
    }

    @Test fun caldavReadsOnlyTodosAndUsesIfMatch() {
        val api = CalDav(net)
        val body = VTodo.encode("abc", Fields("X", "description", Status.ACTIVE))
        reply("""<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:response>
            <d:href>/private/x.ics</d:href><d:propstat><d:prop><d:getetag>"version"</d:getetag>
            <c:calendar-data>$body</c:calendar-data></d:prop><d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat></d:response></d:multistatus>""",207)
        val old = api.fetch(root.toString()).single()
        reply(status = 204)
        reply(body.replace("SUMMARY:X","SUMMARY:Y"))
        assertEquals("Y", api.patch(root.toString(), old, old.fields.copy(title = "Y")).fields.title)
        assertEquals("REPORT", server.takeRequest().method)
        val req = server.takeRequest()
        assertEquals("\"version\"", req.getHeader("If-Match"))
        assertTrue(req.body.readUtf8().contains("SUMMARY:Y"))
    }
}
