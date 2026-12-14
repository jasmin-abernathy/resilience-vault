# Sauvegarde périodique et récupération après suppression — lot suivant #36

**Implémentation de recette, non activée.** Les gates PRODUCTION_CRYPTO_READY et
PORTABLE_BACKGROUND_READY restent fausses. Aucun changement du fork SimpleX,
aucun accès à sa base, et aucun export SimpleX dans ce pipeline autonome.

> Suite du même jour : le raccordement explicite du ZIP SimpleX est décrit dans `SIMPLEX-PORTABLE-HANDOFF-2026-12-14.md` ; ce document décrit le lot #37 avant cette reprise.

## Parcours

1. Initialiser un second appareil indépendant et lui attribuer explicitement le rôle de
   récupération. Générer une paire Tink HPKE (X25519/HKDF-SHA256/AES-256-GCM).
   Conserver la clé privée dans un support protégé hors téléphone exportateur ; le fichier
   de kit privé est un secret brut, pas une archive protégée par mot de passe. Ne jamais
   le déposer chez le fournisseur de sauvegarde avec les archives. Conserver une copie
   indépendante du kit et vérifier son empreinte publique.
2. Sur l'exportateur, choisir le dossier des sauvegardes Signal déjà créées, un dossier
   générique et/ou des fichiers individuels (64 au maximum). Importer uniquement la clé
   publique, vérifier son empreinte et choisir un dossier SAF avec lecture/écriture.
   Le fournisseur de destination doit être distinct des autorités des sources ; ceci ne
   prouve pas que le support est physiquement indépendant. Aucune permission globale.
3. Créer explicitement une clé de signature EC P-256 non exportable dans AndroidKeyStore.
   Exporter uniquement sa clé publique et la conserver/vérifier indépendamment sur
   l'appareil de récupération ; saisir l'empreinte vérifiée pour autoriser les copies.
   La clé de signature n'est pas une clé de déchiffrement.
4. Choisir manuel, 6 h, quotidien ou hebdomadaire. JobScheduler unique, inexact,
   persisted (permission normale RECEIVE_BOOT_COMPLETED), contraintes de batterie et
   stockage ; Android peut différer ou arrêter le job. Pas de service en foreground,
   exact alarm, accès global ni téléchargement de données de messagerie privées.
5. Exporter chaque fois un instantané complet (max. 10 000 entrées et 1 Gio clair).
   Générer une clé Tink Streaming AEAD éphémère par instantané, encapsulée par HPKE.
   RVP1 lie destinataire, identifiant et secret encapsulé à l'AAD ; données et noms dans
   le ZIP chiffré. RVR1 est un reçu signé ECDSA avec empreintes, digest, longueur,
   nombre d'entrées, volume et date. Publication en deux nouveaux documents : archive
   relue à l'identique puis reçu signé relu. Pas d'écrasement ni de suppression distante.
   Reçu et nom seuls ne prouvent ni fraîcheur ni réplication réelle du fournisseur.
6. Conserver indépendamment l'identifiant du dernier instantané confirmé. Sur le second
   appareil, sélectionner clé privée, clé publique de signature, reçu, archive, empreintes
   et identifiant attendu. Vérifier la signature avant déchiffrement, copier/vérifier le
   ciphertext exact, vérifier Tink jusqu'à EOF, limiter extraction et rejeter tout chemin
   dangereux. Publication privée atomique puis export explicite en clair vers un dossier
   choisi, avec relecture de chaque fichier et renommage du dossier pending si supporté.
   Un échec fournisseur peut laisser un dossier pending en clair à nettoyer manuellement.
   Ce parcours restaure les fichiers sauvegardés, pas les bases des messageries directement.

## Suppression locale

Le bouton local de #36 ferme et draine les leases, détruit les clés du coffre, annule le
job portable, détruit la clé de signature locale, purge le staging privé et les tentatives
de restauration, révoque les grants SAF lecture/écriture et oublie sélections et configuration.
Les exports valides externes et le kit privé indépendant ne sont pas touchés. Il ne supprime
pas les fichiers originaux, les bases internes Signal/Telegram ni les données d'un autre
fournisseur ; Android isole les applications et une suppression SAF sur un cloud pourrait
se répercuter hors appareil. Pas de promesse d'effacement physique de la flash. Répétition et
reprise via le state store existant. Le parcours de configuration bloque une installation
exportatrice qui voudrait détenir le rôle privé de récupération.

## Limites et recette avant activation

- Pas d'incrémental, de politique de rétention, de preuve serveur de durabilité/fraîcheur
  ni de purge d'archives distantes. Un fichier inchangé peut être inclus plusieurs fois.
- Pas d'extraction Signal interne, de comparaison par conversation ni de restauration Signal
  automatique : tester l'import de son fichier natif et son code de sauvegarde séparément.
- TDLib/JNI, sélection et export par conversation Telegram restent à intégrer et éprouver.
- Aucun accès automatique, modification ou travail sur SimpleX.
- Tester sur deux appareils réels la perte du premier, intégrité/tamper/replay, empreintes
  incorrectes, espace plein, fichiers mutables, refus/retrait de grant, clôture concurrente,
  arrêt/reprise/crash, reboot/Doze, Keystore, et SAF local/cloud (création, lecture et renommage).
  Tester récupération avant et après panic avec données factices et copie hors appareil.
  Éprouver la détection des limites, les fichiers incomplets et les tentatives abandonnées.
- L'audit indépendant doit examiner le nouveau format, le stockage et le cycle des clés,
  les interactions entre jobs, UI, leases et panic. Ne pas activer les gates ni distribuer
  un APK présenté comme sûr avant ces étapes.

Références : https://developer.android.com/reference/android/app/job/JobInfo.Builder ;
https://developers.google.com/tink/hybrid ; https://developer.android.com/training/data-storage/shared/documents-files .


## Suivi des tentatives (reprise du 14 décembre)

La date du dernier reçu relu n'est plus le seul indicateur. Avant toute tentative due ou
manuelle, le runner journalise un état non confirmé, lié à la révision de sélection. Les
échecs, l'absence de source et l'horloge incohérente sont affichés séparément. Une interruption
de processus laisse une tentative non confirmée sans effacer la dernière copie confirmée.
Le succès est enregistré atomiquement avec son reçu et uniquement si la sélection et
la configuration sont encore valides. La carte observe les modifications du DataStore
(y compris les jobs en arrière-plan) et signale une copie d'une ancienne sélection.
Un changement de sélection ne contourne pas le contrôle de recul de l'horloge.
La planification est réconciliée avec la configuration fraîche sous le lease EXPORT,
et non avec une vue UI périmée. Aucune nouvelle permission, aucun effacement externe
et aucune gate activée ; le journal est effacé avec la configuration lors du panic local.

## Aperçu de rétention

Un contrôle explicite de la destination, sous le lease EXPORT, associe noms RVP/RVR exacts
et reçus signés par le signataire épinglé, au destinataire configuré. Maximum 1 000 paires ;
les fichiers étrangers sont ignorés. L'utilisateur choisit un minimum de copies récentes
(2–100, défaut 7). Les ex æquo sont conservés dans l'aperçu. S'il manque le dernier identifiant
confirmé localement, si un reçu est invalide, une paire ambiguë/incomplète ou un reçu plus
récent est présent, aucune recommandation n'est calculée. L'inventaire n'ouvre pas les
archives elles-mêmes : il ne prouve ni l'intégrité des octets, ni la restauration, ni la
fraîcheur externe. Aucun droit DELETE ni suppression automatique n'est ajouté. La destruction
du coffre ne doit jamais détruire les sauvegardes indépendantes.
