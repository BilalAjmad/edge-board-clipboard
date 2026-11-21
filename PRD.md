# Product Requirements Document (PRD)

## 1. Product Overview
**Product Name:** Edge Board (Clipboard Manager)
**Platform:** Android (Android 6.0 Marshmallow+ / API 23+, targeting Android 14+)
**Product Description:** 
Edge Board is a lightweight, accessible clipboard manager designed for modern Android devices. Due to Android 10+ background clipboard restrictions, this application provides a convenient floating "Edge Panel" overlay that can be accessed from any screen. Users can view their copied text history, manage clips, and quickly re-copy items to the clipboard without needing to switch apps.

## 2. Target Audience
- Power users who frequently copy and paste text between multiple apps.
- Users who need a historical log of their clipboard content.
- Users looking for a Samsung Edge Panel-like experience on any Android device.

## 3. Core Features & Requirements

### 3.1. Clipboard Monitoring & Persistence
- **Foreground Reading:** The app captures clipboard data when the user opens the `MainActivity` (leveraging `onResume` / `onWindowFocusChanged`). It safely retrieves the primary clip.
- **Local Database:** All copied text snippets are securely saved to a local Room Database (SQLite) with a timestamp.
- **Offline First:** The app requires no internet access and stores all data locally, ensuring user privacy.

### 3.2. Floating Edge Board (Overlay Service)
- **Persistent Handle:** A customizable, draggable handle rests on the edge of the screen, floating above other applications.
- **Drag & Position:** The user can touch and drag the handle vertically to reposition it along the Y-axis. The position is saved persistently.
- **Expandable Panel:** Tapping the handle expands the interface into a semi-transparent, full-screen overlay panel showing the clipboard history.
- **Click-away to Dismiss:** Users can dismiss the expanded panel by clicking outside of the content area or using the system back button.
- **Customization (Architecture ready):** The underlying architecture (`PrefsManager`) supports customization of the handle's width, height percentage, and color.

### 3.3. Clipboard Dashboard & Management
- **Main Activity Dashboard:** A central UI where users can view the full list of saved clips, beautifully presented using Material Design 3 guidelines.
- **Action - Copy:** Users can click on a specific clip or a copy button to place the item back into the active system clipboard. A Toast confirms the action.
- **Action - Delete:** Users can delete individual clips from their history.
- **Empty State:** A polished empty state illustrates when the clipboard history is empty.

### 3.4. Permissions Handling
- **Draw Over Other Apps:** The application requires the `SYSTEM_ALERT_WINDOW` permission to display the Edge Board over other apps. 
- **Graceful Onboarding:** If the permission is not granted, the Main Activity displays a prominent warning card and a direct action button to route the user to the Android Settings page to enable it.
- **Foreground Service Notification:** To keep the overlay alive and comply with Android OS background execution limits, a low-priority, persistent foreground notification ("Edge board is running") is displayed.

## 4. Technical Architecture

### 4.1. Technology Stack
- **Language:** Kotlin
- **UI Framework:** Jetpack Compose (Material 3)
- **Local Storage:** Room Database (`ClipItem`, `ClipRepository`)
- **State Management:** `ViewModel`, `StateFlow`, `Coroutines`
- **Preferences:** `SharedPreferences` (wrapped in `PrefsManager` with `StateFlow` reactivity)

### 4.2. Key Components
- `MainActivity.kt`: Handles the main dashboard UI, permission checks, and triggers clipboard reading when in focus.
- `OverlayService.kt`: A foreground service managing the floating handle (`WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`) and the Compose-based expandable panel (`ComposeOverlayView`).
- `ClipboardViewModel.kt`: Manages the UI state and interfaces with the `ClipRepository`.
- `PrefsManager.kt`: Manages persistent user preferences for the edge handle (width, height, color, position).

## 5. Future Enhancements (Roadmap)
- **Settings UI:** A dedicated settings screen in the Main Activity to allow users to visually customize the handle color, width, and height.
- **Search & Filter:** Add a search bar to quickly find older clips.
- **Auto-clear:** A setting to automatically clear clips older than a specific timeframe (e.g., 7 days) to save storage.
- **Rich Media Support:** Extend the `ClipItem` to support images and HTML content from the clipboard.
- **Export/Import:** Allow users to back up their clipboard history to a JSON/CSV file.
