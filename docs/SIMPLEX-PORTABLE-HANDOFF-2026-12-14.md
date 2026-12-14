# SimpleX → sauvegarde portable RV (première intégration)

Suite : voir `SIMPLEX-COOPERATIVE-BRIDGE-2026-12-14.md` pour la nouvelle liaison à gates fermées. Ce document décrit le lot précédent.

Le développement reprend sur demande du 14 décembre. Le fork contient déjà
l'action d'export strict vers RV, avec authentification du client, vérification
du chiffrement de base, refus de l'archive partielle et nettoyage de la tentative.

Référence fork : `feature/resilience-vault-handoff-20261028`.
Cette phase raccorde le ZIP choisi dans RV à la sauvegarde portable de #37.
La sélection historique ne devient pas automatiquement une source périodique :
activer explicitement « Inclure ce ZIP dans les exports réguliers ».
L'URI est en lecture seule, contrôlée à chaque instantané. La ré-sélection même
du même URI invalide le dernier commit ; date de sélection ≠ date des messages.
L'autorité de cette source doit également être distincte de celle du dossier de
récupération. Un ZIP refusé, indisponible ou modifié interrompt le snapshot, pas
les copies précédentes.

Le préfixe ZIP est vérifié sur le flux exact qui sera chiffré, sans extraction
ni demande de phrase secrète SimpleX. Sur le second appareil, RV restitue le
ZIP opaque byte-for-byte dans le namespace `simplex/` ; l'import et la
vérification des médias se font dans SimpleX avec la phrase secrète conservée
indépendamment, jamais demandée par RV. Cette vérification superficielle
n'atteste ni l'origine ni la complétude ni la fraîcheur de la base.

La planification recopie le ZIP actuel. Elle ne crée pas de nouveau snapshot
de la base SimpleX et ne récupère pas les messages arrivés après l'export.
L'utilisateur doit refaire l'export dans le fork et sélectionner le nouvel
archive. Les gates de production/portable restent fermées.

Prochain jalon SimpleX : transfert direct temporaire et à usage unique depuis
le fork, sans ZIP externe intermédiaire ; puis exporter depuis le client
sur une cadence consentie avec une coordination documentée de l'état de la
base (pas de lecture privée par RV). Etudier séparément le chemin d'effacement
coopératif local, limité aux données propres du client, session authentifiée,
consentement révocable, anti-rejeu, intention durable et test de restauration
de la génération exacte. Aucun canal d'effacement ajouté. La suppression
locale RV ne supprime pas la base SimpleX ni le ZIP original.

Recette : ZIP invalide, accès révoqué, remplacement, refus d'opt-in implicite,
copie et restitution identiques, interruption et récupération sur deux
appareils avec le fork compilé et ses bibliothèques natives correspondantes.
