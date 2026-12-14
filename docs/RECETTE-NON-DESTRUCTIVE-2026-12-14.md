# Recette installable non destructive

Le package debug distinct (.debug) est nommé Resilience Vault - Recette. Il ne
possède pas les identifiants Telegram et conserve toutes les portes sensibles
fermées. La carte de recette utilise les métadonnées des documents autorisés
en lecture seule ; aucune ouverture des flux de fichiers, aucune écriture,
aucune demande de suppression ni de transfert. Les sélections et la cadence
sont réelles (préférences locales), l'export et la suppression sont simulés.
Le bouton réel reste verrouillé.

Le dossier générique entier est déjà parcouru récursivement : toutes les
entrées de fichiers lisibles dans ses sous-dossiers sont candidates, sous
réserve des limites de l'archive. Les dossiers vides ne sont pas représentés
dans le format actuel. Le périmètre de suppression simulée distingue le dossier
entier et les fichiers individuels ; les doublons d'entrée sont possibles entre
sélections. Aucun droit d'écriture sur les sources n'est ajouté. Le debug
n'ouvre plus directement la fiche de désinstallation de SimpleX.

Une future suppression réelle de sources doit être un opt-in distinct du
panic du coffre : preuve de restauration de la génération exacte, décision
explicite sur les sources, preuve que le fournisseur désigne un stockage
local non synchronisé, consentement, validation de la portée, pas de suivi
de liens ou de traversée du namespace autorisé, reprise/journal d'état
partiel et tests d'interruption et sur appareils. Un URI SAF ou l'apparence
d'un dossier local ne suffisent pas à attester l'absence de réplication cloud.
La suppression des bases internes d'applications tierces reste hors portée
sans coopération explicite. Aucun effacement physique de mémoire flash n'est
promis, ni suppression des copies indépendantes.

La CI de la branche de recette vérifie le SHA, les invariants, les tests JVM,
lint, assemblage et tests Android instrumentés avant de conserver une APK
debug et ses preuves (empreinte, checksum, manifeste réel). Pas de release
ni de clé de production ; la signature de recette est éphémère. 
