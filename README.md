<div align="center">

<img src="docs/assets/hero-banner.svg" alt="Offline Picker Search Hero Banner" width="100%"/>

<br/><br/>

[![Showcase Site](https://img.shields.io/badge/Live_Showcase-Custom_CSS_Page-3b82f6?style=for-the-badge&logo=googlechrome&logoColor=white)](https://xiaon67.github.io/offline-picker-search/)
[![Download Universal APK](https://img.shields.io/badge/Download_APK-v1.0.0_(128.6_MiB)-0891b2?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Xiaon67/offline-picker-search/releases/latest)
[![Semantic Upgrade](https://img.shields.io/badge/Semantic_CLIP_App-MobileCLIP--S0-10b981?style=for-the-badge&logo=github&logoColor=white)](https://github.com/Xiaon67/semantic-picker-search)
[![License: MIT](https://img.shields.io/badge/License-MIT-818cf8?style=for-the-badge)](LICENSE)

<br/>

**Lightweight 100% offline OCR & object-tag search inside the native Android System Photo Picker** — *54% smaller than MobileCLIP-S0, powered by ML Kit + SQLite FTS4 + Jetpack Compose Material 3.*

> **Want free-form natural-language visual search (MobileCLIP-S0)?** Check out the companion app **[Semantic Picker Search](https://github.com/Xiaon67/semantic-picker-search)** (`com.khronos.semanticpickersearch`). Both apps install cleanly side by side.

</div>

---

## Live Screenshots

<div align="center">

| Index Dashboard (`13,220` Photos) | Android Cloud Media Settings |
| :---: | :---: |
| <img src="docs/assets/screen-dashboard.png" width="270" alt="Offline Picker Search Dashboard"/> | <img src="docs/assets/screen-cloud-settings.png" width="270" alt="Android Cloud Media Settings"/> |

</div>

---

## Measured Coverage & Footprint

<div align="center">
  <img src="docs/assets/library-stats-chart.svg" alt="Offline Picker Search Library Stats Chart" width="100%"/>
</div>

---

## Architecture

<div align="center">
  <img src="docs/assets/architecture-flow.svg" alt="Offline Picker Search Architecture Flow" width="100%"/>
</div>

---

## Why I Built This

On several Android 13–16 devices (including Xiaomi HyperOS), the modern Android Photo Picker (`com.google.android.photopicker`) has two frustrating gaps:

1. **Photo Picker Settings crash & missing search:** Many OEM builds ship with `mediaprovider/allowed_cloud_providers` set to empty (`""`). `MediaProviderGoogle` then disables `PhotoPickerSettingsActivity` while `com.google.android.photopicker` still shows **⋮ → Settings**, crashing with `ActivityNotFoundException` (`android.provider.action.PICK_IMAGES_SETTINGS`).
2. **No offline search in the System Photo Picker:** On-device local search (`DefaultSearchMediaService`) requires an OEM-overlaid `config_default_search_media_service_package` (and in `MediaProviderGoogle` is gated to `SDK_INT >= 37`), while Google Photos relies on cloud backups and server-side flags.

Implementing `android.content.action.CLOUD_MEDIA_PROVIDER` completely offline solves both:
- Advertise `Capabilities.setSearchEnabled(true)` so the **Search** bar appears directly inside the native Android System Photo Picker across all apps (X, WhatsApp, Chrome, etc.).
- Return an empty cursor in `onQueryMedia()` so it **never duplicates** your local photos in the main gallery grid.
- Index local images completely on-device using **ML Kit OCR** + **ML Kit Image Labeling** into SQLite FTS4.
- Return matching `MEDIA_STORE_URI` rows in `onSearchMedia()`, joining directly back to your local `MediaStore` photos.

---

## Features

- **Native System Photo Picker Integration:** Works across any app invoking the Android Photo Picker.
- **100% Offline OCR & Content Tagging:** ML Kit Text Recognition (`16.0.1`) + Image Labeling (`17.0.9`).
- **Fast 4x Worker Indexing:** Hardware-subsampled upright thumbnails via `ContentResolver.loadThumbnail()` with EXIF fallback and batched SQLite FTS4 writes.
- **Auto-Index New Images:** Background `WorkManager` `ContentUriTrigger` on `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` + 6-hour periodic fallback + resume sync.
- **Jetpack Compose Material 3 UI:** Dynamic theming, instant in-app search preview, filter chips (`All`, `Text (OCR)`, `Objects & Scenes`), popular tag chips, and copyable OCR sheet.

---

## How to Use It

1. **Install & Index:** Download `OfflinePickerSearch-v1.0.0-universal.apk` from [Releases](../../releases), grant Photo Access, and tap **Start Index**.
2. **One-Time ADB Setup:** Allowlist the provider in `MediaProvider`:
   ```bash
   adb shell device_config put mediaprovider cloud_media_feature_enabled true
   adb shell device_config put mediaprovider allowed_cloud_providers com.khronos.pickersearch,com.khronos.semanticpickersearch,com.google.android.apps.photos
   ```
   *(If GMS background sync resets `device_config` flags, lock overrides with `adb shell cmd device_config set_sync_disabled_for_tests persistent`.)*
3. **Select Provider & Search:** Tap **Open Cloud Media Settings** inside the app (or **⋮ → Settings** in the Photo Picker), pick **Offline Picker Search**, and search inside any app's System Photo Picker.

---

<details>
<summary><strong>Build from Source &amp; Tech Stack</strong></summary>

### Prerequisites
- JDK 17
- Android SDK (`compileSdk 36`, `minSdk 33`)

```bash
git clone https://github.com/Xiaon67/offline-picker-search.git
cd offline-picker-search
./gradlew assembleDebug
```

To build a signed release APK, create `keystore.properties` in the project root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) and run `./gradlew assembleRelease`.

### Tech Stack
- **UI:** Kotlin, Jetpack Compose, Material 3, Coil
- **ML / Indexing:** Google ML Kit Text Recognition (`16.0.1`) & Image Labeling (`17.0.9`)
- **Storage & Search:** Android SQLite + FTS4 (`unicode61` tokenizer)
- **Background Work:** AndroidX WorkManager (`ContentUriTrigger` + Foreground Service)
- **System Integration:** `android.provider.CloudMediaProvider`

</details>

## Companion Semantic Version
If you want free-form natural-language visual search beyond fixed object tags, check out **[Semantic Picker Search](https://github.com/Xiaon67/semantic-picker-search)** (`com.khronos.semanticpickersearch`), powered by **MobileCLIP-S0 ONNX + ML Kit OCR** (`280.5 MiB` universal APK vs `128.6 MiB` for this lighter ML Kit version).

## License
[MIT](LICENSE)
