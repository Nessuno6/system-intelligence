# System Intelligence

A unified, privacy-first on-device indexing service for Android (One UI 9 design) that indexes your photos, videos, documents, files, apps, contacts, notifications, and calendar events **strictly while charging at night**, accelerated by **Qualcomm Hexagon** and **MediaTek APU** NPUs via AICore (`EmbeddingGemma`), and exposes a shared cross-app search API guarded by a custom runtime permission: **`Access indexed files`**.

## Key Features
- **Custom Runtime Permission (`Access indexed files`):**
  `com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES` (`protectionLevel="dangerous"`) plus an in-app **Connected Apps** manager where you can view query counts and revoke/re-allow any app at any time.
- **Charging & Nighttime-Only Indexing:**
  Scheduled with `WorkManager` (`requiresCharging = true`, `requiresDeviceIdle = true`) + a configurable night window (default `22:00 – 07:00`). Immediately pauses and checkpoints if unplugged mid-run. Includes a manual override button for testing.
- **Qualcomm Hexagon & MediaTek APU NPU Acceleration:**
  Uses on-device **ML Kit GenAI Embeddings (`EmbeddingGemma`)** via AICore for multimodal (image + text) semantic vectors, combined with SQLite **FTS5 BM25** hybrid search and on-device **ML Kit OCR**. Automatically falls back to FTS5 if AICore is unavailable.
- **Unified Sources:**
  - **Photos & Videos:** MediaStore, EXIF GPS & camera metadata, on-device OCR text, multimodal NPU embeddings.
  - **Files & Documents:** PDFs, Markdown, plain text, code, and Office XML (`.docx`, `.pptx`, `.xlsx`).
  - **Apps & Contacts:** Installed launchable apps, phone numbers, and email addresses.
  - **Notifications & Calendar:** Optional `NotificationListenerService` capture + `CalendarContract` events.
- **In-App Auto-Updates:**
  Checks GitHub Releases every 24 hours via `WorkManager` (plus manual check in Settings), downloads the release APK, and installs via `FileProvider`.

## Client App Integration (Wayfinder, Spotlight, Photo Guesser, etc.)

1. Request the custom permission in your client app's `AndroidManifest.xml`:
```xml
<uses-permission android:name="com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES" />
```

2. Request it at runtime just like any Android dangerous permission, then query the `ContentProvider`:
```kotlin
val uri = Uri.parse("content://com.nessuno6.systemintelligence.provider/search")
    .buildUpon()
    .appendQueryParameter("q", "passport")
    .appendQueryParameter("semantic", "true")
    .appendQueryParameter("limit", "30")
    .build()

context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
    // Columns: id, type, title, subtitle, body_text, tags, uri, mime_type,
    //          path, size_bytes, timestamp_ms, lat, lng, score, match_source
}
```

Available endpoints:
- `content://com.nessuno6.systemintelligence.provider/items?type=PHOTO&limit=50`
- `content://com.nessuno6.systemintelligence.provider/search?q=...&type=...&semantic=true&limit=30`
- `content://com.nessuno6.systemintelligence.provider/photos?limit=100`
- `content://com.nessuno6.systemintelligence.provider/stats`

## Terms Notice
On-device semantic embeddings use the ML Kit GenAI Embeddings API, which is subject to the [ML Kit GenAI API Additional Terms of Service](https://developers.google.com/ml-kit/genai-terms).
