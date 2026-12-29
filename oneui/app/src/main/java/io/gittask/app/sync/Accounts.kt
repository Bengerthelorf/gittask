package io.gittask.app.sync

import android.accounts.Account
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.delay
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-only credentials, one per connector. Never part of CatalogJson, backup
 * envelopes, intents, logs or UI saved state. */
internal class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("cloud_accounts", Context.MODE_PRIVATE)
    private val key by lazy {
        val alias = "gittask.sync.v1"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun has(name: String) = prefs.contains(name)
    fun forget(name: String) { check(prefs.edit().remove(name).commit()) }

    fun put(name: String, data: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(name.toByteArray())
        val bytes = cipher.iv + cipher.doFinal(data.toString().toByteArray())
        check(prefs.edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    fun get(name: String): JSONObject {
        try {
            val bytes = Base64.decode(prefs.getString(name, null) ?: throw SyncFailure(Issue.LOGIN), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(name.toByteArray())
            return JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
        } catch (_: Exception) {
            throw SyncFailure(Issue.LOGIN)
        }
    }
}

internal class Accounts(private val context: Context) {
    val vault = Vault(context)
    private val ms = Transport("https://login.microsoftonline.com/common/oauth2/v2.0/".toHttpUrl())

    fun dav(name: String, url: String, user: String, password: String) {
        val data = JSONObject().put("endpoint", endpoint(url).toString()).put("user", user).put("password", password)
        ensure(user.isNotBlank() && ':' !in user && password.isNotEmpty(), Issue.LOGIN)
        if (vault.has(name)) {
            val old = vault.get(name)
            ensure(old.getString("endpoint") == data.getString("endpoint") &&
                old.getString("user") == user, Issue.CONFLICT)
        }
        if (name == Destination.WEBDAV.name) WebDav(davNet(data)).versions() else CalDav(davNet(data)).lists()
        vault.put(name, data)
    }
    private fun davNet(o: JSONObject) = Transport(endpoint(o.getString("endpoint")),
        Credentials.basic(o.getString("user"), o.getString("password"), Charsets.UTF_8))

    fun google(name: String, account: String) = Identity.getAuthorizationClient(context)
        .authorize(AuthorizationRequest.builder().setAccount(Account(account, "com.google"))
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/" +
                if (name == Destination.DRIVE.name) "drive.appdata" else "tasks"))).build())

    private fun googleToken(name: String): String {
        val account = vault.get(name).getString("account")
        try {
            return Tasks.await(google(name, account), 40, TimeUnit.SECONDS).accessToken ?: throw SyncFailure(Issue.LOGIN)
        } catch (_: Exception) {
            throw SyncFailure(Issue.LOGIN)
        }
    }

    private fun scope(name: String) = "offline_access https://graph.microsoft.com/" +
        if (name == Destination.ONEDRIVE.name) "Files.ReadWrite.AppFolder" else "Tasks.ReadWrite"

    fun deviceCode(name: String, client: String): JSONObject {
        ensure(client.matches(Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")), Issue.LOGIN)
        val body = FormBody.Builder().add("client_id", client).add("scope", scope(name)).build()
        val response = ms.call(ms.root.path("devicecode"), "POST", body, accept = setOf(400))
        ensure(response.status == 200, Issue.LOGIN)
        return response.json
    }

    suspend fun complete(name: String, client: String, code: JSONObject) {
        val body = FormBody.Builder().add("client_id", client)
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .add("device_code", code.getString("device_code")).build()
        var seconds = code.optInt("interval", 5).coerceIn(2, 30)
        val start = android.os.SystemClock.elapsedRealtime()
        val duration = code.getInt("expires_in").coerceIn(1, 1800) * 1000L
        while (android.os.SystemClock.elapsedRealtime() - start < duration) {
            delay(seconds * 1000L)
            val data = ms.call(ms.root.path("token"), "POST", body, accept = setOf(400)).json
            when (data.optString("error")) {
                "authorization_pending" -> continue
                "slow_down" -> { seconds += 5; continue }
                "" -> {
                    vault.put(name, JSONObject().put("client", client).put("refresh", data.getString("refresh_token")))
                    return
                }
                else -> throw SyncFailure(Issue.LOGIN)
            }
        }
        throw SyncFailure(Issue.LOGIN)
    }

    private fun microsoftToken(name: String): String {
        val login = vault.get(name)
        val form = FormBody.Builder().add("client_id", login.getString("client"))
            .add("grant_type", "refresh_token").add("refresh_token", login.getString("refresh")).build()
        val response = ms.call(ms.root.path("token"), "POST", form, accept = setOf(400))
        ensure(response.status == 200, Issue.LOGIN)
        val data = response.json
        if (data.has("refresh_token")) vault.put(name, login.put("refresh", data.getString("refresh_token")))
        return data.getString("access_token")
    }

    fun history(d: Destination): HistoryStore = when (d) {
        Destination.WEBDAV -> WebDav(davNet(vault.get(d.name)))
        Destination.DRIVE -> DriveStore(Transport(GOOGLE_FILES.toHttpUrl(), "Bearer " + googleToken(d.name)))
        Destination.ONEDRIVE -> OneDriveStore(Transport(MS_GRAPH.toHttpUrl(), "Bearer " + microsoftToken(d.name)))
    }
    fun tasks(p: Provider): TaskService = when (p) {
        Provider.CALDAV -> CalDav(davNet(vault.get(p.name)))
        Provider.GOOGLE -> CloudTasks(Transport(GOOGLE_TASKS.toHttpUrl(), "Bearer " + googleToken(p.name)), p)
        Provider.MICROSOFT -> CloudTasks(Transport(MS_GRAPH.toHttpUrl(), "Bearer " + microsoftToken(p.name)), p)
    }
}
