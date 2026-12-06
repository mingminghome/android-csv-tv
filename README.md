# TV,
![TV, Logo](https://github.com/user-attachments/assets/5a2a2258-a355-49ad-8e8f-bc2579397a0e)

**TV,** is an Android TV application built using the Leanback library, designed to display and play videos from a CSV file. The app allows users to specify a remote CSV file (e.g., a Google Sheets URL). It supports various video stream formats and web content, with pointer-based control for an enhanced TV experience.

## Video metadata sourced from
 - Published Google Sheets CSV (No hosting needed)  
 - Your own CSV

## Features

### 📺 Leanback & Custom UI
- **Android TV Home Row**: Publishes posters to the Android TV / Google TV home screen (API 26+). A CSV `fav` mark chooses the lead card; otherwise the first fetched row is used. Empty or failed catalogs clear those home-screen cards.
- **Leanback Grid Layout**: TV-optimized interface utilizing Android's Leanback framework to display channel groups and card lists.
- **Card Icon Polish**: No-thumbnail cards, special cards (Settings, Refresh, Browser, Receive, Send, Update), and broken-image cards now use consistent 1.5× scaled icons with CENTER_INSIDE scaling for proper alignment.
- **Receive**: The **Cast** row **Receive** card waits on this Wi-Fi for a photo, video, audio, collection, web page, or screen from **Send**. Each receiver shows a short **ID** so Send can tell several devices apart. Photos show full screen, video, audio, and screen play in the player, and web pages open in the in-app Browser (D-pad pointer, toolbar, Back). A collection is a slideshow: D-pad Left/Right (or swipe) moves between items, Center pauses, Back returns to the idle Receive screen. On-screen Back, Fit/Fill, and the collection badge hide after a few seconds and come back on tap or a remote key. On a phone, Receive follows **Auto-rotate** so the picture can be portrait or landscape.
- **Send**: The **Cast** row **Send** card chooses a receiver on this Wi-Fi, then a photo, video, audio, collection, web page, or this screen. Android **Share → TV, Send** skips the type step and sends the shared item. Several items shared at once play as a looping slideshow on Receive. A notification with **Stop** stays up while sending. Screen cast mirrors this device’s display and, on Android 10+, the sound playing on the device. Static displays (such as full-screen photo viewing) maintain a steady frame feed and dynamic live buffer so photo transitions and live changes render smoothly without buffering spinners.
- **Card Open Feedback**: Selecting a title dims that card and shows a spinner until the player or browser opens. A second click on the same URL is ignored while that open is in flight. If that title is already in the small window, the click brings it back to full screen instead of starting another copy.
- **Adaptive Scrolling Badge Ticker**: Card metadata badges (Resolution, Format, Latency, Audio-Only, Sound Channels, Domain Source) are center-aligned if they fit, or smoothly auto-scrolled via a self-reversing ticker animation when focused.
- **Domain Source & Audio Badges**: Shows the host domain name of the stream source and audio configuration (Stereo, 5.1, Mono), enriched with clean vector icons.
- **Guided CSV Setup Screen**: Phone **Auto-rotate ON** (default) forces landscape and the wide two-column Settings page. **Auto-rotate OFF** locks portrait with a single-column page. Receive on a phone still follows the sensor when Auto-rotate is on. Settings, Send, and Receive share one top toolbar (Back + title). Send and Receive also share a 3-dot Cast menu on the right for **Auto connect** and **Encryption**. Receive on a phone also has **Auto-rotate** in that menu. **Display** (**Auto-rotate**), Cast options (**Connection confirmation**, **Encryption**), and Web options (**Search**, **Adblock**) are their own Settings sections. First-run **Skip setup** stays at the bottom. Televisions stay landscape with the wide layout. **Connection confirmation** and **Encryption** are both OFF by default. Receive **Auto connect** skips the confirmation prompt.

### ⚡ Smart Live Stream Detection & Pre-check
- **Intelligent URL Resolver**: Automatically resolves shortened links (tinyurl, bit.ly, etc.) and redirect links.
- **Real-Time Focused Card Refresh**: Hovering focus over a grid card queries fresh network metrics (latency, format, status) after 30 seconds, then every 2 minutes. Catalog HEAD precheck pauses while a title is playing or the in-app browser is open.
- **Thread-Safe Sniffing Buffer**: Optimizes GET sniff requests by reading a maximum of **8KB** from infinite live stream sockets and closing the connection immediately, preventing network thread locks.

### 🔄 App Updates
- **Auto Version Check on Startup**: Fetches latest release from GitHub on app launch (no settings toggle).
- **Update Card**: If a newer version is available, an "Update available vX.Y.Z" card appears in the Settings row next to the Browser card.
- **One-Click Update**: Clicking the card downloads the APK (in background) and automatically launches the system installer when complete. Prevents duplicate downloads if one is in progress.

### 📼 Advanced Native Playback (ExoPlayer)
- **Multi-Format Streaming**: Built-in support for HLS playlists (`.m3u8`), progressive MPEG-TS raw streams, MP4, and RTMP.
- **Auto-Format Detection**: Uses `DefaultMediaSourceFactory` to automatically detect stream containers and extract progressive feeds (like raw `application/octet-stream` broadcasts) natively.
- **Stalled Decoder & Black Screen Auto-Recovery**: Monitors rendering frames. If the decoder stalls on an active stream with no output for ~12 seconds (6 checks), the player performs a lightweight re-prepare (stop + re-set source) without full release. The UI stays visible with no loading flash or "reloading" toast.
- **Live Buffer**: A short underrun grows the cushion and keeps the same connection while data is still arriving. The player resumes in place when the buffer cannot grow further, and reconnects only when nothing playable is coming in. The cushion steps back down after a stretch of steady playback. Low-memory devices use a smaller cap.
- **Audio-Only Mode Visual Card**: Plays radio/audio-only feeds and shows a custom graphic visualizer card instead of a blank black screen.
- **SSL Error Workaround**: Safely bypasses SSL handshake errors to support playback of streams with expired/self-signed certificates on older devices.
- **Small Window**: Menu, the bookmark key, or the P key opens a bar while a video or page is large. On the Kodak remote the bookmark key is the ribbon. The gear opens Android Settings, and the Assistant button does not reach the app. **Minimize** parks it in a corner and shows the catalog. With a corner, the bar is **Swap**, **Sound**, **Size**, and **Close**. The highlighted item is a rounded pill, and the bar sits just outside the corner. Up focuses the corner: Center swaps it with the large window, Left and Right move the corner, Up and Down change its size. Back returns to the large window. **Close** removes the small window. Opening another title while one is already large asks **Replace** or **Play in the corner**. A third title is refused until the small window is closed. Sound follows the large window, except a corner over the catalog keeps the sound. **Sound** flips which window is heard without moving the pictures. On a phone, a Minimize icon sits on the player and on a page, and the same bar stays beside the corner for taps. Playback on a phone fills the screen; the catalog shows the status bar again. Leaving the app stops every player. The small window is inside the app only.

### 🌐 Interactive WebView Web Engine
- **Dedicated Browser Card**: A special card in the main UI for quick access to the in-app browser.
- **TV Pointer Navigation**: Dedicated D-pad pointer control. Hold the pointer at the screen edge to pan pages that are wider or taller than the TV view. Clicks map through the visible viewport so the far edge stays accurate under zoom. Center on Close, Back, and other toolbar items activates chrome; page clicks go to the WebView.
- **Page Zoom**: Rewind and Fast-forward zoom out and in. Info toggles zoom mode; then Up and Down zoom. Plus and minus keys also zoom. While a video or page is open, Menu opens the small-window bar instead of zoom.
- **Desktop Page Fit**: Desktop sites scale to the TV view instead of clipping at a fixed width. Remaining overflow can be panned with the D-pad. Switching to mobile and back to desktop keeps the width dynamic so the full page still fits.
- **WebView Action Toolbar**: Toggleable toolbar (Back, Forward, Reload, Home, Close, Desktop Mode, Auto-Fullscreen) with navigation button snapping. Close returns to browse. Adblock toggle uses Speaker Notes / Speaker Notes Off icons.
- **Verification Pages**: Bot-check pages keep the overlay pointer, skip injected page clicks, and stay in the WebView so challenge cookies can be stored. Main-frame load errors toast; leaving browse happens only if the first page never finished.
- **TV-friendly Adblock**: Manage blocking on-device under **Settings → Adblock** — *My blocked sites* (add/remove domains), *List packs* (toggle trusted filter packs that auto-download), *Page popups & overlays* (CSS + JS cleaner for in-site spam modals), and browser long-press on the adblock button to block the current site. Bundled/remote list files are internal; users never edit list files on the device.
- **Security Redirect Alert**: Prompts the user with a confirmation dialog before allowing external webpage redirects.
- **Clean WebView Termination**: Destroys the WebView and frees overlays on close. Cookies stay so a later visit can reuse a completed check.
- **Screensaver Prevention**: Keeps the display active during WebView video streams.
- **Smart Stream Handoff & Fallback**: Forwards browser `User-Agent`, `Referer`, `Origin`, and cookies when handing off web HLS streams to the native player, and automatically falls back to the webpage's built-in player if a site's stream stalls or fails on initial load.

## Screenshots
![tv](https://github.com/user-attachments/assets/56ccfd78-cef4-4b93-8a2f-e0064c0f3557)


## Prerequisites

- **Android Device**: An Android TV device or emulator running Android 5.0 (API 21) or higher. Tested on Amazon Fire 7 tablet (Fire OS 5.x).
- **Android Studio**: Version 2023.1.1 or later.
- **Internet Connection**: Required for fetching remote CSV files and streaming videos.

## Installation

### 1. Clone the Repository
Clone the project from GitHub:

```bash  
git clone https://github.com/<your-username>/android-csv-tv.git
cd android-csv-tv
```  

### 2. Build and Run
- Connect an Android TV device or start an emulator.
- Build and run the app:
```bash  
  ./gradlew assembleDebug adb install -r app/build/outputs/apk/debug/app-debug.apk
```  
### Compiled Version
A compiled version of the app is available for download at: [Release](https://github.com/mingminghome/android-csv-tv/releases/).

## Usage

### 1. Prerequisites for Using Google Sheets
- **Publish the Sheet**: In Google Sheets, go to **File > Share > Publish to web**.
- **Choose CSV Format**: Select "Comma-separated values (.csv)" as the format.
- **Get the Publish ID**: Copy the publish ID from the URL. The URL will look like `https://docs.google.com/spreadsheets/d/e/<publish-id>/pub?...`. The `<publish-id>` is the part between `/d/e/` and `/pub`.

### 2. For CSV URL
- Directly input the CSV link (e.g., `https://example.com/videos.csv`) in the settings screen.

### 3. Configure a Custom Sheet Link
- Navigate to the "Settings" row in the main screen.
- Select the "Settings" item to open the `SetupActivity`.
- Enter a Google Sheets publish ID (e.g., `1a2b3c4d5e6f7g8h9i0j`) or a direct CSV URL (e.g., `https://docs.google.com/spreadsheets/d/e/1a2b3c4d5e6f7g8h9i0j/pub?gid=0&single=true&output=csv`).
- Click the "Save" button.
- The app will validate the sheet link:
    - If valid, you’ll see a toast: `Sheet loaded successfully with X videos.`
- On first launch (or with no CSV), **Skip setup** continues to the main screen so you can use Browser, Receive, and Send without a catalog. You can add a CSV later in Settings. On a phone, **Auto-rotate** is on (landscape / wide UI for Settings, catalog, and Send; Receive follows the sensor) unless you turn it off in Settings.
- If invalid or no link is set, the app shows a **Settings** row (Browser, Refresh, Settings) and a **Cast** row (Receive, Send). If an update is available, an "Update available vX.Y.Z" card is also shown next to Browser.

### 4. Play Videos or Load Webpages
- Browse the video groups on the main screen.
- Select a video to play it in the `PlaybackFragment`, or load a webpage if the URL points to a web resource.
- On a television, arrows and Enter open the play, pause, and seek bar. Space pauses from a keyboard. Menu, Bookmark, or P opens the small-window bar.
- On a phone, tap the Minimize icon to park the current video or page in the corner. Tap Swap, Sound, Size, or Close on the bar beside that corner.

## CSV Format

The CSV file (provided via remote URL, e.g. Google Sheets or your own server) must have the following columns in this order:
- `groupName`: The group/category of the video (e.g., "Movies", "Live TV").
- `title`: The title of the video or webpage.
- `url`: The URL of the video stream (e.g., `.m3u8`, `.mp4`, `rtmp://`) or webpage (e.g., `https://example.com`).
- `thumbnailUrl`: (Optional) URL of the video thumbnail. Used on in-app cards and as the Android TV home-screen poster.
- `fav`: (Optional) Any non-empty value (`true`, `1`, `x`, …) marks the row as a favorite. The home-screen row leads with the first favorite. If every `fav` cell is blank, the first fetched data row is used.

Example CSV:

    groupName,title,url,thumbnailUrl,fav
    Video,Big Buck Bunny,https://bitdash-a.akamaihd.net/content/sintel/hls/playlist.m3u8,https://vz-48f70360-cc0.b-cdn.net/003223b9-e5e4-4047-8afd-7659d39924bd/thumbnail_8bbe7aa2.jpg,true
    Web,Big Buck Bunny@Wiki,https://en.wikipedia.org/wiki/Big_Buck_Bunny,,

If the sheet cannot be loaded, or it parses to zero videos, the app keeps the Settings and Cast rows and removes posters from the Android TV home screen so stale recommendations are not left behind.



## Project Structure

- **`MainActivity.kt`**: The main entry point of the app, hosting the `MainFragment`.
- **`MainFragment.kt`**: Displays the Leanback UI with video rows, a Settings row (Browser, Refresh, Settings, Update), and a Cast row (Receive, Send).
- **`SetupActivity.kt`**: Allows users to specify a custom CSV URL or Google Sheets ID. Features a 2-column layout, separate About section, and 2-column Utilities.
- **`PlaybackFragment.kt`**: Handles video playback using ExoPlayer (with improved stall recovery).
- **`WebViewFragment.kt`**: Powers the in-app browser with pointer navigation, page zoom, toolbar, and adblock.
- **`CardPresenter.kt`**: Custom card rendering (1.5× icons for no-thumbnail/special/broken cards).
- **`receiver/`**: Receive and Send screens, plus the native LAN library used to discover devices and play media.
- **`Utils.kt`**: Utility functions for fetching/parsing CSV data, version checking, and URL resolution.
- **`VideoCatalog.kt`**: CSV column parsing, `fav` handling, and home-screen program ordering.
- **`HomeScreenPublisher.kt`**: Android TV home-screen preview channel (posters + deep link into playback).

### Receive / Send

Send and Receive share a 3-dot menu on the toolbar for **Auto connect** and **Encryption**. Settings lists the same options under **Cast**. Encryption is off by default. Turn it on and set the same passphrase on both devices. Local files and `http` media are encrypted on this Wi-Fi. `https` links stay a direct fetch. With encryption on, Send only plays to a matching receiver. Discovery and the title stay visible.

The LAN library is [castify](https://github.com/mingminghome/castify) (MIT). Gradle builds it into the app when the Android NDK is available. Shared collections are hosted and shown as a slideshow by the app.

## Known Issues

- **SSL Certificate Errors on Older Devices**:
    - Older devices (e.g., Fire 7 tablet running Fire OS 5.x) may encounter SSL errors (`Trust anchor for certification path not found`) when playing HTTPS streams due to an outdated certificate store.
    - A temporary workaround is implemented in `PlaybackFragment.kt` to bypass SSL validation (not recommended for production).
        - **Solution**: Test on a modern device (Android 9 or later), or host streams on a server with a certificate trusted by older devices.

- **Network Dependency**:
    - The app requires an internet connection to fetch remote CSV files and stream videos.

## Contributing

Contributions are welcome! To contribute:

1. Fork the repository.
2. Create a new branch:
```bash
  git checkout -b feature/your-feature-name
```
3. Make your changes and commit them:
```bash
  git commit -m "Add your feature description"
```
4. Push to your fork:
```bash
  git push origin feature/your-feature-name
```
5. Open a pull request on GitHub.

Please ensure your code follows the project’s coding style and includes appropriate tests.

## Support the Project

If you find this app useful, consider supporting its development by buying me a pint!

<a href="https://buymeacoffee.com/mingminghomework"><img src="https://img.buymeacoffee.com/button-api/?text=Buy%20me%20a%20pint&emoji=%F0%9F%8D%BA&slug=mingminghomework&button_colour=5F7FFF&font_colour=ffffff&font_family=Cookie&outline_colour=000000&coffee_colour=FFDD00" alt="Buy me a pint"></a>

## License

This project is licensed under the **MIT License** — see the [LICENSE](LICENSE) file for details.

> **Note:** The optional [Jellyfin Media3 FFmpeg decoder](https://github.com/jellyfin/jellyfin-androidx-media) dependency is licensed under **GPL-3.0**. If you redistribute builds that include that library, follow its license terms as well.

## Acknowledgments

- [Android Leanback Library](https://developer.android.com/training/tv/start/layouts) for the TV-friendly UI.
- [ExoPlayer (Media3)](https://github.com/androidx/media) for video playback.
- [castify](https://github.com/mingminghome/castify) for LAN send and receive.
- [OpenCSV](https://opencsv.sourceforge.net/) for CSV parsing.
- [OkHttp](https://square.github.io/okhttp/) for HTTP requests.

## Contact

For questions or feedback, please open an issue on GitHub.
