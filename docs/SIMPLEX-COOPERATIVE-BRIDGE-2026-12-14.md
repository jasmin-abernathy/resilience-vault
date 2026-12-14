# RV ↔ fork SimpleX : nouvelle archive planifiée et réinitialisation locale (recette)

Les gates SIMPLEX_BRIDGE_READY et SIMPLEX_COOPERATIVE_ERASE_READY restent
fausses, comme les gates crypto/portable. Ce lot n'active aucun effacement
et ne produit pas de nouvelle APK.

La branche du fork `feature/resilience-vault-cooperative-20261214` déclare
une seule permission Android de signature, deux composants associés protégés
(service et réglages). RV n'ajoute aucun composant exporté. Les deux APK
doivent utiliser le même **certificat de distribution**, le package exact
`chat.simplex.app` côté fork et RV release/debug correspondant. Ne pas
installer le fork sur SimpleX officiel avec une autre signature. Un futur
package parallèle nécessite un audit et une configuration correspondante.
Le nom de paquet seul ne suffit jamais : le service et les réponses Messenger
vérifient aussi UID et certificat.

## 1. Planification d'un nouvel export

- Opt-in séparé dans RV et dans le fork, authentification du propriétaire
  dans le fork. Utilise la cadence déjà disponible (manuel, 6 h, jour, semaine).
- Chaque échéance demande un nouvel export, pas un ancien ZIP. Le moteur
  doit être explicitement arrêté et l'application arrière-plan ; refus si
  actif, si base non chiffrée, état changé, phrase secrète initiale aléatoire,
  hôte distant, révocation, résultat partiel ou taille supérieure à 1 Gio.
  Le fork ne stoppe ni ne redémarre automatiquement la messagerie active.
- Archive créée dans le namespace de tentative privé, relue par descripteur
  Android read-only, fichier désindexé/supprimé avant transfert Binder.
  Le fichier original est fermé après transmission ; RV lit les octets
  directement dans l'enveloppe RVP, reçue et vérifiée, sans ZIP externe
  intermédiaire. Effacement des buffers/fermeture best effort. Aucun accès
  à la base privée ni phrase secrète communiquée. Annulation et timeout
  ne valident aucune copie ; aucune réutilisation silencieuse du ZIP manuel.
- Restauration inchangée : le ZIP est dans simplex/ de la copie indépendante,
  import SimpleX avec phrase secrète conservée séparément.

## 2. Réinitialisation coopérative par bouton local

La première variante est une **politique d'urgence avec acceptation
explicite de perte potentielle**, distincte de la future politique
conditionnée à la restauration vérifiée de la génération exacte :
le propriétaire accepte expressément dans le fork que des données
récentes ou non sauvegardées puissent être perdues. Après un authentifiant
Android, le fork arme en RAM une capacité à usage unique (10 min, révocable,
reboot ou mort du processus = désarmement). La personne choisit séparément
dans RV d'inclure le fork dans son bouton local.

Sur clic explicite uniquement, RV exécute d'abord son panic ; après destruction
confirmée des clés locales (phase persistante relue et vérifiée) il journalise l'intention avant émission Binder.
Le fork revalide son armement, le consomme et écrit une intention locale
durable ; il demande ensuite à Android de réinitialiser **son propre
stockage privé** via ActivityManager.clearApplicationUserData.
Ceci inclut plus que les messages et médias (profil, identité, préférences,
autorisations, caches, etc.). L'application reste installée. Aucun effacement
de fichier partagé, correspondants ou fournisseur de récupération, et aucune
garantie physique sur flash. La réponse positive est seulement une demande
acceptée, **jamais une preuve d'effacement** ; Android peut arrêter le processus
avant réponse. RV conserve "refusé" ou "non confirmé". Ne pas relancer
automatiquement (ni après crash, ni à la reprise, ni par SMS) ; en cas
d'ambiguïté vérifier l'installation et utiliser les réglages Android
manuellement si nécessaire.

Pas d'activation avant audit de concurrence du moteur, de la signature,
de la révocation, de la preuve de récupération indépendante, des crashs/
redémarrages/interruption/rejeu et essais physiques du stockage. Aucun
effacement réel sur les appareils de l'utilisateur effectué dans ce lot.
La politique de génération exacte, précondition de future suppression
avec garantie de restauration, reste à implémenter et à auditer.
