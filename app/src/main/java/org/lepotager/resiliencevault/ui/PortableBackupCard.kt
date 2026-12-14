package org.lepotager.resiliencevault.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lepotager.resiliencevault.export.ExportInterval
import org.lepotager.resiliencevault.export.SourceSelectionGuard
import org.lepotager.resiliencevault.portable.AndroidPortableExportRunner
import org.lepotager.resiliencevault.portable.PortableBackupSettings
import org.lepotager.resiliencevault.portable.PortableAttemptStatus
import org.lepotager.resiliencevault.portable.PortableExportSchedule
import org.lepotager.resiliencevault.portable.PortableRunResult
import org.lepotager.resiliencevault.portable.PortableRetentionReview
import org.lepotager.resiliencevault.settings.VaultSettings
import org.lepotager.resiliencevault.settings.VaultSettingsSnapshot
import java.text.DateFormat
import java.util.Date

@Composable
internal fun IndividualDocumentsCard(settings: VaultSettings, snapshot: VaultSettingsSnapshot?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun replace(uris: Set<Uri>) {
        if (busy) return
        busy = true
        scope.launch {
            val acquired = mutableListOf<Uri>()
            var committed = false
            try {
                SourceSelectionGuard.run(context) { withContext(Dispatchers.IO) {
                    require(uris.size <= 64 && uris.all { it.scheme == "content" })
                    val resolver = context.contentResolver
                    val old = settings.snapshot.first()
                    // These are user-selected read-only documents, never broad storage access.
                    for (uri in uris) {
                        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
                            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            acquired.add(uri)
                        }
                    }
                    settings.setIndividualDocuments(uris)
                    committed = true
                    val fresh = settings.snapshot.first()
                    val shared = listOfNotNull(fresh.signalTreeUri, fresh.genericTreeUri, fresh.simplexExportUri).toSet()
                    for (uri in old.individualDocumentUris - uris - shared - fresh.individualDocumentUris) {
                        // A portable destination may also hold this URI; don't revoke its read grant.
                        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && !it.isWritePermission })
                            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                } }
                message = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = if (committed) "Sélection enregistrée ; un ancien accès reste à révoquer."
                    else "Sélection non confirmée. Réessaie avec des documents lisibles."
            } finally {
                // Never attempt to release a grant still used by a successfully published selection.
                if (!committed) acquired.forEach { uri ->
                    try { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    catch (_: Exception) { /* fail safely; local panic also revokes grants */ }
                }
                busy = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) replace(uris.toSet())
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Fichiers individuels", style = MaterialTheme.typography.titleMedium)
            Text("${snapshot?.individualDocumentUris?.size ?: 0} sélectionné(s), en lecture seule.")
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy && snapshot != null) {
                Text("Choisir les fichiers")
            }
            if (snapshot?.individualDocumentUris?.isNotEmpty() == true) {
                OutlinedButton(onClick = { replace(emptySet()) }, enabled = !busy) {
                    Text("Retirer la sélection (sans supprimer)")
                }
            }
            message?.let { Text(it) }
        }
    }
}

@Composable
internal fun PortableBackupCard(snapshot: VaultSettingsSnapshot?, securityRefreshToken: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runner = remember(context) { AndroidPortableExportRunner.forInstallation(context) }
    val config = remember(context) { PortableBackupSettings(context.applicationContext) }
    val gate = AndroidPortableExportRunner.ready()
    var publicDocument by remember { mutableStateOf<Uri?>(null) }
    var destination by remember { mutableStateOf<Uri?>(null) }
    var expectedFingerprint by remember { mutableStateOf("") }
    var verifiedSigner by remember { mutableStateOf("") }
    var enrollment by remember { mutableStateOf<PortableBackupSettings.Enrollment?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var keepRecent by remember { mutableStateOf("7") }
    var retentionReview by remember { mutableStateOf<PortableRetentionReview?>(null) }
    LaunchedEffect(enrollment?.revision, enrollment?.lastSnapshotId, securityRefreshToken) {
        retentionReview = null
    }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val publicPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { publicDocument = it }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { destination = it }
    val signerPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    runner.writeSignerPublicKey(uri)
                    message = "Clé publique de signature exportée ; conserve-la sur l’appareil de récupération."
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = "Export de la clé de signature non confirmé." }
                finally { busy = false }
            }
        }
    }
    LaunchedEffect(refresh, securityRefreshToken) {
        try {
            config.observe().flowOn(Dispatchers.IO).collect {
                enrollment = it
                loaded = true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            enrollment = null
            loaded = false
            PortableExportSchedule.cancel(context)
            message = "Configuration portable non vérifiée ; planification bloquée."
        }
    }
    LaunchedEffect(loaded, snapshot?.exportInterval, enrollment?.revision, enrollment?.armed, securityRefreshToken) {
        if (loaded && snapshot != null) {
            try {
                val scheduled = runner.reconcileSchedule()
                if (gate && enrollment?.armed == true && snapshot.exportInterval != ExportInterval.MANUAL && !scheduled)
                    message = "Planification non confirmée ; vérifie les réglages."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                PortableExportSchedule.cancel(context)
                message = "Planification non confirmée."
            }
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sauvegarde externe autonome", style = MaterialTheme.typography.titleMedium)
            Text("Le téléphone chiffre avec la clé publique de l’appareil de récupération. " +
                "Il ne possède jamais sa clé privée. Signal : sauvegardes natives existantes ; SimpleX : ZIP manuel ou liaison coopérative si autorisée ; dossiers et fichiers choisis.")
            Text("Choisis un espace de récupération distinct du fournisseur des sources. " +
                "Une lecture de retour du fichier ne garantit pas la réplication du cloud.")
            if (!gate) Text("Fonction prête pour recette mais verrouillée : audit et tests physiques nécessaires.")
            OutlinedButton(onClick = { publicPicker.launch(arrayOf("*/*")) }, enabled = gate && !busy) {
                Text(if (publicDocument == null) "Choisir la clé publique de récupération" else "Clé publique sélectionnée")
            }
            OutlinedTextField(value = expectedFingerprint, onValueChange = { expectedFingerprint = it.take(64).lowercase() },
                label = { Text("Empreinte SHA-256 vérifiée sur le second appareil") }, singleLine = true,
                enabled = gate && !busy, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { folderPicker.launch(null) }, enabled = gate && !busy) {
                Text(if (destination == null) "Choisir le dossier de récupération" else "Dossier sélectionné")
            }
            Button(enabled = gate && !busy && publicDocument != null && destination != null &&
                expectedFingerprint.matches(Regex("[0-9a-f]{64}")), onClick = {
                val pub = publicDocument ?: return@Button
                val dest = destination ?: return@Button
                val fingerprint = expectedFingerprint
                busy = true
                scope.launch {
                    try {
                        runner.enroll(pub, fingerprint, dest)
                        verifiedSigner = ""
                        message = "Configuration enregistrée. Exporte et vérifie la clé de signature sur le second appareil."
                        refresh++
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = "Configuration non confirmée ; aucun export automatique ne doit être considéré actif." }
                    finally { busy = false }
                }
            }) { Text("Configurer") }
            enrollment?.let { current ->
                Text("Empreinte du destinataire : ${current.recipientFingerprint}")
                Text("Empreinte du signataire : ${current.signerFingerprint}")
                Text(current.lastCopyUtcMs?.let { "Dernière copie confirmée par relecture : " +
                    DateFormat.getDateTimeInstance().format(Date(it)) } ?: "Aucune copie externe confirmée.")
                if (current.lastCopyUtcMs != null && current.lastSourceRevision != snapshot?.selectionRevision)
                    Text("La dernière copie concerne une ancienne sélection de sources.", color = MaterialTheme.colorScheme.error)
                current.lastSnapshotId?.let { Text("Identifiant du dernier instantané : $it") }
                current.attempt?.let { attempt ->
                    val status = when (attempt.status) {
                        PortableAttemptStatus.UNCONFIRMED -> "En cours ou interrompue : résultat non confirmé."
                        PortableAttemptStatus.FAILED -> "Échec : les copies précédentes sont conservées."
                        PortableAttemptStatus.CLOCK_UNCERTAIN -> "Bloquée : horloge incohérente."
                        PortableAttemptStatus.NO_SOURCE -> "Bloquée : aucune source sélectionnée."
                        PortableAttemptStatus.COPIED -> "Archive et reçu relus ; restauration non attestée."
                    }
                    Text("Dernière tentative : $status")
                    attempt.startedUtcMs?.let { Text(DateFormat.getDateTimeInstance().format(Date(it))) }
                    if (attempt.sourceRevision != snapshot?.selectionRevision)
                        Text("Cette tentative concernait une ancienne sélection.")
                }
                OutlinedButton(onClick = { signerPicker.launch("rv-exporter-public.der") }, enabled = gate && !busy) {
                    Text("Exporter la clé publique de signature")
                }
                if (!current.armed) {
                    OutlinedTextField(value = verifiedSigner, onValueChange = { verifiedSigner = it.take(64).lowercase() },
                        label = { Text("Empreinte de signature vérifiée hors de ce téléphone") }, singleLine = true,
                        enabled = gate && !busy, modifier = Modifier.fillMaxWidth())
                    Button(enabled = gate && !busy && verifiedSigner == current.signerFingerprint, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                runner.confirmEnrollment(verifiedSigner)
                                message = "Export autonome autorisé. Effectue une restauration de test avant de compter sur cette sauvegarde."
                                refresh++
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { message = "Activation non confirmée." }
                            finally { busy = false }
                        }
                    }) { Text("Activer après vérification de la clé de signature") }
                }
                Button(onClick = {
                    busy = true
                    scope.launch {
                        try {
                            message = when (runner.runIfDue(manual = true)) {
                                PortableRunResult.COPIED -> "Copie chiffrée et reçu relus ; restauration à vérifier."
                                PortableRunResult.NOT_DUE -> "Aucune copie nécessaire."
                                PortableRunResult.BLOCKED -> "Export bloqué."
                            }
                            refresh++
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "Export non confirmé ; les sauvegardes précédentes restent intactes." }
                        finally { busy = false }
                    }
                }, enabled = gate && !busy && current.armed) { Text("Sauvegarder maintenant") }
                Text("Rétention des copies externes (aperçu)", style = MaterialTheme.typography.titleSmall)
                Text("Aucune suppression automatique. L’analyse porte sur les reçus signés et les noms des archives ; elle ne vérifie pas la restauration.")
                OutlinedTextField(value = keepRecent, onValueChange = {
                    keepRecent = it.filter(Char::isDigit).take(3)
                    retentionReview = null
                }, label = { Text("Nombre minimum de copies récentes à conserver (2–100)") },
                    enabled = gate && !busy && current.armed, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = gate && !busy && current.armed &&
                    keepRecent.toIntOrNull()?.let { it in 2..100 } == true, onClick = {
                    val keep = keepRecent.toIntOrNull() ?: return@OutlinedButton
                    busy = true
                    retentionReview = null
                    scope.launch {
                        try { retentionReview = runner.reviewRetention(keep) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "Inventaire incomplet ou inaccessible ; aucun tri proposé." }
                        finally { busy = false }
                    }
                }) { Text("Analyser sans supprimer") }
                retentionReview?.let { review ->
                    Text("${review.signedPairs} paire(s) avec reçu signé ; ${review.unresolvedPairs} paire(s) non résolue(s).")
                    Text("Volume déclaré par les reçus : ${review.declaredCiphertextBytes / (1024 * 1024)} Mio.")
                    Text(review.olderCandidates?.let {
                        "$it ancienne(s) copie(s) à examiner après un test de récupération. Aucune donnée supprimée."
                    } ?: "Inventaire incertain : aucune ancienne copie proposée.")
                }
            }
            message?.let { Text(it) }
        }
    }
}
