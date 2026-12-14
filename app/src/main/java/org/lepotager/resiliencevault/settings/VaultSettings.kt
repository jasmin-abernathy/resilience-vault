package org.lepotager.resiliencevault.settings

import android.content.Context
import android.net.Uri
import org.lepotager.resiliencevault.export.ExportInterval
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vaultDataStore by preferencesDataStore(name = "vault_settings")

data class VaultSettingsSnapshot(
    val signalTreeUri: Uri? = null,
    val simplexExportUri: Uri? = null,
    val genericTreeUri: Uri? = null,
    val telegramEnabled: Boolean = false,
    val exportInterval: ExportInterval = ExportInterval.MANUAL,
    val localExportCommitUtcMs: Long? = null,
    val selectionRevision: Long = 0,
    val individualDocumentUris: Set<Uri> = emptySet(),
    val simplexPortableEnabled: Boolean = false,
    val simplexSelectedUtcMs: Long? = null,
    val simplexDirectEnabled: Boolean = false,
    val simplexEmergencyEraseEnabled: Boolean = false
)

class VaultSettings(private val context: Context) {
    private object Keys {
        val signalTree = stringPreferencesKey("signal_tree_uri")
        val simplexExport = stringPreferencesKey("simplex_export_uri")
        val simplexPortableEnabled = booleanPreferencesKey("simplex_portable_enabled")
        val simplexSelectedUtcMs = longPreferencesKey("simplex_selected_utc_ms")
        val simplexDirectEnabled = booleanPreferencesKey("simplex_direct_enabled")
        val simplexEmergencyEraseEnabled = booleanPreferencesKey("simplex_emergency_erase_enabled")
        val genericTree = stringPreferencesKey("generic_tree_uri")
        val telegramEnabled = booleanPreferencesKey("telegram_enabled")
        val exportInterval = stringPreferencesKey("export_interval")
        val lastLocalCommit = longPreferencesKey("export_last_local_commit_utc_ms")
        val selectionRevision = longPreferencesKey("export_selection_revision")
        val individualDocuments = stringSetPreferencesKey("individual_documents")
    }

    val snapshot: Flow<VaultSettingsSnapshot> = context.vaultDataStore.data.map { prefs ->
        VaultSettingsSnapshot(
            signalTreeUri = prefs.uriOrNull(Keys.signalTree),
            simplexExportUri = prefs.uriOrNull(Keys.simplexExport),
            genericTreeUri = prefs.uriOrNull(Keys.genericTree),
            telegramEnabled = prefs[Keys.telegramEnabled] ?: false,
            exportInterval = ExportInterval.parse(prefs[Keys.exportInterval]),
            localExportCommitUtcMs = prefs[Keys.lastLocalCommit],
            selectionRevision = prefs[Keys.selectionRevision] ?: 0L,
            individualDocumentUris = (prefs[Keys.individualDocuments] ?: emptySet()).map(Uri::parse).toSet(),
            simplexPortableEnabled = prefs[Keys.simplexPortableEnabled] == true,
            simplexSelectedUtcMs = prefs[Keys.simplexSelectedUtcMs],
            simplexDirectEnabled = prefs[Keys.simplexDirectEnabled] == true,
            simplexEmergencyEraseEnabled = prefs[Keys.simplexEmergencyEraseEnabled] == true
        )
    }

    suspend fun setSimplexExportUri(uri: Uri?) = context.vaultDataStore.edit {
        require(uri == null || uri.scheme == "content")
        // Re-selecting the same URI may mean SimpleX replaced its contents.
        it.putOrRemove(Keys.simplexExport, uri)
        if (uri == null) {
            it.remove(Keys.simplexPortableEnabled)
            it.remove(Keys.simplexSelectedUtcMs)
        } else {
            it[Keys.simplexSelectedUtcMs] = System.currentTimeMillis()
        }
        invalidateLocalCommit(it)
    }

    suspend fun setSimplexPortableEnabled(enabled: Boolean) = context.vaultDataStore.edit {
        require(!enabled || it.uriOrNull(Keys.simplexExport) != null)
        if ((it[Keys.simplexPortableEnabled] == true) != enabled) {
            it[Keys.simplexPortableEnabled] = enabled
            invalidateLocalCommit(it)
        }
    }

    suspend fun setSimplexDirectEnabled(enabled: Boolean) = context.vaultDataStore.edit {
        if ((it[Keys.simplexDirectEnabled] == true) != enabled) {
            it[Keys.simplexDirectEnabled] = enabled
            invalidateLocalCommit(it)
        }
    }

    suspend fun setSimplexEmergencyEraseEnabled(enabled: Boolean) = context.vaultDataStore.edit {
        it[Keys.simplexEmergencyEraseEnabled] = enabled
    }

    suspend fun setSignalTree(uri: Uri?) = context.vaultDataStore.edit {
        if (it.uriOrNull(Keys.signalTree) != uri) {
            it.putOrRemove(Keys.signalTree, uri)
            invalidateLocalCommit(it)
        }
    }

    suspend fun setGenericTree(uri: Uri?) = context.vaultDataStore.edit {
        if (it.uriOrNull(Keys.genericTree) != uri) {
            it.putOrRemove(Keys.genericTree, uri)
            invalidateLocalCommit(it)
        }
    }

    suspend fun setIndividualDocuments(uris: Set<Uri>) = context.vaultDataStore.edit {
        require(uris.size <= 64 && uris.all { uri -> uri.scheme == "content" })
        val encoded = uris.map(Uri::toString).toSet()
        if ((it[Keys.individualDocuments] ?: emptySet()) != encoded) {
            it[Keys.individualDocuments] = encoded
            invalidateLocalCommit(it)
        }
    }

    internal suspend fun forgetExportSelections() = context.vaultDataStore.edit {
        it.remove(Keys.signalTree)
        it.remove(Keys.simplexExport)
        it.remove(Keys.simplexPortableEnabled)
        it.remove(Keys.simplexSelectedUtcMs)
        it.remove(Keys.simplexDirectEnabled)
        it.remove(Keys.simplexEmergencyEraseEnabled)
        it.remove(Keys.genericTree)
        it.remove(Keys.individualDocuments)
        it.remove(Keys.exportInterval)
        it.remove(Keys.telegramEnabled)
        invalidateLocalCommit(it)
    }

    // Commit time is local only, never evidence of distant backup or recovery.
    internal suspend fun recordLocalCommit(expectedSelectionRevision: Long, utcMs: Long) {
        require(utcMs > 0)
        context.vaultDataStore.edit {
            check((it[Keys.selectionRevision] ?: 0L) == expectedSelectionRevision) {
                "Selection changed during export"
            }
            it[Keys.lastLocalCommit] = utcMs
        }
    }

    private fun invalidateLocalCommit(prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs.remove(Keys.lastLocalCommit)
        prefs[Keys.selectionRevision] = Math.addExact(prefs[Keys.selectionRevision] ?: 0L, 1L)
    }

    suspend fun setExportInterval(interval: ExportInterval) = context.vaultDataStore.edit {
        it[Keys.exportInterval] = interval.name
    }

    suspend fun setTelegramEnabled(enabled: Boolean) = context.vaultDataStore.edit {
        it[Keys.telegramEnabled] = enabled
    }
}

private fun Preferences.uriOrNull(key: Preferences.Key<String>): Uri? =
    this[key]?.let(Uri::parse)

private fun androidx.datastore.preferences.core.MutablePreferences.putOrRemove(
    key: Preferences.Key<String>,
    uri: Uri?
) {
    if (uri == null) remove(key) else this[key] = uri.toString()
}
