# WorkshopDL (prototype)

App Android perso pour récupérer des mods du Steam Workshop sans passer par un PC.

## Boutons
1. **Lire les infos du mod** : titre, jeu, taille, via l'API publique de Steam.
2. **Télécharger (lien direct)** : pour les mods qui ont un lien direct. Si c'est un zip, les chemins
   avec `\` (zips créés sous Windows) sont corrigés en vrais dossiers.
3. **Télécharger via Steam (depot, anonyme)** : pour les mods sans lien direct, avec le module
   `javasteam-depotdownloader`. Le résultat est enregistré dans un zip à l'endroit que tu choisis.
4. **Tester la connexion Steam (anonyme)**.

Certains jeux refusent le login anonyme (message « is not available from this account »). Il faudra
alors un login avec un compte Steam qui possède le jeu (pas encore fait).

## Obtenir l'APK
1. Pousse ce dossier sur GitHub.
2. Onglet **Actions**, ouvre la dernière exécution de **Build APK**.
3. Dans **Summary**, tout en bas, section **Artifacts** : télécharge `WorkshopDL-debug-apk`.
