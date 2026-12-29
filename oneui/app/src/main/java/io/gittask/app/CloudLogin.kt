package io.gittask.app

import android.accounts.AccountManager
import android.content.Intent
import android.text.InputType
import android.widget.ScrollView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.Identity
import io.gittask.app.sync.*
import io.gittask.app.ui.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal class CloudLogin(private val page: SyncActivity) {
    private var afterLogin: (() -> Unit)? = null
    private var key: String? = null
    private var googleName: String? = null

    private val consent = page.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val data = result.data ?: return@registerForActivityResult
        try {
            val token = Identity.getAuthorizationClient(page).getAuthorizationResultFromIntent(data)
            ensure(!token.accessToken.isNullOrBlank(), Issue.LOGIN)
            acceptGoogle()
        } catch (_: Exception) { failed() }
    }

    private val picker = page.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val name = key ?: return@registerForActivityResult
        val account = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return@registerForActivityResult
        googleName = account
        page.cloud.accounts.google(name, account).addOnSuccessListener(page) { result ->
            val pending = result.pendingIntent
            when {
                pending != null -> consent.launch(IntentSenderRequest.Builder(pending).build())
                !result.accessToken.isNullOrBlank() -> acceptGoogle()
                else -> failed()
            }
        }.addOnFailureListener(page) { failed() }
    }

    private fun failed() = page.failure(SyncFailure(Issue.LOGIN))

    private fun acceptGoogle() {
        val name = key ?: return
        val account = googleName ?: return
        page.runCloud({ accounts.vault.put(name, JSONObject().put("account", account)) }) { complete() }
    }

    private fun complete() {
        val next = afterLogin
        afterLogin = null
        key = null
        googleName = null
        next?.invoke()
    }

    fun authorize(name: String, renew: Boolean = false, next: () -> Unit) {
        if (!renew && page.cloud.accounts.vault.has(name)) { next(); return }
        afterLogin = next
        key = name
        when (name) {
            Destination.WEBDAV.name, Provider.CALDAV.name -> dav(name)
            Destination.DRIVE.name, Provider.GOOGLE.name -> try {
                picker.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"),
                    null, null, null, null))
            } catch (_: Exception) { failed() }
            else -> microsoft(name)
        }
    }

    private fun field(label: Int, type: Int = InputType.TYPE_CLASS_TEXT) = AppCompatEditText(page).apply {
        setHint(label)
        inputType = type
        isSingleLine = true
        isSaveEnabled = false
        minimumHeight = page.touch
    }

    private fun dav(name: String) = with(page) {
        val files = name == Destination.WEBDAV.name
        val url = field(if (files) R.string.sync_dav_path else R.string.sync_cal_path,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val user = field(R.string.sync_user)
        val password = field(R.string.sync_password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        if (cloud.accounts.vault.has(name)) {
            runCatching { cloud.accounts.vault.get(name) }.getOrNull()?.let {
                url.setText(it.getString("endpoint"))
                user.setText(it.getString("user"))
            }
        }
        val fields = stack().apply {
            padding(22, 8)
            child(label(getString(if (files) R.string.sync_dav_instructions else R.string.sync_cal_instructions), 14, secondary))
            child(url, top = 8)
            child(user)
            child(password)
        }
        AlertDialog.Builder(this).setTitle(if (files) "WebDAV" else "CalDAV")
            .setView(ScrollView(this).apply { addView(fields) })
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.sync_connect) { _, _ ->
                val endpoint = url.text.toString().trim()
                val login = user.text.toString().trim()
                val pass = password.text.toString()
                password.text?.clear()
                runCloud({ accounts.dav(name, endpoint, login, pass) }) { complete() }
            }.show()
        Unit
    }

    private fun microsoft(name: String) = with(page) {
        if (BuildConfig.MICROSOFT_CLIENT_ID.isNotBlank()) {
            signIn(name, BuildConfig.MICROSOFT_CLIENT_ID)
        } else {
            val id = field(R.string.sync_client)
            AlertDialog.Builder(this).setTitle("Microsoft").setMessage(R.string.sync_client_help)
                .setView(stack().apply { padding(22, 0); child(id) }).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.sync_connect) { _, _ -> signIn(name, id.text.toString().trim()) }.show()
        }
        Unit
    }

    private fun signIn(name: String, id: String) = with(page) {
        runCloud({ accounts.deviceCode(name, id) }) { response ->
            val dialog = AlertDialog.Builder(this).setTitle("Microsoft")
                .setMessage(getString(R.string.sync_ms_code, response.getString("user_code")))
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.sync_sign_in, null).show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try { startActivity(Intent(Intent.ACTION_VIEW, "https://microsoft.com/devicelogin".toUri())) }
                catch (_: android.content.ActivityNotFoundException) { toast(R.string.open_error) }
            }
            val job = lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) { cloud.accounts.complete(name, id, response) }
                    dialog.dismiss()
                    complete()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    dialog.dismiss()
                    failed()
                }
            }
            dialog.setOnDismissListener { job.cancel() }
        }
    }
}
