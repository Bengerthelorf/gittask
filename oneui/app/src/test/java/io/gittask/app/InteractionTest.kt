package io.gittask.app

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import dev.oneuiproject.oneui.layout.ToolbarLayout
import io.gittask.app.data.*
import io.gittask.app.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/** Exercise actual Android views against a fresh, private application directory for each test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34, 36], qualifiers = "zh-rCN-w384dp-h832dp-port-notnight-360dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InteractionTest {
    private val app get() = ApplicationProvider.getApplicationContext<GitTask>()
    private val catalog get() = app.catalog

    private fun settle() {
        val main = Shadows.shadowOf(Looper.getMainLooper())
        main.idleFor(700, TimeUnit.MILLISECONDS)
        main.idle()
    }

    // File IO and ListAdapter's diff worker run on real background threads.
    private fun await(name: String, condition: () -> Boolean) {
        repeat(150) {
            settle()
            if (condition()) return
            Thread.sleep(15)
        }
        fail("Timed out waiting for $name")
    }

    private fun fixture(): Repository {
        val sample = app.sampleRepositories().first()
        runBlocking {
            assertTrue(catalog.state.first { it !is CatalogState.Loading } is CatalogState.Ready)
            catalog.replace(null, sample)
        }
        return sample
    }

    private fun View.nodes(): Sequence<View> = sequence {
        val view = this@nodes
        yield(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) yieldAll(view.getChildAt(i).nodes())
        }
    }

    private fun View.textNode(text: String) = nodes().filterIsInstance<TextView>()
        .firstOrNull { it.text.toString() == text }

    private fun View.press() {
        var node = this
        while (!node.isClickable) node = node.parent as View
        assertTrue(node.performClick())
        settle()
    }

    private fun PageActivity.editor() =
        (supportFragmentManager.findFragmentByTag("editor") as Editor).dialog as AlertDialog

    private fun PageActivity.titleField() = editor().findViewById<EditText>(R.id.input_title)!!
    private fun PageActivity.notes() = editor().findViewById<EditText>(R.id.input_description)!!
    private fun PageActivity.ok() = editor().getButton(AlertDialog.BUTTON_POSITIVE)!!

    private fun gallery(item: Repository) = Robolectric.buildActivity(
        RepositoryActivity::class.java, Intent(app, RepositoryActivity::class.java).putExtra("repository", item.id),
    ).setup().also { settle() }

    @Test fun syncIsOptInAndListsAreIndependent() {
        val repo = fixture()
        val c = Robolectric.buildActivity(SyncActivity::class.java,
            Intent(app, SyncActivity::class.java).putExtra("repository", repo.id)).setup()
        val page = c.get()
        val root = page.window.decorView
        await("sync locations") { root.textNode("OneDrive") != null }
        for (name in listOf("Google Drive", "WebDAV", "OneDrive")) {
            assertNotNull(root.textNode(name))
            assertFalse(root.nodes().filterIsInstance<android.widget.CheckBox>().first {
                it.contentDescription == name
            }.isChecked)
        }
        assertNull(catalog.binding(repo.id))
        assertTrue(app.cloud.config(repo.id).destinations.isEmpty())
        root.textNode("WebDAV")!!.press()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()!!
        dialog.cancel()
        settle()
        assertTrue(app.cloud.config(repo.id).destinations.isEmpty())
        c.pause().stop().destroy()
    }

    @Test fun repositoryFormRestoresDraftValidatesAndCreates() {
        runBlocking { assertTrue(catalog.state.first { it !is CatalogState.Loading } is CatalogState.Ready) }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val page = controller.get()
        settle()
        page.findViewById<View>(R.id.add_item).press()
        assertFalse(page.ok().isEnabled)
        page.titleField().setText("    ")
        assertFalse(page.ok().isEnabled)
        page.titleField().setText("  Capture  ")
        page.notes().setText("Detail text")
        assertTrue(page.ok().isEnabled)

        controller.recreate()
        settle()
        val restored = controller.get()
        assertEquals("  Capture  ", restored.titleField().text.toString())
        assertEquals("Detail text", restored.notes().text.toString())
        restored.titleField().onEditorAction(EditorInfo.IME_ACTION_DONE)
        await("creation") { catalog.items.size == 1 }
        val item = catalog.items.single()
        assertEquals("Capture", item.name)
        assertEquals("Detail text", item.description)
        assertEquals("main", item.main.name)
        val disk = runBlocking { Catalog(app).state.first { it !is CatalogState.Loading } } as CatalogState.Ready
        assertEquals(item, disk.repositories.single())
    }

    @Test fun branchFormAndStatusWorkflow() {
        val controller = gallery(fixture())
        val page = controller.get()
        page.editBranch(page.repository, page.current)
        settle()
        page.titleField().setText("  MAIN  ")
        assertFalse(page.ok().isEnabled)
        page.titleField().setText(" retouch ")
        assertTrue(page.ok().isEnabled)
        page.ok().press()
        await("selection") { page.current.name == "retouch" }
        assertEquals(page.repository.tasks(page.current), page.repository.tasks(page.repository.main))

        page.editTask(page.repository, page.current)
        settle()
        page.titleField().setText("Keep an original")
        page.ok().press()
        fun task() = page.repository.tasks(page.current).values.firstOrNull { it.title == "Keep an original" }
        await("task") { task() != null }
        assertFalse(page.repository.tasks(page.repository.main).values.any { it.title == "Keep an original" })
        val id = task()!!.id
        page.changeStatus(id, Status.ACTIVE)
        await("active") { task()?.status == Status.ACTIVE }
        page.details(id)
        settle()
        val sheet = page.supportFragmentManager.findFragmentByTag("detail") as DetailSheet
        sheet.requireView().textNode(app.getString(R.string.finish_task))!!.press()
        await("finish") { task()?.status == Status.DONE }

        page.findViewById<ViewPager2>(R.id.pages).setCurrentItem(2, false)
        settle()
        controller.recreate()
        settle()
        assertEquals(2, controller.get().findViewById<ViewPager2>(R.id.pages).currentItem)
        assertEquals("retouch", controller.get().current.name)
    }

    @Test fun choiceSurvivesRecreationButIsInvalidatedByNewCommit() {
        val item = fixture()
        val controller = Robolectric.buildActivity(MergeActivity::class.java, Intent(app, MergeActivity::class.java)
            .putExtra("repository", item.id).putExtra("source", item.branches.last().id)).setup()
        settle()
        val label = app.getString(R.string.demo_export_b)
        fun confirm() = controller.get().findViewById<View>(R.id.confirm_merge)
        assertFalse(confirm().isEnabled)
        controller.get().window.decorView.textNode(label)!!.press()
        assertTrue(confirm().isEnabled)
        controller.recreate()
        settle()
        assertTrue(confirm().isEnabled)

        val next = item.save(item.main, Task("A fresh change"))
        runBlocking { catalog.replace(item, next) }
        await("reset") { !confirm().isEnabled }
        controller.get().window.decorView.textNode(label)!!.press()
        confirm().press()
        await("merge") { catalog.items.single().commits.last().merged == item.branches.last().head }
        val result = catalog.items.single()
        assertTrue(result.tasks(result.main).values.any { it.title == "A fresh change" })
        assertTrue(result.tasks(result.main).values.any { it.description == label })
        assertEquals(item.branches.last(), result.branches.last())
    }

    @Test fun globalSearchFindsTaskAndKeepsQueryOnRotation() {
        fixture()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val page = controller.get()
        settle()
        page.findViewById<View>(R.id.search_action).press()
        val search = page.window.decorView.nodes().filterIsInstance<SearchView>().first { it.isShown }
        search.setQuery("默认导出", false)
        val title = app.getString(R.string.demo_export)
        await("results") { page.window.decorView.textNode(title) != null }
        controller.recreate()
        settle()
        val restored = controller.get()
        val bar = restored.findViewById<ToolbarLayout>(R.id.toolbar_layout)
        assertTrue(bar.isSearchMode)
        await("restored search") { restored.window.decorView.textNode(title) != null }
        bar.endSearchMode()
        await("normal list") { restored.window.decorView.textNode(app.getString(R.string.demo_name)) != null }
    }

    @Test fun firstLoadMigratesHiveOnceWithoutTouchingTheOriginal() {
        val bytes = javaClass.getResourceAsStream("/flutter.hive")!!.use { it.readBytes() }
        val legacy = File(app.getDir("flutter", 0), "repositories.hive")
        legacy.writeBytes(bytes)
        val migrated = runBlocking {
            (catalog.state.first { it !is CatalogState.Loading } as CatalogState.Ready).repositories.single()
        }
        val native = File(app.filesDir, "catalog.json")
        assertEquals(migrated, CatalogJson.decode(native.readText()).single())
        assertArrayEquals(bytes, legacy.readBytes())
        val edit = migrated.save(migrated.main, Task("Native edit"))
        runBlocking { catalog.replace(migrated, edit) }
        val reloaded = runBlocking {
            (Catalog(app).state.first { it !is CatalogState.Loading } as CatalogState.Ready).repositories
        }
        assertEquals(listOf(edit), reloaded)
        assertArrayEquals(bytes, legacy.readBytes())
    }

    @Test fun commonVersionShowsTheAncestorWithoutMakingAChoice() {
        val item = fixture()
        val controller = Robolectric.buildActivity(MergeActivity::class.java, Intent(app, MergeActivity::class.java)
            .putExtra("repository", item.id).putExtra("source", item.branches.last().id)).setup()
        settle()
        val page = controller.get()
        val root = page.window.decorView
        root.textNode(app.getString(R.string.original))!!.press()
        val original = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(original.isShowing)
        val content = original.window!!.decorView
        assertNotNull(content.textNode(app.getString(R.string.demo_export_info)))
        assertNull(content.textNode(app.getString(R.string.demo_export_b)))
        original.dismiss()
        settle()
        assertFalse(page.findViewById<View>(R.id.confirm_merge).isEnabled)
    }

    @Test fun corruptCatalogRetryAndStaleWritersNeverOverwriteData() {
        val file = File(app.filesDir, "catalog.json")
        file.writeText("oops")
        val error = runBlocking { catalog.state.first { it !is CatalogState.Loading } }
        assertTrue(error is CatalogState.Failed)
        val page = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        settle()
        val retry = page.window.decorView.textNode(app.getString(R.string.retry))
        assertNotNull(retry)
        assertEquals("oops", file.readText())
        val item = Repository.create("Recovery")
        file.writeText(CatalogJson.encode(listOf(item)))
        retry!!.press()
        await("recovery") { page.window.decorView.textNode(item.name) != null }
        val updated = item.save(item.main, Task("First"))
        runBlocking { catalog.replace(item, updated) }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { catalog.replace(item, item.save(item.main, Task("Stale"))) }
        }
        assertEquals(updated, CatalogJson.decode(file.readText()).single())
        runBlocking { catalog.addCopies(listOf(updated)) }
        assertEquals(2, catalog.items.map { it.id }.distinct().size)
        assertEquals(updated, catalog.items.first())
    }
}
