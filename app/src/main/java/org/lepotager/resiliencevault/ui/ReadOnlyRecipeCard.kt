package org.lepotager.resiliencevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.export.ReadOnlyRecipePlan
import org.lepotager.resiliencevault.export.SafExportSources
import org.lepotager.resiliencevault.settings.VaultSettings
import org.lepotager.resiliencevault.settings.VaultSettingsSnapshot

/** Debug-only simulation. All sensitive production paths remain locked. */
@Composable
internal fun ReadOnlyRecipeCard(settings: VaultSettings, snapshot: VaultSettingsSnapshot?) {
    if (!BuildConfig.DEBUG || BuildConfig.PRODUCTION_CRYPTO_READY ||
        BuildConfig.PORTABLE_BACKGROUND_READY || BuildConfig.SIMPLEX_COOPERATIVE_ERASE_READY ||
        BuildConfig.TELEGRAM_NATIVE_READY || BuildConfig.SMS_REMOTE_PANIC_READY ||
        BuildConfig.SIMPLEX_BRIDGE_READY) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember(snapshot?.selectionRevision) { mutableStateOf<ReadOnlyRecipePlan.Summary?>(null) }
    var busy by remember { mutableStateOf(false) }
    var folder by remember(snapshot?.selectionRevision) { mutableStateOf(false) }
    var files by remember(snapshot?.selectionRevision) { mutableStateOf(false) }
    var message by remember(snapshot?.selectionRevision) { mutableStateOf<String?>(null) }
    val hasSources = snapshot?.let { it.genericTreeUri != null || it.signalTreeUri != null ||
        it.individualDocumentUris.isNotEmpty() || (it.simplexPortableEnabled && it.simplexExportUri != null) } == true

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("Recette — simulation uniquement", style = MaterialTheme.typography.titleMedium)
            Text("Les sources sont accessibles en lecture seule. Le dossier entier et ses sous-dossiers sont inclus. Aucun octet de contenu n’est lu par cet aperçu, aucun fichier n’est transféré ou supprimé.")
            fun review(simulateDeletion: Boolean) {
                if (busy) return
                busy = true
                message = null
                report = null
                val includeFolder = folder
                val includeFiles = files
                scope.launch {
                    try {
                        val next = withContext(Dispatchers.IO) {
                            val current = settings.snapshot.first()
                            val result = ReadOnlyRecipePlan.review(
                                SafExportSources(context.contentResolver).entries(current,
                                    includeSimplex = current.simplexPortableEnabled && !current.simplexDirectEnabled)
                            )
                            check(settings.snapshot.first().selectionRevision == current.selectionRevision)
                            result
                        }
                        report = next
                        message = if (simulateDeletion) {
                            val count = (if (includeFolder) next.genericFiles else 0) +
                                (if (includeFiles) next.individualFiles else 0)
                            "Simulation terminée : $count entrée(s) dans le périmètre demandé (doublons possibles). Zéro fichier et zéro message supprimé."
                        } else "Inventaire simulé terminé. Aucune sauvegarde créée ni confirmée."
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        message = "Inventaire non confirmé : accès, sélection ou limite de recette. Aucun fichier modifié."
                    } finally { busy = false }
                }
            }
            OutlinedButton(onClick = { review(false) }, enabled = hasSources && !busy) {
                Text("Prévisualiser les sources à sauvegarder")
            }
            report?.let {
                Text("Entrées : ${it.entries} · dossier : ${it.genericFiles} · fichiers individuels : ${it.individualFiles}")
                Text("Volume connu : ${it.knownBytes} octets ; tailles inconnues : ${it.unknownSizes}.")
            }
            Text("Périmètre de suppression simulée", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth()) {
                Checkbox(checked = folder, onCheckedChange = { folder = it; message = null },
                    enabled = snapshot?.genericTreeUri != null && !busy)
                Text("Dossier générique entier, sous-dossiers inclus")
            }
            Row(Modifier.fillMaxWidth()) {
                Checkbox(checked = files, onCheckedChange = { files = it; message = null },
                    enabled = snapshot?.individualDocumentUris?.isNotEmpty() == true && !busy)
                Text("Fichiers individuels sélectionnés")
            }
            Button(onClick = { review(true) },
                enabled = !busy && ((folder && snapshot?.genericTreeUri != null) ||
                    (files && snapshot?.individualDocumentUris?.isNotEmpty() == true))) {
                Text("Simuler la suppression locale")
            }
            message?.let { Text(it) }
            Text("Les archives externes, Signal, SimpleX et Telegram ne font l’objet d’aucun effacement dans cette recette.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
