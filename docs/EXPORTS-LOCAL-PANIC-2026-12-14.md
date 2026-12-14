# Lot du 14 décembre — exports réguliers et suppression locale

Base : PR #35 (elle-même empilée sur #33). État : **intégration interne non activable**, pas de release.
Les gates crypto et SMS restent fermés. Aucun manifeste/permission/dépendance/endpoint ajouté.

> Historique du lot #36. Le lot suivant implémente le pipeline autonome et la récupération indépendante, toujours verrouillés : voir `PORTABLE-BACKUP-2026-12-14.md`.

## Exports

- Réglage persistant : manuel (défaut), toutes les 6 h, quotidien, hebdomadaire.
  Politique distincte de l'exécution : échéance calculée depuis le dernier commit **local**,
  horloge reculée => état incertain. Sélection modifiée => ancienne date invalidée.
- Inventaire strict des documents SAF explicitement choisis : dossier Signal, dossier générique,
  archive ZIP SimpleX sélectionnée. Query null, fournisseur encore en chargement, cycle,
  entrée ambiguë, absence de lecture, métadonnées modifiées ou taille différente => échec.
- ZIP produit directement dans le flux Tink de l'enveloppe objet RVB1 existante. Noms et contenus
  restent dans le ZIP chiffré. Aucune copie ZIP claire écrite par RV. Limites de ce lot :
  10 000 entrées, 1 Gio de données sources, un objet de snapshot complet.
- Ciphertext privé et borné, fsync, réouverture authentifiée jusqu'à EOF, renommage atomique
  (sans fallback), fsync du répertoire. Les commits précédents ne sont pas écrasés.
  Les .pending abandonnés sont nettoyés sous le lease EXPORT canonique. Une erreur après
  renommage est ambiguë, ne produit pas une confirmation ; traiter au futur inventaire durable.
- Raccordement interne à AndroidVaultLifecycle, en foreground avec prompt authentifié,
  à l'intérieur de la lease EXPORT, et non à un worker. Aucune source n'est lue si gate fermé.

## Ce qui n'est pas encore fait

Une préférence de cadence ne crée pas une tâche Android : la KEK actuelle requiert une
authentification par utilisation et le worker ne peut pas ouvrir une session sans elle.
Ne pas persister E/DEK ni allonger implicitement la période d'authentification pour automatiser.
Étudier un mécanisme audité de chiffrement sans droit de lecture pour dépôt externe, puis
WorkManager unique, non exact, avec choix d'énergie/réseau et statut des échecs.
Le parcours foreground devra avoir un coffre provisionné et audité avant activation.
La source SimpleX manuelle ne reçoit pas les nouveaux messages ; le fork doit produire
un nouvel export cohérent avec consentement explicite, sans ouvrir sa base à RV.
TDLib, sélection par conversation, suivi des modifications incrémentales et rétention restent ouverts.
Le contrôle métadonnées avant/après ne prouve pas un snapshot atomique des sources mutables.
Des fichiers vides ou changés entre deux scans exigent une politique explicite ;
aucun effacement automatique des sources n'est permis.

Le conteneur de snapshot streaming est interne ; le format actuel de récupération
TinkRecoveryArchive est limité, et ne fournit pas un restore transactionnel de ce ZIP
ni la publication hors appareil. Ne pas présenter une archive du stockage privé RV comme
une sauvegarde survivant à la destruction de ses clés. Il faut ancrer le head, gérer les
snapshots récupérables indépendants et valider un restore complet sur un deuxième appareil,
y compris gros fichiers, noms, chemins, collisions, ZIP bomb, interruption et médias.
Le prochain lot doit définir et tester la rétention incrémentale et le format de récupération
avant production ; aucune copie externe n'est envoyée dans ce lot.

## Suppression locale

- Une action utilisateur raccordée au propriétaire de l'installation et au store de panic.
  Admission persistée, drainage/invalidation du runtime, destruction des capacités locales,
  puis nettoyage du namespace dédié des exports et retrait des autorisations de lecture SAF.
  La sélection et sa date locale sont oubliées seulement après nettoyage.
- Une reprise relit le checkpoint ; pas de nouvelle destruction si l'étape est déjà confirmée.
  Erreur d'admission => aucun effet ; erreur de destruction => nettoyage non appelé ;
  erreur de purge => reprise ultérieure ; aucun résultat global COMPLETE revendiqué.
- L'adaptateur local ne possède aucun transport DELETE ni TDLib. Il ne touche ni l'archive
  de récupération indépendante ni les originaux Signal, SimpleX, documents. Révocation de
  session non implémentée, d'où POST_PENDING global même si le sous-ensemble local est traité.
- Le bouton est visible mais désactivé tant que PRODUCTION_CRYPTO_READY=false. Avant ouverture :
  essai de récupération indépendante, consentement préalable au risque de perte,
  audit de toutes les entrées UI et révocation des grants concurrentes,
  essais physiques Keystore/crash/reboot/disque plein/stockage inaccessible.
  Pas de promesse de suppression physique de mémoire flash.

## Validation

- Les tests unitaires ciblent échéance/rollback, ZIP/limites/erreurs source, lecture Tink
  authentifiée, conservation des commits précédents, nettoyage restreint, admission,
  échec de clé et de purge, reprise et répétition du bouton.
- Les suites Python existantes et le script d'invariants sont à rejouer ; la CI Android sur
  le SHA de ce lot est nécessaire. Aucun APK/AAB demandé ou livré.
- Références des adaptateurs : DocumentsContract (Android Developers) et NIO Files.
  Travail périodique futur : https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work
