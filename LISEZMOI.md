# Fast Home : un launcher style Apple TV (Android TV / Google TV)

Pas encore compilé ni testé. Si la compilation échoue, envoyez le message d'erreur.

## 1. Obtenir l'APK avec GitHub (rien à installer)
1. Créez un compte GitHub gratuit, puis un nouveau dépôt.
2. Sur un ordinateur, décompressez le zip. Dans le dépôt : Add file > Upload files, glissez tout le CONTENU du dossier FastHome, puis Commit.
3. Vérifiez que le dossier `.github` est présent (il est caché sur l'ordinateur). Sinon : Add file > Create new file, nommez-le `.github/workflows/build.yml` et collez-y le contenu du fichier.
4. Onglet Actions > Build APK (bouton Run workflow au besoin). Après la coche verte, téléchargez FastHome-APK : il contient app-release.apk.

Autre option : ouvrir le dossier dans Android Studio, choisir la variante "release", puis Build APK.

## 2. Installer sur la télé
1. Paramètres > Système > À propos : appuyez 7 fois sur le numéro de build.
2. Dans les options pour les développeurs, activez le débogage USB (ou sans fil).
3. Avec les "platform-tools" d'Android sur l'ordinateur (même réseau Wi-Fi) :

       adb connect IP_DE_LA_TELE:5555
       adb install app-release.apk

4. Ouvrez "Fast Home" dans la liste des applications et essayez-le AVANT l'étape 3.

## 3. En faire l'écran d'accueil (Google TV)

       adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx

Pour revenir en arrière :

       adb shell pm enable com.google.android.apps.tv.launcherx

Si ce paquet n'existe pas, cherchez le bon nom avec `adb shell pm list packages launcher`.
Sans l'accueil Google, ses recommandations ne sont plus disponibles.

## Utilisation
- OK : ouvrir. OK maintenu : infos de l'application (vider le cache, désinstaller).
- Retour : revenir à la première application. Engrenage : paramètres.
- Les entrées HDMI ne sont pas dans ce launcher : utilisez la touche Source de la télécommande.

## Si la télé rame
Dans `Tiles.kt`, mettez `const val FANCY = false` (retire l'inclinaison, le reflet et les ombres).
