# Roadmap

## A — bootstrap
- [x] dépôt créé
- [x] règles repo-factory / safe install
- [x] Kotlin/Compose
- [x] SAF Signal
- [x] SAF générique
- [x] port TDLib
- [x] orchestration panic testable
- [ ] planifier la synchro périodique quand le pipeline chiffré sera réellement activé
- [x] CI
- [ ] SHA final vert

## B — pipeline local
- [ ] inventaire incrémental
- [ ] staging privé
- [ ] crypto auditée
- [ ] restauration locale
- [ ] tests interruption/reprise sur appareil réel

## C — cloud zéro connaissance
- [ ] stockage objet de production
- [ ] upload idempotent de production
- [ ] delete-only credential réel
- [ ] restauration nouvel appareil de bout en bout
- [ ] rotation clés validée en production

## D — Telegram
- [ ] build TDLib reproductible
- [ ] JNI
- [ ] auth state machine
- [ ] archive incrémentale
- [ ] médias
- [ ] révocation session

## E — contact de confiance / remote panic
- [ ] audit GPT-6 du modèle de déclenchement SMS (#2)
- [x] mode armé désactivé par défaut
- [x] UI et modèle 1 à 5 contacts
- [x] fenêtre 1 h / 6 h / 12 h / 24 h / 48 h / 72 h
- [ ] secret one-shot distinct par contact, rotation à chaque nouvel armement
- [x] fenêtre commune + expiration/reboot/horloge fail-closed
- [ ] tout déclenchement valide invalide immédiatement les secrets des 1 à 5 contacts
- [ ] tests replay / multipart / doublon / concurrence entre contacts / reboot / horloge sur Android réel
- [ ] flavor/canal SMS séparé du build sans permission sensible (#8)

## F — publication
- [ ] audit
- [ ] nom final
- [ ] licence
- [ ] privacy policy
- [ ] build reproductible
- [ ] canal de distribution

## Revue du 21 septembre — distinction conception / activation
- [x] revue de conformité Kotlin et correctifs de frontières de sécurité
- [x] spécification crypto V1 et cycle de clés (#1), sans activation production
- [x] contrat serveur DELETE-only et modèle de concurrence (#2), sans backend actif
- [x] modèles et tests Python de spécification
- [x] leases d'accès + drain avant destruction de clé
- [x] provisioning explicite du coffre et journal de crash implémentés dans la pile de sécurité
- [x] Tink 1.23.0 épinglé + tests JVM de la primitive streaming (non production)
- [ ] crash tests Android/Keystore sur appareil réel et validation de production Tink
- [x] backend DELETE de référence avec tests d'autorisation, tombstone, purge et restauration
- [ ] backend de production + preuve d'effacement authentifiée

## Consolidation du 4 octobre 2026

La tête de consolidation part de `a45fd3c8af37d360758b6131753d076067e46d21`, soit la pile de sécurité issue des PR #9 à #32.

- [x] conserver `PRODUCTION_CRYPTO_READY=false`
- [x] conserver `SMS_REMOTE_PANIC_READY=false`
- [x] ajouter `reference-server/**` aux chemins surveillés par la CI
- [x] exécuter les tests du serveur DELETE de référence dans le job `security-contracts`
- [ ] obtenir une CI complète verte sur le SHA de consolidation
- [ ] revue GPT-6 du cycle de clés, du provisioning et du DELETE réellement implémentés avant activation
- [ ] tests physiques Android avant toute affirmation de sûreté de production

Les cases de conception, les tests JVM et le serveur de référence ne remplacent pas les portes
d'activation des sections B/C/E. `PRODUCTION_CRYPTO_READY` reste faux jusqu'à la revue de sécurité
et aux validations sur appareil réel.

## G — SimpleX Chat (préparation du 28 octobre 2026)

- [x] import de référence d'un export ZIP choisi explicitement via SAF, en lecture seule
- [x] vérification minimale du format ZIP, statut d'accès et retrait de l'autorisation
- [x] modèle pur des préconditions d'un effacement coopératif, avec tests
- [ ] preuve cryptographique de sauvegarde distante et restauration effective sur second appareil
- [ ] copie récupérable **distincte** du coffre supprimé par le panic de RV
- [ ] API coopérative auditée côté SimpleX pour effacer base et médias
- [ ] autorisation expresse temporaire + authentification/anti-rejeu + tests Android réels
- [ ] activation production seulement après revue de sécurité

Aucun ZIP sélectionné ne devient automatiquement sauvegardé : l'upload, le panic SimpleX
et la désinstallation ne sont pas implémentés.

## H — reprise du 14 décembre 2026 (non activée)

- [x] préférence de cadence et calcul d'échéance depuis un commit local
- [x] noyau d'inventaire SAF strict et ZIP en flux chiffré dans une zone privée
- [x] commit local après authentification de la lecture intégrale, sans écrasement des autres snapshots
- [x] orchestration du bouton local (admission/clé/nettoyage/reprise) en code, toujours gated
- [ ] clé d'écriture background auditée et worker Android réel
- [ ] export coopératif SimpleX de contenus sélectionnés + intégration Telegram
- [ ] sauvegarde externe indépendante et rotation/rétention incrémentale
- [ ] restauration transactionnelle des grands snapshots sur second appareil
- [ ] audit du lot, CI finale et tests physiques Android avant activation

Voir [le lot de reprise](EXPORTS-LOCAL-PANIC-2026-12-14.md). Aucun export périodique
ou effacement réel n'est activé dans ce build ; une date locale n'atteste jamais une restauration.

## Lot portable — 14 décembre (non activé)
- [x] Code de planification JobScheduler périodique et export manuel à clé publique (gates fermées).
- [x] Sélection individuelle et dossiers Signal/génériques ; SimpleX écarté du parcours autonome.
- [x] Code de reçu signé, copie SAF relue, récupération sur appareil indépendant, intégration au panic local.
- [ ] CI du nouveau SHA, audit crypto et recette réelle, notamment restauration avant/après panic.
- [ ] Export incrémental, rétention et ancrage indépendant du dernier reçu.
- [ ] Connecteur Telegram natif et sélection par discussion.
- [ ] Activation production après validation uniquement.

Voir `PORTABLE-BACKUP-2026-12-14.md`.

## Liaison coopérative SimpleX (recette)
- [x] Code demande de nouvel instantané depuis RV avec fork et chat arrêté, liaison Binder authentifiée.
- [x] Code armement local temporaire et demande de réinitialisation d’urgence limitée au fork, après panic RV.
- [ ] Coordination avec chat actif, réinitialisation conditionnée au reçu/restauration de la génération exacte.
- [ ] Audit et validation physique ; gates fermées.


## Suivi des exports — complément du 14 décembre (recette)

- [x] Statut durable de tentative : succès confirmé par relecture, échec, interruption/non-confirmation,
  horloge incohérente ou absence de source ; ancienne sélection distinguée.
- [x] Réconciliation de la planification sous lease, avec configuration fraîche.
- [x] Tests unitaires du calcul d'échéance avec changement de sélection et recul d'horloge.
- [ ] CI du SHA, tests instrumentés et recette sur deux téléphones. Le build debug de CI reste gated.

- [x] Aperçu borné et non destructif de rétention : associer reçus signés à des noms de copie,
  choix du nombre minimal de générations, signalement d'inventaire incertain. Ne pas
  supprimer les archives indépendantes ; politique destructive et incrémental non implémentés.
- [x] Verrou explicite TDLib et absence de faux succès de révocation lorsque le runtime manque.
