# GURU3 Phonebook for Android

Unofficial native Android client for the public [EVENTPHONE GURU3 phonebook](https://guru3.eventphone.de/event.php/phonebook).

> ## Disclaimer
>
> This is an **unofficial, independent project**. It is **not affiliated with, sponsored by, or endorsed by EVENTPHONE or GURU3**. The official website is [guru3.eventphone.de](https://guru3.eventphone.de/); use it for authoritative information, registration and account management.
>
> **LLM disclosure:** This project was created entirely with the assistance of large language models (LLMs). Review the code before relying on it in production or security-sensitive environments. It is provided without warranty under the MIT License.

## Screenshots

<p align="center">
  <img src="screenshots/search-light.png" alt="Phonebook search in light theme" width="260">
  <img src="screenshots/search-dark.png" alt="Phonebook search in dark theme" width="260">
</p>

## Features

- Search the public phonebook by name, extension or location.
- Save exact search pages for offline use, with manual and optional daily refresh while the app is open.
- Optional full public phonebook download and incremental updates via official CardDAV; cached data is removed when its event is no longer available.
- Favorites with manual long-press ordering, optional favorite groups, natural extension/name sorting with a default-sort option, pagination and tap-to-dial / copy / SIP-app actions.
- Dynamic event selector that keeps each event’s cached pages, downloaded phonebook and favorites separate; read-only “My extensions” for signed-in accounts.
- Public phonebook, favorites, downloads and event switching stay available while signed in.
- English, German and Dutch interface.
- Light and dark themes; Android 8.0 or newer.

## Install and build

Download the signed APK from GitHub Releases, or build locally with JDK 17, Android SDK Platform 36 and Build Tools 36.0.0:

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
./gradlew connectedDebugAndroidTest
./gradlew assembleRelease
```

Signing uses `GURU3_KEYSTORE` and `GURU3_STORE_PASSWORD` from the environment; keystore alias is `guru3`. Without these variables, release builds are unsigned. Keep signing material outside Git.

GitHub Actions builds debug and release APKs, runs lint, JVM tests and Android emulator tests, and publishes a signed GitHub Release for `v*` tags when `ANDROID_KEYSTORE_BASE64` and `ANDROID_KEYSTORE_PASSWORD` repository secrets are configured.

See [README details moved into the implementation plan](IMPLEMENTATION-PLAN.md) and [UI design](UI-DESIGN.md) for behavior, cache limits, permissions and verification notes.

## License

[MIT](LICENSE) © 2026 GURU3 Phonebook contributors.
