# Suppression des originaux locaux récupérables — contrat de reprise

L'objectif utilisateur comprend les **fichiers originaux d'un dossier local
sélectionné**, récursivement, après sauvegarde chiffrée indépendante. Il ne se
limite pas aux copies privées du coffre. Un seul bouton local armé doit pouvoir
déclencher cette suppression, sans toucher à la copie cloud indépendante.

Le choix n'accorde initialement que la lecture. Le scope d'effacement doit être
séparément consenti, avec droit d'écriture ciblé sur le dossier, sans permission
globale. Ne pas accepter un fournisseur cloud comme source de suppression ;
une URI ne suffit pas à prouver qu'un tiers ne réplique pas le dossier. Si
l'emplacement ou sa séparation avec la récupération est incertain, bloquer.

Le chemin par défaut « récupérer après effacement » exige un manifeste par
fichier (chemin relatif, longueur, SHA-256 des octets) de la génération
effectivement restaurée indépendamment. Le reçu portable actuel est une preuve
de publication/relecture du ciphertext, **pas** de restauration de la génération.
Lier une future preuve de restauration authentifiée au destinataire épinglé,
au reçu, au dossier exact et à la révision de sélection ; vérifier les entrées
courantes avant effacement. Refuser l'ensemble du plan si quelque fichier
manque, a changé, a été ajouté/renommé, si la source est active, ou si le
fournisseur ne permet pas de contrôler l'identité et la concurrence. Les
sous-dossiers vides ne sont pas archivés par le format actuel, et le dossier
racine doit rester ; aucun delete récursif aveugle. Une preuve d'exactitude
ne garantit pas une suppression atomique si l'autre application peut écrire
simultanément ; il faut résoudre ce problème avant ouverture de la gate.

Le modèle pur FolderErasePreflight vérifie périmètre, révision, génération,
comparaison exacte des empreintes, preuve et consentement. Il n'effectue
aucune suppression, ne construit aucune preuve de confiance et ne doit
jamais recevoir des booléens supposés vrais du seul fait d'une action UI.
Il faut encore : générer et vérifier les manifestes de restauration, identifier
les fournisseurs locaux auditables, gérer droits lecture/écriture et
l'autorité durable, journaliser chaque effet et son résultat, vérifier les
occasions de concurrence/arrêt/redémarrage, intégrer l'action au checkpoint
de panic (clés locales en premier, conservation de la récupération), tester
sur matériel. Pas d'activation ni de promesse de sûreté avant une revue
indépendante et retour physique. Il s'agit d'un objectif prioritaire, pas d'une
fonction déjà disponible en production.
