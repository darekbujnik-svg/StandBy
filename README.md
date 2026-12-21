# StandBy – budowanie .apk

Źródło aplikacji: `src/index.html`. Katalog `www/` jest generowany (`npm run build:web`):
Tailwind i fonty są wbudowane lokalnie, więc aplikacja działa offline.
Pogoda i kursy są cache'owane i odświeżają się po powrocie internetu.

## GitHub Actions
Actions -> "Build APK" -> Run workflow -> pobierz artefakt `StandBy-apk` (app-debug.apk).

## Lokalnie (Node 20+, JDK 17, Android SDK)
    npm install
    npm run build:web
    npx cap add android
    # dodaj w android/app/src/main/AndroidManifest.xml:
    #   <uses-permission android:name="android.permission.CAMERA" />
    npx cap sync android
    cd android && ./gradlew assembleDebug
