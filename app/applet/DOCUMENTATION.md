# 📑 Smart Clip Manager — Complete All-In-One Master Documentation

---

## 📋 Executive Summary

**Smart Clip Manager** is a production-grade, privacy-first Android system overlay and productivity clipboard suite built natively using **Kotlin**, **Jetpack Compose**, **Room Database**, and **Android WindowManager System Overlay**. 

The app operates as a floating, multi-tasking edge tool that runs over any Android application, capturing copied text seamlessly, organizing snippets with automatic categorization, and offering a rich suite of **30+ offline smart text transformation tools**, offline vector QR code generation, prompt template libraries, and custom snippet management.

---

# 1. Product Requirements Document (PRD)

## 1.1 Product Vision & Strategic Goals
To provide a zero-friction, context-aware, privacy-focused productivity tool on Android that allows users to access, organize, clean, transform, and share copied snippets across any app without leaving their active screen or interrupting their workflow.

## 1.2 User Personas & Target Audience

1. **Developers & Software Engineers**:
   * Need instant extraction of code blocks from Markdown notes or chat responses.
   * Require offline JSON formatting and minification.
   * Use case-converting utilities (`camelCase`, `snake_case`, `kebab-case`, `URL Slug`).
   * Need quick extraction of URLs, email addresses, and phone numbers from logs or messages.

2. **Content Creators & Digital Marketers**:
   * Require URL cleaning to strip tracking parameters (`utm_source`, `fbclid`, `gclid`, `ref`, etc.) before sharing links.
   * Need word count, character count, and estimated reading time statistics.
   * Use smart text enhancement tools (Professional Tone, Bullet Points, Summarizer, Emoji Booster).

3. **Daily Power Users & Business Professionals**:
   * Desire a persistent floating edge handle to open clipboard history instantly from any application.
   * Need offline QR Code generation for sharing links or text to nearby devices without internet.
   * Use pre-saved prompt templates for quick messaging and workflow automation.

## 1.3 Feature Requirements Matrix

| Module | Feature | Implementation Detail | Offline Status |
| :--- | :--- | :--- | :--- |
| **System Overlay** | **Edge Drag Handle** | Draggable floating bar anchored to screen edge with customizable Y-offset, width, height %, and accent color. | ⚡ 100% Offline |
| **System Overlay** | **Slide-out Panel** | Interactive Jetpack Compose drawer window rendered via `WindowManager` (`TYPE_APPLICATION_OVERLAY`). | ⚡ 100% Offline |
| **Clipboard Sync** | **Background & Foreground Reader** | Captures copied text via `OnPrimaryClipChangedListener` in service and `onResume` in `MainActivity`. | ⚡ 100% Offline |
| **Persistence** | **Room SQLite Database** | Offline database storing clip text, timestamp, category, and pinned status with reactive `Flow` updates. | ⚡ 100% Offline |
| **Organization** | **Categories & Search** | Automatic categorization (*Snippet, Link, Email, Phone, Code, Text*) with real-time text query filtering. | ⚡ 100% Offline |
| **Organization** | **Pinning & Snippets** | Ability to pin favorite clips to top and manually create reusable custom text snippets. | ⚡ 100% Offline |
| **Utilities** | **Offline QR Code Generator** | Generates high-density QR code bitmaps locally using embedded ZXing matrix encoding. | ⚡ 100% Offline |
| **Utilities** | **Gallery Saver** | Saves QR code images directly to system Gallery (`Pictures/QRCodes`) via Android `MediaStore`. | ⚡ 100% Offline |
| **Utilities** | **Prompt Templates Library**| Built-in quick template library for developer prompts, email templates, and notes. | ⚡ 100% Offline |
| **Smart Actions** | **30 Text Processors** | Local text transformations including string casing, JSON format/minify, Markdown extraction, regex extractors, text stats, and action routers. | ⚡ 100% Offline |

---

# 2. Technical Requirements Document (TRD)

## 2.1 Technology Stack

* **Language**: Kotlin 2.2.10
* **UI Framework**: Jetpack Compose (Compose BOM 2024.09.00) + Material Design 3
* **Database**: Room Persistence Library v2.7.0 with KSP (Kotlin Symbol Processing v2.3.5)
* **Asynchronous Runtime**: Kotlin Coroutines (`kotlinx-coroutines-android:1.10.2`) & `StateFlow`
* **Architecture Pattern**: MVVM (Model-View-ViewModel) + Repository Pattern
* **System Service**: Android `Service` (`TYPE_APPLICATION_OVERLAY`) with `WindowManager`
* **QR Engine**: ZXing Matrix Core library
* **Build System**: Gradle 9.1+ with Kotlin DSL (`build.gradle.kts`)

## 2.2 Android Permissions Declarations
```xml
<!-- Internet access for web search, map routing, and optional cloud tools -->
<uses-permission android:name="android.permission.INTERNET" />

<!-- Floating overlay window permission to draw handle and panel over other apps -->
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />

<!-- Foreground service permission to maintain overlay handle lifecycle -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />

<!-- Post notification permission for foreground service notification on Android 13+ -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<!-- Legacy storage permission for QR code saving on Android 9 and lower -->
<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="28" />
```

## 2.3 Local Database Schema (`clips` Table)
```kotlin
@Entity(tableName = "clips")
data class ClipItem(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false,
    val category: String = "Notes" // Options: Snippet, Link, Email, Phone, Code, Notes
)
```

---

# 3. Software Design Document (SDD)

## 3.1 System Architecture Diagram

```
+---------------------------------------------------------------------------------+
|                                 PRESENTATION LAYER                              |
|   +--------------------------+  +------------------------+  +-----------------+   |
|   |       MainActivity       |  |     OverlayService     |  |  QRCodeDialog   |   |
|   | (App Hub & Permissions)  |  | (WindowManager Overlay) |  | (Offline QR UI) |   |
|   +------------+-------------+  +-----------+------------+  +--------+--------+   |
|                |                            |                            |      |
|                +--------------------+-------+----------------------------+      |
|                                     |                                           |
|                                     v                                           |
|   +-------------------------------------------------------------------------+   |
|   |                           ClipboardViewModel                            |   |
|   |         (StateFlow<List<ClipItem>>, ViewModelScope Coroutines)          |   |
|   +-------------------------------------------------------------------------+   |
+---------------------------------------------------------------------------------+
                                      |
                                      v
+---------------------------------------------------------------------------------+
|                                   DATA LAYER                                    |
|   +-------------------+       +--------------------+       +----------------+   |
|   |   ClipRepository  |       |    PrefsManager    |       |  SmartActions  |   |
|   | (Deduplication &  |       | (SharedPreferences |       | (30 Local Text |   |
|   | Room DB Logic)    |       |   StateFlow Keys)  |       |  Processors)   |   |
|   +---------+---------+       +---------+----------+       +-------+--------+   |
|             |                           |                          |            |
|             v                           v                          v            |
|   +-------------------+       +--------------------+       +----------------+   |
|   |      ClipDao      |       | SharedPreferences  |       | Intent Routers |   |
|   |  (SQLite Room DB) |       | (Device Local KV)  |       | (Browser/Dial) |   |
|   +-------------------+       +--------------------+       +----------------+   |
+---------------------------------------------------------------------------------+
```

## 3.2 Key Software Components & Source Files

1. **`ClipApplication.kt`**: Application entry point holding lazy singletons for `AppDatabase`, `ClipRepository`, and `PrefsManager`.
2. **`MainActivity.kt`**: Main configuration hub managing system permissions (`SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS`), starting/stopping the overlay service, searching clips, and syncing clipboard on `onResume`.
3. **`OverlayService.kt`**: Android `Service` running in foreground mode that renders a draggable floating handle on screen edge and manages the slide-out overlay drawer window.
4. **`ComposeOverlayView.kt`**: Custom view wrapping Jetpack Compose `AbstractComposeView` for `WindowManager` layout compatibility.
5. **`ClipboardActivity.kt` (`ClipboardPanel`)**: Core Compose UI rendering the slide-out overlay drawer panel, search bar, clip history cards, category chips, settings panel, and monetization ad slot.
6. **`ClipboardViewModel.kt`**: MVVM ViewModel providing `StateFlow<List<ClipItem>>` streaming and executing DB operations asynchronously.
7. **`SmartActions.kt`**: Comprehensive text processing engine housing 30 local text transformations, casing utilities, JSON formatters, regex extractors, and intent launchers.
8. **`PrefsManager.kt`**: Shared preferences state store exposing reactive Kotlin `StateFlow` primitives for handle width, height, color, Y-offset, and feature toggles.
9. **`data/ClipItem.kt` & `ClipDao.kt`**: Room ORM entities and Data Access Objects for inserting, deleting, pinning, searching, and deduplicating saved clips.
10. **`ui/QRCodeDialog.kt`**: Dialog rendering offline QR matrix bitmaps with direct MediaStore Gallery saving.
11. **`ui/ClipDialogs.kt`**: Dialogs for custom snippet creation and editing existing clips.
12. **`ui/PromptTemplatesDialog.kt`**: Quick template selector dialog for developers and writers.

---

# 4. User Interface Document (UID)

## 4.1 Design Language & Theming
* **Material Design 3**: Utilizes dynamic surface colors, tonal containers, rounded corners (12dp–20dp), and elevated shadows.
* **Edge Floating Handle**: Visual vertical pill indicator anchored to the right edge of the screen. Fully customizable handle color (20+ hex color presets), handle width (2dp–16dp), and height percentage (5%–50% of screen height).
* **Slide-Out Panel Drawer**: Smooth horizontal slide-in animation (`slideInHorizontally`) appearing from the right screen edge with a semi-transparent scrim backdrop.

## 4.2 Interactive UI Elements & Badges
* **Category Badges**:
  * 📋 **Snippet**: Purple background (`#EDE7F6`), text (`#512DA8`)
  * 🔗 **Link**: Blue background (`#E3F2FD`), text (`#1565C0`)
  * ✉️ **Email**: Teal background (`#E0F2F1`), text (`#00695C`)
  * 📞 **Phone**: Orange background (`#FFF3E0`), text (`#E65100`)
  * 💻 **Code**: Dark Purple background (`#F3E5F5`), text (`#6A1B9A`)
  * 📄 **Text**: Neutral Grey background (`#EEEEEE`), text (`#424242`)
* **Clip Card Controls**:
  * Tap to expand/collapse card details.
  * Quick Copy button with haptic feedback.
  * Pin toggle with gold star indicator (`#FFFFB300`).
  * Edit button, Delete button, and QR Code trigger.
  * Context-aware Assist Chips for instant smart actions.

---

# 5. Catalog of 30 Smart Actions & Text Utilities

The app provides **30 built-in Smart Actions** accessible directly from clip item cards:

### 5.1 Local Text Transformation Utilities
1. **Extract Code Block**: Parses Markdown code blocks (` ``` `) and copies clean source code.
2. **Clean Whitespace**: Removes extra spaces, tabs, and duplicate line breaks.
3. **Clean Tracking URL**: Strips tracking parameters (`utm_source`, `fbclid`, `gclid`, `mc_eid`, `ref`, etc.) from links.
4. **Format JSON**: Pretty-prints raw JSON strings with proper indents and formatting.
5. **Minify JSON**: Compresses JSON payloads by removing whitespaces.
6. **Extract Links**: Scans text and extracts all web URLs into a clean list.
7. **Extract Emails**: Scans text and extracts all email addresses.
8. **Extract Phones**: Scans text and extracts phone numbers.
9. **Uppercase**: Converts entire text to UPPERCASE.
10. **Lowercase**: Converts entire text to lowercase.
11. **Title Case**: Capitalizes the first letter of each word.
12. **camelCase**: Converts text to `camelCase` programming identifiers.
13. **snake_case**: Converts text to `snake_case` programming identifiers.
14. **kebab-case**: Converts text to `kebab-case` programming identifiers.
15. **Slugify**: Converts text into clean URL slugs.
16. **Markdown Code**: Wraps text inside Markdown code blocks (` ``` `).
17. **Sort Lines**: Alphabetically sorts multi-line text clips.
18. **Remove Duplicate Lines**: Deduplicates repeated lines while preserving order.
19. **Word & Char Stats**: Shows word count, total characters, characters without spaces, lines, and estimated reading time.

### 5.2 Context-Aware System Intent Launchers
20. **Search Web**: Launches Google Search in default browser.
21. **Open Link**: Opens extracted URL directly in browser.
22. **Email**: Opens default email app with `mailto:` recipient pre-filled.
23. **Call**: Opens phone dialer with phone number pre-filled.
24. **Map**: Opens Google Maps or navigation app for addresses.
25. **Translate**: Opens Google Translate in browser.
26. **Share Text**: Opens native Android Share sheet.

### 5.3 Smart Text Tools (100% Offline Local Rule Processors)
27. **Professional Tone**: Rewrites informal notes into formal emails.
28. **Summarize Highlights**: Extracts key sentences, dates, and deadlines.
29. **Bullet Points**: Converts unstructured notes into bulleted lists.
30. **Emoji Booster**: Enhances engagement by auto-injecting relevant emojis.

---

# 6. Monetization Model & Pro Features Strategy

## 6.1 Feature Tiers & PRO Lock Hierarchy

* **Free Tier Features**:
  * Clipboard history storage and basic searching.
  * Manual clip deletion and copying.
  * Default edge floating handle.

* **PRO Tier Unlocked Features (`isPro = true`)**:
  * **Quick Templates Library**: Pre-built prompt templates for developers, writers, and productivity.
  * **Offline QR Code Generator**: Offline ZXing QR code generator & gallery download.
  * **Advanced Smart Actions**: JSON formatting/minification, URL cleaning, Code extraction, Case converters.
  * **Custom Snippets**: Manual creation and editing of saved snippets.
  * **Full Handle Customization**: Custom colors, width, height, and Y-offset adjustment.

## 6.2 Ad Placement & Setupad Monetization Infrastructure
* **Bottom Banner Ad Container**: Embedded directly into the bottom bar of `ClipboardPanel` (`ClipboardActivity.kt`).
* Non-intrusive design ensuring smooth user interaction without blocking clip cards or controls.

---

# 7. Technical Test Document (TTD)

## 7.1 Automated & Manual Test Matrix

| Test ID | Component / Utility | Input / Trigger | Expected Outcome | Pass Criteria |
| :--- | :--- | :--- | :--- | :--- |
| **TC-01** | `cleanTrackingUrl` | `https://site.com/p?id=5&utm_source=fb` | `https://site.com/p?id=5` | Tracking query stripped |
| **TC-02** | `formatJsonLocal` | `{"a":1,"b":2}` | Indented multi-line JSON | Valid JSON formatting |
| **TC-03** | `toCamelCase` | `"user_first_name"` | `"userFirstName"` | Correct camelCase transform |
| **TC-04** | `extractCodeFromMarkdown` | Markdown text with ```code``` | Clean code extracted | Markdown backticks removed |
| **TC-05** | `QRCodeDialog` | Valid string | Bitmap rendered & saved to Gallery | MediaStore image created |
| **TC-06** | `Room DB Deduplication` | Re-copy existing text | Moves clip to top, updates timestamp | Unique clip count preserved |
| **TC-07** | `Overlay Service` | Toggle overlay ON | Service starts foreground & handle renders | `SYSTEM_ALERT_WINDOW` verified |
| **TC-08** | `Word & Char Stats` | `"Test word count string"` | Words: 4, Chars: 23 | Correct stats toast displayed |

## 7.2 Compilation & Verification Build Command
```bash
# Run standard Gradle build to verify full project compilation
gradle :app:assembleDebug
```

---

# 8. End-User Manual & Operational Guide

1. **Initial Setup**:
   * Open **Smart Clip Manager** from launcher.
   * Tap **"Grant Overlay Permission"** to allow drawing over other apps.
   * Ensure **"Show Floating Handle"** is enabled.

2. **Using the Floating System Overlay**:
   * Look for the subtle colored bar on the right edge of your screen.
   * **Tap** the handle to open the floating Clipboard Panel over any running app.
   * **Drag** the handle up or down to adjust its vertical position.

3. **Managing Clips & Smart Actions**:
   * Tap any clip card to copy it back to your system clipboard.
   * Tap **"Smart Actions"** on any clip card to access all 30 text transformation tools (JSON formatter, URL cleaner, QR code generator, case converters, etc.).
   * Tap **"Generate QR"** to render a QR code for offline sharing or gallery download.

4. **Using Prompt Templates**:
   * Open panel, tap **"Prompt Library"** at the top.
   * Select any pre-built prompt template for AI, coding, or writing tasks to copy it instantly.

---
*Documentation compiled and verified for Smart Clip Manager v1.0 Production Build.*
