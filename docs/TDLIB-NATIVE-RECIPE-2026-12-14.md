# TDLib – préparation du build JNI Android

Branche de recette indépendante de la PR #39, sans changement des gates de Resilience Vault.

- TDLib officiel v1.8.71, commit `b04fce43724cbbe58646f8a1966bb8fc9c3c2a6d`.
- OpenSSL 3.5.10 LTS, commit du tag `938b2b47eb2a7c2d12fd0f23aa14b560249883ca` : ne pas utiliser la valeur par défaut OpenSSL 1.1.1w du script historique.
- NDK LTS 30.0.16248370, CMake 3.22.1, API minimale 26, JSONJava / JNI officiel.
- CI par ABI arm64-v8a, armeabi-v7a et x86_64 (ce dernier pour la recette sur émulateur).
- OpenSSL statique compilé depuis les sources épinglées, bibliothèque JNI construite avec le script officiel en utilisant le SDK installé ; contrôle du type ELF, alignement des segments 64-bit, SHA-256 des sorties, licences et provenance.
- Aucun compte, secret API, clé de base, message, dépendance intégrée à l'APK ni réseau applicatif. Les binaires candidats ne constituent pas une release, une preuve de reproductibilité bit à bit ou un audit de sécurité.

Après CI verte et revue des dépendances natives : intégrer les sources Java et JNI comme module
optionnel ; tester la machine d'états d'autorisation avec un compte de test distinct et une base privée chiffrée ;
sélection explicite par chat, pagination bornée, export incrémental sans omission et médias,
annulation/drain avant destruction des seules données de la session TDLib du coffre. Ne jamais
accéder à la base de Telegram officiel ni supprimer les messages du compte par défaut.
Les messages secrets d'un autre client ne sont pas accessibles depuis une session séparée.
`TELEGRAM_NATIVE_READY=false` et le build de production inchangé tant que ces étapes ne sont pas validées.

Références :
- https://github.com/tdlib/td/tree/v1.8.71/example/android
- https://core.telegram.org/tdlib/getting-started
- https://openssl-library.org/news/openssl-3.5-notes/
- https://developer.android.com/ndk/downloads
- https://developer.android.com/guide/practices/page-sizes

## Noyau de sélection/pagination en recette

Le port `TelegramHistoryReader` et son parcours borné sont implémentés avec des fixtures : choix
explicite de 1 à 64 chats, pages officielles de taille maximale 100, recul strict du curseur
(même lorsqu'une page non vide est courte), dédoublonnage uniquement de la frontière répétée,
refus d'un autre chat, des retours hors ordre, des curseurs bloqués et des limites dépassées.
Une erreur transport ou annulation n'est jamais assimilée à une fin d'historique. Le consommateur
doit être un staging chiffré transactionnel et ne publier qu'une fois la traversée réussie.
Le modèle d'autorisation n'ouvre l'historique qu'à l'état READY ; tout état inconnu bloque.
Ces tests n'ouvrent aucun compte et ne constituent pas encore le raccordement effectif JNI,
l'UI de sélection, l'export des médias ni un instantané atomique.


## Correction de la recette native (14 décembre)
La première exécution a compilé et lié les trois ABI (614 étapes chacune), puis
a été rejetée parce que la recette cherchait `libtdjni.so`. Le binding officiel
JSONJava charge `tdjsonjava`, donc le fichier produit est `libtdjsonjava.so`.
Le nom d'origine est conservé, les symboles JNI et l'absence des dépendances
dynamiques OpenSSL/libc++ sont contrôlés, le binding Java est compilé et les
tests ELF/provenance restent obligatoires. L'ancienne recette Kotlin utilisait
le test panic partagé ; les corrections de la branche de base sont intégrées.
Aucun gate, compte, binaire dans l'APK ni fonctionnalité de production activée.
