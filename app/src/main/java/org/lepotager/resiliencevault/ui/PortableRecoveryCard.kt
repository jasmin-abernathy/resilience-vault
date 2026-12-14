package org.lepotager.resiliencevault.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import kotlinx.coroutines.launch
import org.lepotager.resiliencevault.portable.AndroidPortableExportRunner
import org.lepotager.resiliencevault.portable.AndroidPortableRecoveryDevice

@Composable
internal fun PortableRecoveryCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val device = remember(context) { AndroidPortableRecoveryDevice.forInstallation(context) }
    val gate = AndroidPortableExportRunner.ready()
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var publicOut by remember { mutableStateOf<Uri?>(null) }
    var privateOut by remember { mutableStateOf<Uri?>(null) }
    var privateIn by remember { mutableStateOf<Uri?>(null) }
    var signerIn by remember { mutableStateOf<Uri?>(null) }
    var receiptIn by remember { mutableStateOf<Uri?>(null) }
    var archiveIn by remember { mutableStateOf<Uri?>(null) }
    var destination by remember { mutableStateOf<Uri?>(null) }
    var recipientFingerprint by remember { mutableStateOf("") }
    var signerFingerprint by remember { mutableStateOf("") }
    var snapshotId by remember { mutableStateOf("") }
    val publicOutPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { publicOut = it }
    val privateOutPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { privateOut = it }
    val privateInPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { privateIn = it }
    val signerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { signerIn = it }
    val archivePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { archiveIn = it }
    val receiptPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { receiptIn = it }
    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { destination = it }
    val enabled = gate && !busy
    val validId = Regex("[0-9a-f]{64}")

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Appareil de récupération", style = MaterialTheme.typography.titleMedium)
            Text("À utiliser exclusivement sur un autre appareil de confiance. L’installation ne pourra plus " +
                "devenir un exportateur après avoir adopté ce rôle.")
            OutlinedButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Replier" else "Préparer / restaurer")
            }
            if (expanded) {
                if (!gate) Text("Recette verrouillée : audit, restauration physique et tests des fournisseurs requis.")
                Text("Créer un kit indépendant", style = MaterialTheme.typography.titleMedium)
                Text("Le fichier de clé privée est un secret de récupération. Stocke-le dans un espace protégé, " +
                    "hors du téléphone exportateur et séparé des archives. Ne l’envoie jamais avec la clé publique.")
                OutlinedButton(onClick = { privateOutPicker.launch("rv-recovery-PRIVATE.key") }, enabled = enabled) {
                    Text(if (privateOut == null) "Choisir où conserver la clé privée" else "Destination privée choisie")
                }
                OutlinedButton(onClick = { publicOutPicker.launch("rv-recovery-public.key") }, enabled = enabled) {
                    Text(if (publicOut == null) "Choisir où exporter la clé publique" else "Destination publique choisie")
                }
                Button(enabled = enabled && privateOut != null && publicOut != null && privateOut != publicOut,
                    onClick = {
                        val pub = publicOut ?: return@Button
                        val priv = privateOut ?: return@Button
                        busy = true
                        scope.launch {
                            try {
                                recipientFingerprint = device.generate(pub, priv)
                                message = "Kit écrit et relu. Transmets seulement la clé publique et vérifie son empreinte."
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { message = "Kit non confirmé ; ne l’utilise pas." }
                            finally { busy = false }
                        }
                    }) { Text("Générer le kit sur cet appareil") }

                Text("Restaurer un instantané", style = MaterialTheme.typography.titleMedium)
                Text("Vérifie les empreintes indépendamment et choisis l’archive et son reçu correspondant. " +
                    "Le dossier de sortie contiendra des fichiers en clair ; Signal les réimporte séparément.")
                OutlinedButton(onClick = { privateInPicker.launch(arrayOf("*/*")) }, enabled = enabled) {
                    Text(if (privateIn == null) "Clé privée de récupération" else "Clé privée sélectionnée")
                }
                OutlinedButton(onClick = { signerPicker.launch(arrayOf("*/*")) }, enabled = enabled) {
                    Text(if (signerIn == null) "Clé publique de signature de l’exportateur" else "Clé de signature sélectionnée")
                }
                OutlinedButton(onClick = { archivePicker.launch(arrayOf("*/*")) }, enabled = enabled) {
                    Text(if (archiveIn == null) "Archive (.rvp)" else "Archive sélectionnée")
                }
                OutlinedButton(onClick = { receiptPicker.launch(arrayOf("*/*")) }, enabled = enabled) {
                    Text(if (receiptIn == null) "Reçu signé (.rvr)" else "Reçu sélectionné")
                }
                OutlinedTextField(recipientFingerprint, { recipientFingerprint = it.take(64).lowercase() },
                    label = { Text("Empreinte du destinataire") }, enabled = enabled, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(signerFingerprint, { signerFingerprint = it.take(64).lowercase() },
                    label = { Text("Empreinte du signataire vérifiée") }, enabled = enabled, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(snapshotId, { snapshotId = it.take(64).lowercase() },
                    label = { Text("Identifiant de l’instantané à restaurer") }, enabled = enabled, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { destinationPicker.launch(null) }, enabled = enabled) {
                    Text(if (destination == null) "Choisir le dossier de sortie" else "Dossier de sortie choisi")
                }
                Button(enabled = enabled && listOf(privateIn, signerIn, archiveIn, receiptIn, destination).all { it != null } &&
                    validId.matches(recipientFingerprint) && validId.matches(signerFingerprint) && validId.matches(snapshotId),
                    onClick = {
                        val priv = privateIn ?: return@Button
                        val signer = signerIn ?: return@Button
                        val archive = archiveIn ?: return@Button
                        val receipt = receiptIn ?: return@Button
                        val output = destination ?: return@Button
                        val recipient = recipientFingerprint
                        val fingerprint = signerFingerprint
                        val id = snapshotId
                        busy = true
                        scope.launch {
                            try {
                                device.restore(priv, signer, receipt, archive, recipient, fingerprint, id, output)
                                message = "Fichiers restaurés et relus dans le dossier choisi."
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { message = "Restauration non confirmée. Ne pas utiliser un dossier .pending." }
                            finally { busy = false }
                        }
                    }) { Text("Vérifier et restaurer") }
                message?.let { Text(it) }
            }
        }
    }
}
