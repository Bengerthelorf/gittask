package io.gittask.app

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import io.gittask.app.data.CatalogState
import io.gittask.app.data.sampleRepositories
import io.gittask.app.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Each test owns one generated repository and leaves unrelated local data intact. */
class WorkflowTest {
    private val device = InstrumentationRegistry.getInstrumentation()
    private val app = device.targetContext.applicationContext as GitTask

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun onMain(action: () -> Unit) = device.runOnMainSync(action)
    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 180_000
        do {
            var ok = false
            onMain { ok = condition() }
            if (ok) return
            SystemClock.sleep(65)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Timeout waiting for $description")
    }

    // A visible Activity is sufficient. Waiting for the entire UI queue to idle
    // can time out on a software emulator still laying out off-screen content.
    private inline fun <reified T : Activity> launch(repo: Repository): T {
        app.startActivity(Intent(app, T::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("repository", repo.id).putExtra("source", repo.branches.last().id))
        var page: T? = null
        await("resumed " + T::class.java.simpleName) {
            page = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<T>().firstOrNull { it.intent.getStringExtra("repository") == repo.id }
            page != null
        }
        return checkNotNull(page)
    }

    private fun fixture(checks: (Repository) -> Unit) {
        val sample = app.sampleRepositories().first()
        runBlocking {
            assertTrue(app.catalog.state.first { it !is CatalogState.Loading } is CatalogState.Ready)
            app.catalog.replace(null, sample)
        }
        try {
            checks(sample)
        } finally {
            runBlocking {
                val existing = app.catalog.items.find { it.id == sample.id }
                if (existing != null) app.catalog.replace(existing, null)
            }
            app.preferences.edit().remove("branch.${sample.id}").apply()
        }
    }

    @Test fun syncPageStartsOfflineAndDeviceKeyProtectsCredentials() = fixture { repo ->
        val activity = launch<SyncActivity>(repo)
        try {
            await("history destinations") {
                val labels = activity.window.decorView.descendants().filterIsInstance<TextView>()
                labels.any { it.text.toString() == "WebDAV" }
            }
            assertTrue(app.cloud.config(repo.id).destinations.isEmpty())
            val vault = app.cloud.accounts.vault
            val key = "test-" + java.util.UUID.randomUUID()
            val value = java.util.UUID.randomUUID().toString()
            try {
                vault.put(key, org.json.JSONObject().put("value", value))
                assertEquals(value, vault.get(key).getString("value"))
                val raw = app.getSharedPreferences("cloud_accounts", 0).getString(key, null)
                assertFalse(checkNotNull(raw).contains(value))
            } finally {
                vault.forget(key)
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    @Test fun statusTapPersistsAndHistoryNavigates() = fixture { repo ->
        val activity = launch<RepositoryActivity>(repo)
        try {
            val root = activity.window.decorView
            val active = repo.tasks(repo.main).values.first { it.status == Status.ACTIVE }
            fun control() = root.descendants().firstOrNull {
                it.id == R.id.status_action && it.contentDescription.toString().contains(active.title)
            }
            await("status control") { control()?.isShown == true }
            onMain { assertTrue(control()!!.performClick()) }
            await("commit") {
                val changed = activity.repository
                changed.tasks(changed.main)[active.id]?.status == Status.DONE
            }
            onMain {
                val pager = activity.findViewById<ViewPager2>(R.id.pages)
                pager.setCurrentItem(2, false)
            }
            await("latest commit") {
                root.descendants().filterIsInstance<TextView>().any {
                    it.text.toString() == activity.getString(R.string.finished_task, active.title)
                }
            }
            onMain {
                val revision = activity.repository.commits.last()
                activity.revision(revision.id)
            }
            await("commit detail sheet") {
                val sheet = activity.supportFragmentManager.findFragmentByTag("detail")
                sheet?.view?.descendants()?.filterIsInstance<TextView>()?.any {
                    it.text.toString().endsWith(activity.getString(R.string.after))
                } == true
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    @Test fun mergeRequiresResolutionAndKeepsSource() = fixture { original ->
        val activity = launch<MergeActivity>(original)
        try {
            val root = activity.window.decorView
            val source = original.branches.last()
            // The instrumentation application and a localized Activity may have
            // different locales. Match the stored text, just as the UI does.
            val option = original.planMerge(source, original.main).conflicts.single().takeSource!!.description
            val confirm = activity.findViewById<View>(R.id.confirm_merge)
            fun choice() = root.descendants().filterIsInstance<TextView>().firstOrNull {
                it.text.toString() == option
            }
            await("conflict options") { choice()?.isShown == true }
            onMain {
                assertFalse(confirm.isEnabled)
                var row: View = choice()!!
                while (!row.isClickable) row = row.parent as View
                assertTrue(row.performClick())
            }
            await("enabled confirmation") { confirm.isEnabled }
            onMain { assertTrue(confirm.performClick()) }
            await("merge on disk") {
                app.catalog.items.find { it.id == original.id }?.commits?.last()?.merged == source.head
            }
            val result = app.catalog.items.first { it.id == original.id }
            assertEquals(source, result.branch(source.id))
            assertEquals(original.tasks(original.main).size + 1, result.tasks(result.main).size)
            assertTrue(result.tasks(result.main).values.any { it.description == option })
        } finally {
            onMain { activity.finish() }
        }
    }
}
