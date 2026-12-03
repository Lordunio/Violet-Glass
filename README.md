# Violet Glass Launcher

Android launcher with configurable home screens, a glass theme, app categories, widgets and an optional animated desktop companion. Choose Polish or English in Launcher settings → App language.

- Customize the app grid, dock, folders, gestures and icon packs.
- Open the app drawer with a swipe up and close it with a swipe down from the top of the list.
- Add a Home Assistant dashboard in a separate panel. Set your server address and view in launcher settings.
- Use the phone as an optional Home Assistant Assist satellite. A local wake phrase starts the conversation, and a tap on the companion's status bubble stops it.
- Enable the companion and wallpaper effects independently. Notification badges and the companion envelope use Android notification access when the user grants it.
- Export layout and preferences as JSON. Restored Android widgets need to be bound again.

## Instalacja i pierwsze uruchomienie

1. Pobierz podpisany plik APK z [najnowszego wydania na GitHubie](https://github.com/Lordunio/Violet-Glass/releases/latest). Violet Glass wymaga Androida 12 lub nowszego.
2. Otwórz APK. Jeśli Android zapyta o zgodę na instalację z tego źródła, zezwól aplikacji, z której otwierasz plik.
3. W ustawieniach Androida wybierz **Aplikacje → Aplikacje domyślne → Aplikacja ekranu głównego → Violet Glass**. Nazwa pozycji może się różnić zależnie od telefonu.
4. Uszczypnij pulpit dwoma palcami, żeby otworzyć jego opcje. Gest działa też na ikonach, folderach, docku i widżetach. Przesuń w górę, żeby wyświetlić wszystkie aplikacje.

APK z GitHuba aktualizuje wcześniejsze wydania z GitHuba. Jeśli instalator zgłosi inny podpis, anuluj instalację. Przed zmianą kanału z kompilacji `local` wyeksportuj układ i ustawienia z launchera. Po przywróceniu kopii Android może poprosić o ponowne dodanie widżetów, a połączenie z Home Assistant wymaga ponownego ustawienia.

### Home Assistant i asystent głosowy

- W **Ustawienia launchera → Home Assistant** wpisz adres swojego serwera i ścieżkę widoku, a następnie włącz panel. W ustawieniach możesz podać lokalny adres i zdalny adres HTTPS.
- Żeby użyć głosu, otwórz **Aktywacja głosowa**, przyznaj dostęp do mikrofonu i włącz funkcję. W Home Assistant dodaj **Wyoming Protocol**, podając lokalny adres IP telefonu oraz port **10700**. Telefon i Home Assistant muszą móc się ze sobą połączyć po sieci lokalnej. Profil Assist i głos odpowiedzi wybiera się w Home Assistant.
- Do wyboru są **Hey Jarvis**, **Okay Nabu** oraz własna polska fraza. Aby zapisać np. **Hej Stefan**, wyłącz aktywację na czas konfiguracji, wpisz frazę i wybierz **Użyj własnego hasła**. Pierwsze użycie pobiera ok. 50 MB. Dźwięk hasła jest analizowany na telefonie, a polecenie wysyłane do Home Assistant po wybudzeniu. Dotknięcie dymka zatrzymuje bieżącą rozmowę.

## Screenshots

<p>
  <img src="fastlane/metadata/android/pl-PL/images/phoneScreenshots/1.png" alt="Home screen with the pixel fox" width="190">
  <img src="fastlane/metadata/android/pl-PL/images/phoneScreenshots/2.png" alt="Open Tools folder" width="190">
  <img src="fastlane/metadata/android/pl-PL/images/phoneScreenshots/3.png" alt="Liquid Glass app drawer" width="190">
  <img src="fastlane/metadata/android/pl-PL/images/phoneScreenshots/4.png" alt="Fly Hunter in-game panel" width="190">
</p>

## Build from source

Use OpenJDK 17 or newer, Android SDK Platform 37, NDK 28.2.13676358, CMake 3.22.1 and the checked Gradle wrapper. The app requires Android 12 (API 31) or newer. Set `ANDROID_HOME` to your SDK installation.

```sh
./gradlew :app:testStandardDebugUnitTest :app:assembleStandardRelease
./gradlew :app:testFdroidDebugUnitTest :app:assembleFdroidRelease
```

The `standard` variant has an optional experimental Google Discover integration that needs the installed Google app and may need the separate AIDL Bridge. The `fdroid` variant omits Discover. Release tasks generate unsigned APKs. Debug builds for local testing are available with `:app:assembleStandardDebug` and `:app:assembleFdroidDebug`.

## Privacy and setup

Home Assistant is disabled by default and connects to the server you configure. Wake-word detection runs locally. The selected Home Assistant Assist pipeline determines how commands and responses are processed. Notification indicators process Android metadata locally. The backup contains the launcher layout, preferences and selected notification source packages. It leaves the Home Assistant address and session, notification contents and wallpaper image on the device.

To set up the launcher, install a signed build and select Violet Glass as your default Home app in Android settings.

## License

Violet Glass is available under the [Apache License 2.0](LICENSE).
