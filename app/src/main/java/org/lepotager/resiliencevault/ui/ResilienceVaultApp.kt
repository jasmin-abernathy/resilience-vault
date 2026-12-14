package org.lepotager.resiliencevault.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.lepotager.resiliencevault.export.SourceSelectionGuard
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.connectors.ConnectorStatus
import org.lepotager.resiliencevault.export.ExportInterval
import org.lepotager.resiliencevault.export.ExportSchedule
import org.lepotager.resiliencevault.export.ExportDueStatus
import org.lepotager.resiliencevault.panic.AndroidLocalPanicAction
import org.lepotager.resiliencevault.panic.LocalPanicStatus
import org.lepotager.resiliencevault.connectors.simplex.SimplexExportConnector
import org.lepotager.resiliencevault.connectors.simplex.SimplexCooperativeClient
import org.lepotager.resiliencevault.connectors.simplex.SimplexEraseDispatch
import org.lepotager.resiliencevault.connectors.simplex.readEraseDispatch
import kotlinx.coroutines.flow.first
import org.lepotager.resiliencevault.crypto.AndroidFirstInstallSecurityCeremony
import org.lepotager.resiliencevault.crypto.AndroidInstallationSecurityMutationCoordinator
import org.lepotager.resiliencevault.crypto.FirstInstallSecurityStatus
import org.lepotager.resiliencevault.crypto.InstallationStartupStatus
import org.lepotager.resiliencevault.panic.AndroidPanicClock
import org.lepotager.resiliencevault.panic.AtomicFilePanicStateStore
import org.lepotager.resiliencevault.panic.PanicAdmissionService
import org.lepotager.resiliencevault.panic.PanicPhase
import org.lepotager.resiliencevault.panic.PanicStoreReadResult
import org.lepotager.resiliencevault.panic.PanicTransactionResult
import org.lepotager.resiliencevault.panic.PhoneNumberInvalidReason
import org.lepotager.resiliencevault.panic.PhoneNumberNormalization
import org.lepotager.resiliencevault.panic.PlatformPhoneNumberNormalizer
import org.lepotager.resiliencevault.panic.RemotePanicPolicy
import org.lepotager.resiliencevault.panic.RemotePanicWindow
import org.lepotager.resiliencevault.settings.VaultSettings
import org.lepotager.resiliencevault.storage.PersistedDocumentAccess
import org.lepotager.resiliencevault.storage.PersistedTreeAccess

@Composable
fun ResilienceVaultApp(settings: VaultSettings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by settings.snapshot.collectAsState(initial = null)
    var securityRefreshToken by remember { mutableStateOf(0) }

    var sourceSelectionError by remember { mutableStateOf<String?>(null) }
    val signalPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    SourceSelectionGuard.run(context) {
                        PersistedTreeAccess.persistReadAccess(context.contentResolver, uri)
                        settings.setSignalTree(uri)
                    }
                    sourceSelectionError = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { sourceSelectionError = "Sélection Signal non confirmée." }
            }
        }
    }
    val genericPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    SourceSelectionGuard.run(context) {
                        PersistedTreeAccess.persistReadAccess(context.contentResolver, uri)
                        settings.setGenericTree(uri)
                    }
                    sourceSelectionError = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { sourceSelectionError = "Sélection du dossier non confirmée." }
            }
        }
    }

    val simplexConnector = remember(context, settings) {
        SimplexExportConnector(context.applicationContext, settings)
    }
    var simplexStatus by remember { mutableStateOf<ConnectorStatus?>(null) }
    var simplexSelectionError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(snapshot?.simplexExportUri, snapshot?.simplexSelectedUtcMs) {
        simplexStatus = simplexConnector.status()
    }
    val simplexPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    SourceSelectionGuard.run(context) {
                    PersistedDocumentAccess.persistReadAccess(context.contentResolver, uri)
                    val old = snapshot?.simplexExportUri
                    settings.setSimplexExportUri(uri)
                    simplexSelectionError = null
                    if (old != null && old != uri && old !in (snapshot?.individualDocumentUris ?: emptySet()) &&
                        old != snapshot?.signalTreeUri && old != snapshot?.genericTreeUri) {
                        try {
                            PersistedDocumentAccess.releaseReadAccess(context.contentResolver, old)
                        } catch (_: SecurityException) {
                            // The previous grant may already have been revoked.
                        }
                    }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    simplexSelectionError = "Accès refusé : sélectionner à nouveau l’archive."
                }
            }
        }
    }

    MaterialTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(if (BuildConfig.DEBUG) "Resilience Vault — Recette" else "Resilience Vault", style = MaterialTheme.typography.headlineMedium)
            Text(if (BuildConfig.DEBUG) "Version de test : aucune suppression réelle de documents ou messages. Sélection en lecture seule."
                else "Coffre local-first. Chiffrement distant et panic verrouillés jusqu’à validation.")

            LocalPanicCard { securityRefreshToken += 1 }
            ExportPlanCard(snapshot?.exportInterval, snapshot?.localExportCommitUtcMs, onInterval = { interval ->
                scope.launch {
                    try { SourceSelectionGuard.run(context) { settings.setExportInterval(interval) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { sourceSelectionError = "Planification non confirmée." }
                }
            })


            SourceCard(
                "Signal",
                if (snapshot?.signalTreeUri != null) "Dossier de sauvegarde sélectionné."
                else "Sélectionne le dossier de sauvegarde locale Signal."
            ) { signalPicker.launch(snapshot?.signalTreeUri) }

            SourceCard(
                "Dossier générique entier",
                if (snapshot?.genericTreeUri != null) "Dossier sélectionné, sous-dossiers inclus (lecture seule)."
                else "Choisis un dossier complet à sauvegarder, sous-dossiers inclus."
            ) { genericPicker.launch(snapshot?.genericTreeUri) }

            sourceSelectionError?.let { Text(it) }
            IndividualDocumentsCard(settings, snapshot)
            ReadOnlyRecipeCard(settings, snapshot)
            PortableBackupCard(snapshot, securityRefreshToken)
            PortableRecoveryCard()



            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("SimpleX Chat", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Dans SimpleX : Réglages > Phrase secrète et export de la base. " +
                            "Arrête le chat, définis et conserve ta phrase secrète, puis exporte le ZIP."
                    )
                    Text(simplexStatus?.detail ?: "Vérification du fichier sélectionné…")
                    Text(
                        "Le coffre peut inclure le ZIP sélectionné ou demander un instantané au fork. " +
                            "Il ne lit pas directement la base SimpleX.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text("Une nouvelle archive peut être demandée au fork pendant les exports programmés, " +
                        "lorsque le chat a été explicitement arrêté. Aucun ancien ZIP utilisé en secours.")
                    OutlinedButton(onClick = {
                        try { SimplexCooperativeClient(context).openSettings(); simplexSelectionError = null }
                        catch (_: Exception) { simplexSelectionError = "Fork compatible et même signature requis." }
                    }, enabled = SimplexCooperativeClient.exportReady()) { Text("Autoriser dans SimpleX") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Demander un nouvel export au fork", Modifier.weight(1f))
                        Switch(checked = snapshot?.simplexDirectEnabled == true, enabled = SimplexCooperativeClient.exportReady(),
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    try { SourceSelectionGuard.run(context) { settings.setSimplexDirectEnabled(enabled) } }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { simplexSelectionError = "Réglage non confirmé." }
                                }
                            })
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Inclure la réinitialisation d’urgence de SimpleX", Modifier.weight(1f))
                        Switch(checked = snapshot?.simplexEmergencyEraseEnabled == true,
                            enabled = SimplexCooperativeClient.eraseReady(), onCheckedChange = { enabled ->
                                scope.launch {
                                    try { SourceSelectionGuard.run(context) { settings.setSimplexEmergencyEraseEnabled(enabled) } }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { simplexSelectionError = "Autorisation non confirmée." }
                                }
                            })
                    }
                    Text("Réinitialisation complète du fork : messages, médias, identité et préférences locaux. " +
                        "Doit être armée séparément dans SimpleX (10 min). Les derniers messages non sauvegardés peuvent être perdus.")
                    OutlinedButton(onClick = { simplexPicker.launch(arrayOf("*/*")) }) {
                        Text("Choisir un export SimpleX (.zip)")
                    }
                    if (snapshot?.simplexExportUri != null) {
                        snapshot?.simplexSelectedUtcMs?.let { Text("Sélection du ZIP : " +
                            DateFormat.getDateTimeInstance().format(Date(it)) + " (pas la date des derniers messages).") }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Inclure ce ZIP dans les exports réguliers", Modifier.weight(1f))
                            Switch(checked = snapshot?.simplexPortableEnabled == true, onCheckedChange = { enabled ->
                                scope.launch {
                                    try {
                                        SourceSelectionGuard.run(context) { settings.setSimplexPortableEnabled(enabled) }
                                        simplexSelectionError = null
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { simplexSelectionError = "Inclusion non confirmée." }
                                }
                            }, enabled = simplexStatus?.health == org.lepotager.resiliencevault.connectors.ConnectorHealth.READY ||
                                snapshot?.simplexPortableEnabled == true)
                        }
                        Text("Refais l’export depuis SimpleX pour sauvegarder les nouveaux messages, puis sélectionne le nouveau ZIP.")
                        OutlinedButton(onClick = {
                            scope.launch {
                                try {
                                SourceSelectionGuard.run(context) {
                                val old = snapshot?.simplexExportUri
                                settings.setSimplexExportUri(null)
                                if (old != null && old !in (snapshot?.individualDocumentUris ?: emptySet()) &&
                                    old != snapshot?.signalTreeUri && old != snapshot?.genericTreeUri) {
                                    try {
                                        PersistedDocumentAccess.releaseReadAccess(context.contentResolver, old)
                                    } catch (_: SecurityException) {
                                        // The grant has already been revoked.
                                    }
                                }
                                }
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { simplexSelectionError = "Retrait non confirmé." }
                            }
                        }) { Text("Oublier l’export sélectionné (sans effacer le fichier)") }
                    }
                    simplexSelectionError?.let { Text(it) }
                    Text(
                        "En attendant une intégration coopérative, la suppression de la base " +
                            "et des médias se fait dans les réglages de SimpleX.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!BuildConfig.DEBUG) OutlinedButton(onClick = {
                        val appDetails = android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:chat.simplex.app")
                        )
                        try {
                            context.startActivity(appDetails)
                            simplexSelectionError = null
                        } catch (_: android.content.ActivityNotFoundException) {
                            simplexSelectionError = "Paramètres Android de SimpleX indisponibles."
                        }
                    }) {
                        Text("Gérer les données / désinstaller SimpleX dans Android")
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Telegram", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (!BuildConfig.TELEGRAM_CONFIGURED)
                            "Port TDLib prêt ; api_id/api_hash non configurés."
                        else "Identifiants présents ; TDLib/JNI reste à intégrer."
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Activer Telegram")
                        Switch(
                            checked = snapshot?.telegramEnabled ?: false,
                            onCheckedChange = { enabled ->
                                scope.launch { settings.setTelegramEnabled(enabled) }
                            },
                            enabled = BuildConfig.TELEGRAM_CONFIGURED && BuildConfig.TELEGRAM_NATIVE_READY
                        )
                    }
                }
            }

            FirstInstallSecurityCard {
                securityRefreshToken += 1
            }

            ActiveVaultAuthorityCard(securityRefreshToken)

            RemotePanicPreparationCard(securityRefreshToken)

        }
    }
}

@Composable
private fun ExportPlanCard(interval: ExportInterval?, lastLocalCommit: Long?, onInterval: (ExportInterval) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Exports réguliers", style = MaterialTheme.typography.titleMedium)
            Text("Cadence souhaitée")
            ExportInterval.entries.forEach { choice ->
                val label = when (choice) {
                    ExportInterval.MANUAL -> "Manuel"
                    ExportInterval.EVERY_6_HOURS -> "Toutes les 6 heures"
                    ExportInterval.DAILY -> "Tous les jours"
                    ExportInterval.WEEKLY -> "Chaque semaine"
                }
                if (interval == choice) Button(onClick = { onInterval(choice) }) { Text(label) }
                else OutlinedButton(onClick = { onInterval(choice) }, enabled = interval != null) { Text(label) }
            }
            Text("La clé du coffre local exige une authentification Android à chaque ouverture. " +
                "La sauvegarde portable utilise une configuration distincte, verrouillée jusqu’à validation.")
            Text("Signal et les dossiers : fichiers autorisés. SimpleX : ZIP manuel ou demande " +
                "d’une nouvelle archive au fork (chat arrêté, liaison verrouillée). Telegram reste indisponible.")
            if (interval != null) {
                Text(when (ExportSchedule.status(interval, lastLocalCommit, System.currentTimeMillis())) {
                    ExportDueStatus.MANUAL -> "Export manuel uniquement."
                    ExportDueStatus.DUE -> "Export local attendu ; non exécuté automatiquement."
                    ExportDueStatus.NOT_DUE -> "Prochaine échéance non atteinte."
                    ExportDueStatus.CLOCK_UNCERTAIN -> "Horloge incertaine ; échéance non fiable."
                })
            }
            Text(if (lastLocalCommit == null) "Aucun export local confirmé."
                else "Dernier export local : " + DateFormat.getDateTimeInstance().format(Date(lastLocalCommit)))
            Text("Aucune sauvegarde récupérable n’est attestée par ce réglage.")
        }
    }
}

@Composable
private fun LocalPanicCard(onSecurityChanged: () -> Unit) {
    val context = LocalContext.current
    val action = remember(context) { AndroidLocalPanicAction.forInstallation(context) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<LocalPanicStatus?>(null) }
    var busy by remember { mutableStateOf(false) }
    var simplexDispatch by remember { mutableStateOf(readEraseDispatch(context)) }
    LaunchedEffect(action) {
        status = action.resume()
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Suppression locale", style = MaterialTheme.typography.titleMedium)
            Text("Rend les données du coffre inaccessibles en détruisant les clés locales. " +
                "Les fichiers source et la copie de récupération externe ne sont pas effacés. " +
                "Le fork SimpleX peut être réinitialisé uniquement si explicitement autorisé et armé.")
            Text(if (BuildConfig.DEBUG) "La vraie suppression reste bloquée. Utilise la carte de simulation ci-dessous."
                else "Sans copie de récupération vérifiée, cette action peut rendre les données définitivement irrécupérables.")
            Text(when (status) {
                null -> "Vérification de l’état…"
                LocalPanicStatus.LOCKED_FOR_REVIEW -> "Bouton verrouillé : audit et tests physiques requis."
                LocalPanicStatus.NOT_REQUESTED -> "Aucune suppression demandée."
                LocalPanicStatus.LOCAL_PENDING -> "Suppression locale en attente ; ne pas considérer les données comme effacées."
                LocalPanicStatus.LOCAL_KEYS_DESTROYED -> "Clés locales détruites ; nettoyage des copies gérées encore incomplet."
                LocalPanicStatus.LOCAL_CLEANUP_COMPLETE -> "Clés et copies de cette application traitées. Aucune suppression distante attestée."
                LocalPanicStatus.UNAVAILABLE -> "État de suppression indisponible : résultat non confirmé."
            })
            if (simplexDispatch != SimplexEraseDispatch.NOT_REQUESTED) Text(when (simplexDispatch) {
                SimplexEraseDispatch.REFUSED -> "SimpleX a refusé la demande ; aucune suppression attestée."
                else -> "Demande SimpleX non confirmée. Vérifie le fork ; aucun nouvel effacement automatique."
            })
            Button(onClick = {
                busy = true
                scope.launch {
                    try {
                        val eraseSimplex = SimplexCooperativeClient.eraseReady() &&
                            VaultSettings(context).snapshot.first().simplexEmergencyEraseEnabled
                        status = action.request()
                        if (eraseSimplex && status in setOf(LocalPanicStatus.LOCAL_KEYS_DESTROYED,
                                LocalPanicStatus.LOCAL_CLEANUP_COMPLETE)) {
                            simplexDispatch = SimplexCooperativeClient(context).requestEmergencyEraseOnce()
                        }
                        onSecurityChanged()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        simplexDispatch = readEraseDispatch(context)
                        onSecurityChanged()
                    } finally { busy = false }
                }
            }, enabled = BuildConfig.PRODUCTION_CRYPTO_READY && !busy &&
                status in setOf(LocalPanicStatus.NOT_REQUESTED, LocalPanicStatus.LOCAL_PENDING,
                    LocalPanicStatus.LOCAL_KEYS_DESTROYED)) {
                Text("Supprimer mes données locales")
            }
        }
    }
}

@Composable
private fun ActiveVaultAuthorityCard(securityRefreshToken: Int) {
    val context = LocalContext.current
    val owner = remember(context) {
        AndroidInstallationSecurityMutationCoordinator.create(context.applicationContext)
    }
    var status by remember { mutableStateOf<InstallationStartupStatus?>(null) }

    LaunchedEffect(owner, securityRefreshToken) {
        status = owner.inspectStartup()
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Autorité du coffre", style = MaterialTheme.typography.titleMedium)
            when (val current = status) {
                null -> Text("Vérification de l’identité active…")
                InstallationStartupStatus.NoVault ->
                    Text("Aucun coffre actif n’est publié sur cette installation.")
                is InstallationStartupStatus.Ready ->
                    Text(
                        "Identité active cohérente. Mode distant : " +
                            current.record.mode.name + "."
                    )
                is InstallationStartupStatus.LegacyAuthorityRequired ->
                    Text(
                        "Un coffre local existant nécessite une adoption explicite UNKNOWN ; " +
                            "aucune absence de cloud n’est supposée."
                    )
                InstallationStartupStatus.Blocked ->
                    Text(
                        "Autorité active, registre crypto ou transition incohérents : " +
                            "ouverture du coffre bloquée."
                    )
            }
        }
    }
}

@Composable
private fun FirstInstallSecurityCard(onSecurityChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ceremony = remember(context) {
        AndroidFirstInstallSecurityCeremony.create(context.applicationContext)
    }
    var status by remember { mutableStateOf<FirstInstallSecurityStatus?>(null) }

    fun refresh() {
        scope.launch { status = ceremony.status() }
    }

    fun initialize() {
        scope.launch {
            val next = ceremony.initialize()
            status = next
            if (next == FirstInstallSecurityStatus.Ready) {
                onSecurityChanged()
            }
        }
    }

    LaunchedEffect(ceremony) {
        status = ceremony.status()
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sécurité locale", style = MaterialTheme.typography.titleMedium)
            when (val current = status) {
                null -> Text("Vérification de l’installation…")
                FirstInstallSecurityStatus.Ready ->
                    Text("Registre de sécurité initialisé et protégé contre une réinitialisation silencieuse.")
                FirstInstallSecurityStatus.Eligible -> {
                    Text(
                        "Installation locale vierge détectée. L’initialisation reste explicite et ne sera jamais déduite du seul fait qu’un fichier manque."
                    )
                    Button(
                        onClick = ::initialize
                    ) { Text("Initialiser la sécurité locale") }
                }
                FirstInstallSecurityStatus.Interrupted -> {
                    Text("Une initialisation explicite a été interrompue. Elle peut être reprise sans recréer un état existant.")
                    Button(
                        onClick = ::initialize
                    ) { Text("Reprendre l’initialisation") }
                }
                FirstInstallSecurityStatus.NeedsMarkerSeal -> {
                    Text("Un registre valide antérieur existe. Il peut être marqué comme installation existante sans être réinitialisé.")
                    Button(
                        onClick = ::initialize
                    ) { Text("Finaliser la protection") }
                }
                is FirstInstallSecurityStatus.Blocked -> {
                    Text(firstInstallBlockedMessage(current.reason))
                    OutlinedButton(onClick = ::refresh) { Text("Revérifier") }
                }
            }
        }
    }
}

private fun firstInstallBlockedMessage(
    reason: FirstInstallSecurityStatus.Reason
): String = when (reason) {
    FirstInstallSecurityStatus.Reason.MARKER_UNAVAILABLE ->
        "Marqueur d’installation indisponible ou corrompu : initialisation bloquée."
    FirstInstallSecurityStatus.Reason.PANIC_UNAVAILABLE ->
        "Registre de sécurité indisponible ou incohérent : initialisation bloquée."
    FirstInstallSecurityStatus.Reason.SECURITY_FOOTPRINT_PRESENT ->
        "Des traces de sécurité d’une installation antérieure existent : aucune réinitialisation automatique n’est autorisée."
    FirstInstallSecurityStatus.Reason.SECURITY_FOOTPRINT_UNAVAILABLE ->
        "Impossible de vérifier l’absence d’un état antérieur : initialisation bloquée."
    FirstInstallSecurityStatus.Reason.PANIC_CHANGED_DURING_CEREMONY ->
        "Le registre a changé pendant l’initialisation : reprise refusée."
    FirstInstallSecurityStatus.Reason.INITIALIZATION_FAILED ->
        "L’initialisation n’a pas pu être vérifiée durablement : accès bloqué."
}

@Composable
private fun RemotePanicPreparationCard(securityRefreshToken: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val normalizer = remember { PlatformPhoneNumberNormalizer() }
    val panicClock = remember(context) { AndroidPanicClock(context.contentResolver) }
    val store = remember(context) { AtomicFilePanicStateStore.create(context.applicationContext) }
    val admission = remember(store) { PanicAdmissionService(store) }

    var persistentState by remember { mutableStateOf<PanicStoreReadResult?>(null) }
    var actionMessage by remember { mutableStateOf<String?>(null) }
    var countryIso by remember { mutableStateOf("") }
    var contactInputs by remember { mutableStateOf(listOf("")) }
    var selectedDurationMs by remember { mutableStateOf(24L * 60L * 60L * 1_000L) }

    fun refreshState() {
        scope.launch { persistentState = admission.refreshRemoteState() }
    }

    LaunchedEffect(store, securityRefreshToken) {
        persistentState = admission.refreshRemoteState()
    }

    val clockSnapshot = panicClock.snapshot()
    val bootIdentityAvailable = clockSnapshot.bootId != null

    val normalized = contactInputs.map { raw -> normalizer.normalize(raw, countryIso) }
    val successfulNumbers = normalized.mapNotNull {
        (it as? PhoneNumberNormalization.Success)?.e164
    }
    val duplicateNumbers = successfulNumbers
        .groupingBy { it }
        .eachCount()
        .filterValues { it > 1 }
        .keys

    val configurationValid =
        contactInputs.size in 1..RemotePanicPolicy.MAX_CONTACTS &&
            normalized.all { it is PhoneNumberNormalization.Success } &&
            duplicateNumbers.isEmpty() &&
            bootIdentityAvailable

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Contacts de confiance", style = MaterialTheme.typography.titleMedium)
            Text(
                "De 1 à 5 contacts pourront, lorsque cette fonction sera activée, " +
                    "déclencher la destruction d’urgence pendant la fenêtre choisie."
            )

            PersistentRemotePanicStatus(
                readResult = persistentState,
                panicClock = panicClock,
                onRemoveContact = { number ->
                    scope.launch {
                        val result = admission.removeTrustedContact(number)
                        actionMessage = when (result) {
                            is PanicTransactionResult.Success ->
                                if (result.value) "Contact retiré de l’armement." else "Aucun changement."
                            is PanicTransactionResult.Unavailable ->
                                "État de sécurité indisponible : ${result.failure}."
                        }
                        persistentState = admission.refreshRemoteState()
                    }
                },
                onDisarm = {
                    scope.launch {
                        val result = admission.disarmRemote()
                        actionMessage = when (result) {
                            is PanicTransactionResult.Success ->
                                if (result.value) "Armement distant désactivé." else "Aucun armement actif."
                            is PanicTransactionResult.Unavailable ->
                                "État de sécurité indisponible : ${result.failure}."
                        }
                        persistentState = admission.refreshRemoteState()
                    }
                }
            )

            Text(
                if (BuildConfig.SMS_REMOTE_PANIC_READY)
                    "Canal SMS disponible."
                else
                    "Canal SMS indisponible dans ce build : aucun contact saisi ici n’est enregistré ni armé."
            )

            OutlinedTextField(
                value = countryIso,
                onValueChange = { countryIso = it.take(2) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Pays ISO pour les numéros (ex. FR)") },
                singleLine = true
            )

            contactInputs.forEachIndexed { index, raw ->
                val result = normalized[index]
                val canonical = (result as? PhoneNumberNormalization.Success)?.e164
                val isDuplicate = canonical != null && canonical in duplicateNumbers

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = raw,
                        onValueChange = { value ->
                            contactInputs = contactInputs.toMutableList().also { it[index] = value }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Contact ${index + 1} — numéro") },
                        singleLine = true
                    )

                    when {
                        isDuplicate -> Text(
                            "Ce numéro est déjà présent.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        result is PhoneNumberNormalization.Success -> Text(
                            "Numéro reconnu : ${result.e164}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        raw.isNotBlank() || countryIso.isNotBlank() -> Text(
                            normalizationMessage(result),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (contactInputs.size > 1) {
                        OutlinedButton(
                            onClick = {
                                contactInputs = contactInputs.filterIndexed { i, _ -> i != index }
                            }
                        ) { Text("Retirer ce contact") }
                    }
                }
            }

            OutlinedButton(
                onClick = { contactInputs = contactInputs + "" },
                enabled = contactInputs.size < RemotePanicPolicy.MAX_CONTACTS
            ) {
                Text(
                    if (contactInputs.size < RemotePanicPolicy.MAX_CONTACTS)
                        "Ajouter un contact"
                    else
                        "Maximum 5 contacts"
                )
            }

            Text("Durée d’armement", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RemotePanicPolicy.allowedDurationsMs.forEach { duration ->
                    val hours = duration / 3_600_000L
                    if (duration == selectedDurationMs) {
                        Button(onClick = { selectedDurationMs = duration }) { Text("${hours} h") }
                    } else {
                        OutlinedButton(onClick = { selectedDurationMs = duration }) { Text("${hours} h") }
                    }
                }
            }

            Text(
                if (bootIdentityAvailable)
                    "Identité de démarrage Android disponible."
                else
                    "Identité de démarrage indisponible : le mode distant restera désactivé."
            )

            Button(
                onClick = {},
                enabled = BuildConfig.SMS_REMOTE_PANIC_READY && configurationValid
            ) {
                Text(
                    if (BuildConfig.SMS_REMOTE_PANIC_READY)
                        "Armer le déclenchement distant"
                    else
                        "Armement SMS indisponible"
                )
            }

            actionMessage?.let { Text(it) }

            OutlinedButton(onClick = ::refreshState) {
                Text("Actualiser l’état")
            }
        }
    }
}

@Composable
private fun PersistentRemotePanicStatus(
    readResult: PanicStoreReadResult?,
    panicClock: AndroidPanicClock,
    onRemoveContact: (String) -> Unit,
    onDisarm: () -> Unit
) {
    when (readResult) {
        null -> Text("Vérification du registre de sécurité…")
        is PanicStoreReadResult.Unavailable -> Text(
            if (readResult.failure.name == "MISSING")
                "Registre de sécurité non initialisé : mode distant bloqué par défaut."
            else
                "Registre de sécurité indisponible (${readResult.failure}) : mode distant bloqué."
        )
        is PanicStoreReadResult.Ready -> {
            val state = readResult.state
            if (state.phase != PanicPhase.IDLE) {
                Text("Panic déjà engagé (${state.phase}) : accès au coffre bloqué.")
                return
            }

            val arm = state.arm
            if (arm == null) {
                Text("Aucun armement distant actif.")
                return
            }

            val currentClock = panicClock.snapshot()
            val valid = RemotePanicWindow.isValid(arm, currentClock)
            val expiry = RemotePanicWindow.expiresUtcMs(arm)
            if (!valid || expiry == null) {
                Text("Armement expiré ou invalidé : il ne doit pas être considéré comme actif.")
            } else {
                val formatted = DateFormat.getDateTimeInstance().format(Date(expiry))
                Text(
                    if (BuildConfig.SMS_REMOTE_PANIC_READY)
                        "Armement enregistré jusqu’au ${formatted}."
                    else
                        "Armement enregistré mais inexécutable dans ce build ; expiration ${formatted}."
                )
            }

            arm.contacts.forEach { contact ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(contact.e164)
                    OutlinedButton(onClick = { onRemoveContact(contact.e164) }) {
                        Text("Retirer")
                    }
                }
            }

            OutlinedButton(onClick = onDisarm) {
                Text("Désactiver l’armement")
            }
        }
    }
}

private fun normalizationMessage(result: PhoneNumberNormalization): String =
    when ((result as? PhoneNumberNormalization.Invalid)?.reason) {
        PhoneNumberInvalidReason.COUNTRY_REQUIRED -> "Choisis d’abord le pays ISO."
        PhoneNumberInvalidReason.INVALID_COUNTRY_ISO -> "Le pays doit être un code ISO à deux lettres."
        PhoneNumberInvalidReason.NUMBER_REQUIRED -> "Saisis un numéro."
        PhoneNumberInvalidReason.INVALID_NUMBER -> "Numéro non reconnu pour ce pays."
        null -> ""
    }

@Composable
private fun SourceCard(title: String, detail: String, action: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail)
            OutlinedButton(onClick = action) { Text("Choisir le dossier") }
        }
    }
}
