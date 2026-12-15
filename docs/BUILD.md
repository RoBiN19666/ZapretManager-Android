# Сборка

## Что нужно

| Компонент | Версия | Зачем |
| --- | --- | --- |
| JDK | 17 | Gradle, AGP, keytool |
| Gradle | 9.9.4 (wrapper) | сборка; запускается через `gradlew` |
| Android SDK Platform | 37.2 | `compileSdk` |
| Android Build-Tools | 36.0.0 | aapt2, d8 |
| Android NDK | 27.0.12077973 | byedpi (C), tun2socks (C), Go-рантайм |
| CMake | 3.22.1 | сборка `libzapretnative.so` |
| Go | 1.26.0+ | сборка `libtgwsproxy.so` и `libsingbox.so` |
| Git | любая | сабмодули |

## Клонирование

```bash
git clone --recursive https://github.com/RoBiN19666/ZapretManager-Android.git
cd ZapretManager-Android
# если клонировали без --recursive:
git submodule update --init --recursive
```

Сабмодули:

| Путь | Репозиторий | Что даёт |
| --- | --- | --- |
| `app/src/main/cpp/byedpi` | hufrea/byedpi | desync-движок |
| `app/src/main/jni/hev-socks5-tunnel` | heiher/hev-socks5-tunnel | tun2socks (с вложенными подмодулями lwip/yaml/task-system) |
| `third_party/tgwsproxy` | Regstar2/tg-ws-proxy-android | Go-рантайм Telegram-прокси |

## Порядок сборки

1. **Go-рантаймы** (собираются один раз и при обновлении исходников):

   ```powershell
   # Windows
   $env:ANDROID_SDK_ROOT = "C:\Android\Sdk"
   .\scripts\build-tgws.ps1
   ```

   ```bash
   # Linux / CI
   export ANDROID_SDK_ROOT="$ANDROID_HOME"
   bash scripts/build-tgws.sh
   ```

   Итог: `app/src/main/jniLibs/arm64-v8a/libtgwsproxy.so` и `.../armeabi-v7a/...`.

   ```powershell
   # Windows
   .\scripts\build-singbox.ps1
   ```

   ```bash
   # Linux / CI
   bash scripts/build-singbox.sh
   ```

   Скрипт клонирует sing-box v1.14.8 в `build/singbox-src`, проверяет commit и
   собирает `app/build/singboxLibs/{arm64-v8a,armeabi-v7a}/libsingbox.so`.
   Готовая библиотека в git не хранится.

2. **APK** — Gradle сам вызывает CMake (byedpi) и ndk-build (tun2socks):

   ```bash
   ./gradlew :app:assembleDebug
   ./gradlew :app:assembleRelease -PappVersionName=2.0.0 -PappVersionCode=200
   ```

   Готовые файлы: `app/build/outputs/apk/{debug,release}/`. Сборка идёт **по ABI**:

   * `app-arm64-v8a-release-unsigned.apk`
   * `app-armeabi-v7a-release-unsigned.apk`
   * `app-universal-release-unsigned.apk` — оба комплекта нативных библиотек

   Точные размеры зависят от версии sing-box и Go; актуальные значения смотрите
   в описании конкретного GitHub Release. Обе ABI получают ядро VPN.

   ABI-сплиты включены в `app/build.gradle.kts` (`splits { abi { … } }`). CI подписывает
   все три и публикует как `ZapretManager-Android-<abi>-v<версия>.apk` с отдельными
   `.sha256` и общим `SHA256SUMS.txt`; приложение выбирает нужный файл само по
   `Build.SUPPORTED_ABIS`.

## CI и релизы

Сборка запускается **не на каждый коммит**, а только когда нужен релиз:

1. **Ручной запуск** — GitHub → Actions → **Android CI** → *Run workflow* → при желании указать
   версию (пусто — из `version.txt`). То же из консоли:

   ```powershell
   .\scripts\release.ps1                 # версия из version.txt
   .\scripts\release.ps1 -Version 1.1.0  # конкретная версия
   ```

2. **Тег** — `git tag v1.1.0 && git push origin v1.1.0`.

Что делает workflow:

* запускает unit-тесты, `lintDebug` и пробную `assembleRelease` (без публикации);
* собирает `libtgwsproxy.so` и release APK с версией из `version.txt` и
  `versionCode` из `version-code.txt`;
* в отдельном release-job готовит публикуемый APK и контрольные суммы
  (`*.apk.sha256`, `SHA256SUMS.txt`) и проверяет их;
* публикует GitHub Release, **текст которого берётся из раздела `## <версия>` в
  [CHANGELOG.md](../CHANGELOG.md)** — поэтому перед релизом допишите туда, что изменилось;
* при ручном запуске поднимает patch-версию в `version.txt` и `version-code.txt`
  (коммит `[skip ci]`), чтобы следующий релиз не совпал с предыдущим.

Обычные коммиты и pull request-ы проверяются отдельным workflow **Check**
(`.github/workflows/check.yml`): он собирает Go-рантаймы, устанавливает
SDK/NDK и запускает `:app:testDebugUnitTest :app:lintDebug :app:assembleRelease`,
ничего не публикуя.

`.github/workflows/upstream.yml` по-прежнему раз в неделю подтягивает сабмодули из upstream —
но это только коммит в репозиторий, релиз после него не собирается автоматически.

## Частые проблемы

| Симптом | Решение |
| --- | --- |
| `Сабмодуль hev-socks5-tunnel не инициализирован` | `git submodule update --init --recursive` |
| `NDK ... не найден` | `sdkmanager "ndk;27.0.12077973"` и `local.properties` с `sdk.dir` |
| `Go не найден` | Установите Go 1.26.0+, либо `.\scripts\build-tgws.ps1 -GoExe C:\Go\bin\go.exe` |
| `Не собрана libsingbox.so` | Выполните `scripts/build-singbox.*`; нужен Go 1.26.0+ и сеть для загрузки исходника |
| `Неверная архитектура ELF` | Не совпали ABI/API при сборке Go: проверьте `$ANDROID_NDK_ROOT` |
| `UnsatisfiedLinkError: dlopen failed: libtgwsproxy.so` | Go-рантайм не собрался или не попал в `jniLibs`: выполните `scripts/build-tgws.*` и проверьте, что файл 16 КБ-выровнен |
| `Не инициализированы сабмодули` | `git submodule update --init --recursive` (Gradle сам скажет, каких файлов не хватает) |
| В debug-сборке Telegram пишет «Go-рантайм недоступен» | `libtgwsproxy.so` не собрана: Gradle предупреждает об этом при сборке, выполните `scripts/build-tgws.*` |
| Android 15+: предупреждение о 16 КБ страницах | В CMake/ndk-build уже задано `-Wl,-z,max-page-size=16384` |

## Скриншоты с эмулятора

В релизных APK только `arm64-v8a` и `armeabi-v7a`, а образы эмулятора обычно `x86_64`.
Чтобы снять скриншоты с работающего приложения, временно добавьте ABI:

```kotlin
// app/build.gradle.kts, внутри defaultConfig и splits
abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
include("arm64-v8a", "armeabi-v7a", "x86_64")
```

Дальше:

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
adb shell cmd uimode night yes                       # тёмная тема
adb shell cmd locale set-app-locales <pkg> --locales ru-RU
adb shell am start -n <pkg>/io.github.robin19666.zapretmanager.ui.MainActivity
adb exec-out screencap -p > shot.png
```

Go-библиотека Telegram-прокси для `x86_64` не собирается, поэтому на эмуляторе прокси
не запустится — для снимков экранов это не мешает. После съёмки ABI нужно вернуть:
в релизе лишний APK не нужен.
