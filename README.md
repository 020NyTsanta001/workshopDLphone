# WorkshopDL (prototype)

App Android perso pour récupérer des mods du Steam Workshop sans passer par un PC.

## Ce que fait cette version de test
1. Lit les infos d'un mod (titre, jeu, taille) via l'API publique de Steam.
2. Télécharge le fichier si le mod a un lien direct (`file_url`), vers l'emplacement choisi.
3. Teste la connexion anonyme aux serveurs Steam avec JavaSteam, pour vérifier que l'approche marche sur Android.

Les mods de type depot (la majorité des gros jeux) seront gérés à l'étape suivante.

## Obtenir l'APK
1. Crée un dépôt GitHub et pousse ce dossier sur la branche `main`.
2. Onglet **Actions**, workflow **Build APK**, ouvre la dernière exécution.
3. Télécharge l'artifact `WorkshopDL-debug-apk`, dézippe-le, installe `app-debug.apk` sur le téléphone.
