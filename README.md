# Offline Picker Search

**Offline OCR & content search inside the native Android System Photo Picker** — built with Jetpack Compose (Material 3), ML Kit Text Recognition & Image Labeling, SQLite FTS4, WorkManager, and Android's `CloudMediaProvider` API.

> **Looking for full natural-language visual search (MobileCLIP-S0)?** Try the companion app **[Semantic Picker Search](https://github.com/Xiaon67/semantic-picker-search)** (`com.khronos.semanticpickersearch`), which embeds photos and free-form text queries locally with MobileCLIP-S0 ONNX + OCR. Both apps use separate package names and icons and can be installed side by side.

---

## Why I Built This

On several Android 13–16 devices (including Xiaomi HyperOS), the modern Android Photo Picker (`com.google.android.photopicker`) has two frustrating gaps:

1. **Photo Picker Settings crash & missing search:** Many OEM builds ship with `mediaprovider/allowed_cloud_providers` set to empty (`""`). `MediaProviderGoogle` then disables `PhotoPickerSettingsActivity` while `com.google.android.photopicker` still shows **⋮ → Settings**, crashing with `ActivityNotFoundException` (`android.provider.action.PICK_IMAGES_SETTINGS`).
2. **No offline search in the System Photo Picker:** On-device local search (`DefaultSearchMediaService`) requires an OEM-overlaid `config_default_search_media_service_package` (and in `MediaProviderGoogle` is gated to `SDK_INT >= 37`), while Google Photos' `CloudMediaProvider` often reports `isSearchEnabled=false` depending on server-side flags — and requires relying on cloud-backed-up media.

While inspecting `MediaProviderGoogle`'s `SearchResultsDatabaseUtil` and `SearchLocalMediaSubQuery`, I realized a user-installed app can implement `android.content.action.CLOUD_MEDIA_PROVIDER` completely offline:
- Advertise `Capabilities.setSearchEnabled(true)` so the **Search** bar appears directly inside the native Android System Photo Picker across all apps (X, WhatsApp, Chrome, etc.).
- Return an empty cursor in `onQueryMedia()` so it **never duplicates** your local photos in the main gallery grid.
- Index local images completely on-device using OCR + object/scene labeling into SQLite FTS4.
- Return matching `MEDIA_STORE_URI` rows in `onSearchMedia()`, which `MediaProvider` joins directly back to your on-device `MediaStore` photos.

Nothing leaves your phone, and you get fast text + object search inside the system picker of every app.

---

## Features

- **Native System Photo Picker Integration:** Search inside the standard Android Photo Picker across any app that opens it.
- **100% Offline OCR & Content Tagging:**
  - **ML Kit Text Recognition** extracts text from screenshots, documents, notes, receipts, and signs.
  - **ML Kit Image Labeling** tags objects, scenes, and concepts.
- **Fast & Efficient Indexing:**
  - 4x parallel worker pool (`MediaIndexer`).
  - Hardware-subsampled upright thumbnails via `ContentResolver.loadThumbnail()` with fallback scaled decoding (`<= 960px`).
  - Batched compiled SQLite statements + **FTS4** full-text search + live speed/ETA reporting.
- **Auto-Index New Images:** Optional background toggle using `WorkManager` `ContentUriTrigger` on `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` plus a 6-hour periodic fallback and app-resume incremental sync.
- **Jetpack Compose Material 3 UI:** Dynamic color theming, instant in-app search preview, filter chips (`All`, `Text (OCR)`, `Objects & Scenes`), popular tag chips, and a detail bottom sheet with copyable OCR text.

---

## How to Use It

### 1. Install & Index
1. Download the universal APK from the [Releases](../../releases) page and install it on an **Android 13+ (API 33+)** device.
2. Open **Offline Picker Search** and tap **Grant Photo Access** (and allow notifications if you want background indexing progress).
3. Tap **Start Index** to scan your existing photos (newest images and screenshots are indexed first).
4. *(Optional)* Toggle **Auto-index new images** ON so newly saved photos and screenshots are indexed automatically in the background.

### 2. Enable in the System Photo Picker (One-Time ADB Setup)
Android's `MediaProvider` only shows `CloudMediaProvider` apps that are present in `mediaprovider/allowed_cloud_providers`. Connect your phone via USB Debugging and run:

```bash
# Allowlist Offline Picker Search (keep com.google.android.apps.photos if you also want Google Photos available)
adb shell device_config put mediaprovider cloud_media_feature_enabled true
adb shell device_config put mediaprovider allowed_cloud_providers com.khronos.pickersearch,com.google.android.apps.photos
```

*(If your device's GMS/Phenotype background sync resets `device_config` flags, you can also lock test/user overrides with `adb shell cmd device_config set_sync_disabled_for_tests persistent`.)*

### 3. Select the Provider & Search
1. Tap **Open Cloud Media Settings** inside **Offline Picker Search** (or open any app's Photo Picker and tap **⋮ → Settings**).
2. Select **Offline Picker Search**.
3. Reopen the System Photo Picker in any app — the **Search** bar will appear at the top. Search by words inside screenshots/documents, detected objects/scenes, folder names, or filenames.

---

## Trade-offs & Notes

- **One active Cloud Media app at a time:** Android's Photo Picker settings allow one selected `CloudMediaProvider` at a time. While **Offline Picker Search** is active, all on-device photos remain visible and searchable, while cloud-only (not downloaded) Google Photos items won't appear until you switch back to Google Photos in Settings.
- **Initial scan time:** First-time indexing scans all device images locally; new images added afterward are indexed incrementally in seconds.

---

## Build from Source

### Prerequisites
- JDK 17
- Android SDK (compileSdk 36, minSdk 33)

### Build Universal APK
```bash
git clone https://github.com/Xiaon67/offline-picker-search.git
cd offline-picker-search
./gradlew assembleDebug
```

To build a signed release APK, create `keystore.properties` in the project root:
```properties
storeFile=path/to/your-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```
Then run:
```bash
./gradlew assembleRelease
```

---

## Tech Stack
- **UI:** Kotlin, Jetpack Compose, Material 3, Coil
- **ML / Indexing:** Google ML Kit Text Recognition (`16.0.1`) & Image Labeling (`17.0.9`)
- **Storage & Search:** Android SQLite + FTS4 (`unicode61` tokenizer)
- **Background Work:** AndroidX WorkManager (`ContentUriTrigger` + Foreground Service)
- **System Integration:** `android.provider.CloudMediaProvider`

## Companion Semantic Version

If you want to search using free-form natural-language descriptions (beyond ML Kit's fixed label set), check out the companion repo **[Semantic Picker Search](https://github.com/Xiaon67/semantic-picker-search)** (`com.khronos.semanticpickersearch`), powered by **MobileCLIP-S0 ONNX + ML Kit OCR** (~280 MB universal APK vs ~129 MB for this lighter ML Kit version).

---

## License
[MIT](LICENSE)
