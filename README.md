# SB Live Tracker (Fabric 26.2)

Mod client-side **100% passif** (lecture seule, zéro paquet envoyé) pour suivre en temps réel et **sans impact FPS** ta session Hypixel SkyBlock dans des fichiers JSON locaux.

## Prérequis
- **Minecraft :** `26.2`
- **Fabric Loader :** `>= 0.19.3`
- **Fabric API**
- **Fabric Language Kotlin**

## Installation & Mises à jour automatiques
1. Télécharge `sb-live-tracker-<version>.jar` depuis les [Releases GitHub](https://github.com/TomVernierFetu/sb-live-tracker/releases).
2. Place le `.jar` dans le dossier `mods/` de ton instance Fabric `26.2`.
3. **Auto-updater intégré :** à chaque démarrage du jeu, le mod vérifie en arrière-plan la dernière Release GitHub. Si une version plus récente existe, elle est téléchargée dans `mods/`, l'ancien `.jar` est nettoyé et un message en jeu te prévient qu'elle sera active au prochain lancement.

## Commandes en jeu

| Commande | Effet |
| :--- | :--- |
| `/sbtracker status` | Affiche la durée de session, les coffres ouverts, et la Gemstone / Mithril Powder gagnée (+ taux `/h`). |
| `/sbtracker flush` | Force l'écriture immédiate du snapshot dans `config/sb-live-tracker/state.json`. |
| `/sbtracker reset` | Remet à zéro les compteurs de session (coffres et powder/h). |
| `/sbtracker update` | Vérifie immédiatement s'il y a une mise à jour sur GitHub Releases. |

## Données enregistrées (`config/sb-live-tracker/`)
Toutes les écritures passent par un thread d'arrière-plan dédié, uniquement si l'état a changé (*dirty-check*), avec écriture atomique :

- **`state.json`** *(rafraîchi toutes les 2 secondes max si changement)* :
  - Île (`area`), zone (`zone`), `Purse`, `Bits`, `Motes`, `Copper`.
  - Item tenu en main (`heldItem`), armure équipée (`armor`), inventaire (`inventory`) avec nom, quantité et `skyblockId`.
  - Scoreboard et sections utiles du Tablist (`Powders`, `Commissions`, `Forges`, `Pet`, `Dungeon Stats`, etc.).
  - ActionBar (`health`, `defense`, `mana`, `drillFuel`) et statistiques de session (`chestsOpened`, `gemstonePowderGained`, `gemstonePerHour`, `mithrilPowderGained`, `mithrilPerHour`).
- **`menus.json`** : capture automatique des menus ouverts *(Heart of the Mountain, The Forge, Accessory Bag / Thaumaturgist, Sacks, Wardrobe, Pets, Ender Chest, Backpacks, Bazaar, Auction, Rift Guide, Commissions, Skills, Collections)*.
- **`events.jsonl`** *(limité aux 300 derniers événements)* : `rare_drop`, `level_up`, `market`, `commission`, `forge`, `slayer`, `dungeon`, `mining_event`.

## Compilation manuelle
```bash
./gradlew build
```
Le `.jar` compilé est généré dans `build/libs/`.
