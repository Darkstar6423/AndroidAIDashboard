# Android AI Dashboard

Android AI Dashboard is an Android home-screen app (a launcher) that turns a tablet into an always-on, voice-controlled dashboard. It is meant for a dedicated tablet that stays plugged in and runs nothing else. It shows a large clock. You talk to it with a wake word, and it answers questions using your own [Open WebUI](https://openwebui.com/) server and shows your calendar from a WebDAV/CalDAV server such as Nextcloud.

## Features

### Dashboard and launcher
- **It replaces the home screen:** Android's Home button opens the dashboard, and the app asks to become the default home app.
- **It works on the lock screen:** the app shows over the lock screen and can turn the screen on by itself.
- **A minimal layout:** a large clock in the centre, the voice model's icon under it, and a settings button that opens a side drawer.
- **An app drawer** of installed apps, available when the dashboard isn't pinned.
- **Kiosk-style pinning:** the app pins itself with Android's screen pinning, so the tablet stays on the dashboard. Android's own confirmation prompts stay in place, and no adb or device-owner setup is needed.
- **Auto-sleep:** the screen turns off after about 8 seconds without activity, unless a chat or the calendar is open. Turning the screen off needs the "lock the screen" device-admin permission.

### Voice control
- **It is always listening,** in a microphone foreground service that keeps running in the background. The speech recognizer's beeps are muted.
- **Wake words** wake the screen. They are set in **Settings › Voice** and default to "Hey Eve", "Hey Evie" and "Hey Evelyn". Anything you say after the wake word is treated as a command or a question. If you say only the wake word, it plays a short tone and listens for your question.
- **Built-in commands** each have their own phrases, which you can change in **Settings › Voice**. The defaults:

  | Command | Default phrases |
  |---|---|
  | Sleep | "sleep", "go to sleep", "stop" (closes the chat and calendar, then turns the screen off) |
  | Wake screen | "wake up", "show dashboard", "dashboard" |
  | Launch an app | "launch" and the app's name, such as "Hey Eve, launch YouTube" (needs the wake word; unpins the dashboard, which asks to be pinned again when you return) |
  | Open app drawer | "open apps", "show apps", "app drawer" |
  | Tell the time | "what time is it", "what's the time", "tell me the time" |
  | Show calendar | "show me my calendar" |

- **Recognition is tuned for accuracy:** it uses online recognition, longer end-of-speech silences, and checks several alternative transcriptions.

### Open WebUI assistant
- **Questions that aren't commands go to your Open WebUI model.** The answer is read aloud and shown in a chat window on screen, with markdown, tables and strikethrough formatting.
- **Your model's tools work:** questions are sent the way Open WebUI's own web page sends them, so Open WebUI runs the model's tools (web search, time and so on).
- **One persistent chat:** everything goes into a single "EVE" chat in Open WebUI, and it carries over app restarts. The app re-reads the chat before each question, so changes you make on the website are kept. If you delete the chat, a new one is created.
- **Conversation mode:** after an answer, the app keeps listening for a follow-up question without the wake word, for a number of seconds you set in Settings (15 by default, 0 turns it off). The model is sent the recent questions as context, and that context resets after 5 quiet minutes or "sleep".
- **The model's icon** from Open WebUI is shown under the clock.
- **The screen stays on** while the chat window is open, until you say "sleep" or close it.

### Calendar (WebDAV / CalDAV)
- **"Show me my calendar"** opens a month grid, with no speech, instead of asking the AI.
- **It finds your calendars automatically** from the WebDAV address, and shows events from every calendar that holds them, each in its own colour. In Nextcloud that includes Contact birthdays.
- **Each day** shows its first events, with all-day events first and then times. Repeating events appear on every date they fall on, and today is highlighted.
- **Arrows switch months.** The calendar stays open until you close it or say "sleep".

### Settings
The side drawer has four pages:
- **Permissions** shows the status of each permission and setup step, with a button for each: microphone, default home app, battery optimisation, sleep (device admin), screen lock, and pinning.
- **Voice:** the wake phrases and the phrases for each command, one per line, with a button to restore the defaults.
- **Open WebUI:** server address, API key, model (name or id), and how many seconds conversation mode lasts, with a connection test.
- **WebDAV:** server address, username and password, with a connection test.

Settings are stored in the app's private storage on the tablet and are excluded from backups.

## Setup

1. Build and install the app from Android Studio, or with `./gradlew assembleDebug`.
2. Open it and set it as the default home app when asked.
3. In **Settings › Permissions**, grant everything listed. You'll be asked to approve screen pinning.
4. In **Settings › Open WebUI**, enter the server address, an API key (from your Open WebUI account settings) and the model, then tap **Test**.
5. In **Settings › WebDAV**, enter your WebDAV files address, for example `https://cloud.example.com/remote.php/dav/files/<user>`, with your username and an app password, then tap **Test**.

## Requirements

- Android 8.1 (API 27) or newer. It is developed against a Samsung Galaxy Tab running a recent Android release.
- The Google speech recognition and text-to-speech services.
- Optional: an Open WebUI server (tested with 0.14.x) and a CalDAV server (tested with Nextcloud).

## Project layout

| File | What it does |
|---|---|
| `MainActivity` | Dashboard, settings drawer, pinning, auto-sleep |
| `VoiceCommandService` | Always-on listening, wake words, the command list, speech output |
| `OpenWebUiClient` | Chat-based requests to Open WebUI and waiting for the answer |
| `ChatSession` / `ChatWindow` | On-screen chat state and its markdown rendering |
| `CalDavClient` | CalDAV discovery, event queries, iCalendar parsing |
| `CalendarSession` / `CalendarWindow` | Month-grid calendar panel |
| `ModelIcon` | Downloads and shows the Open WebUI model's icon |
| `ServerSettings` / `ServerSettingsPages` / `ConnectionTester` | Saved server settings, their pages and connection tests |
| `SleepHelper` / `WakeHelper` | Turning the screen off (device admin) and on (wake lock) |
| `AppDrawerAdapter` | App drawer grid |

Run the unit tests with `./gradlew testDebugUnitTest`.
