# Still Camera

Still Camera is a simple offline photo camera for Android 10 and later. Switch lenses, tap the preview to focus where the lens supports it, and set flash to Off, Auto or On where available. Photos are saved as JPEGs to `Pictures/Still Camera` in the device gallery. The Last photo button opens a local preview of the latest shot taken in the app.

The app requests camera access only. It has no accounts, analytics, location tagging or network access. Photos stay on the device unless you share them or your gallery backs them up.

## Build

Open this folder in Android Studio with JDK 17, SDK Platform 35 and Android SDK Build-Tools 34 installed, then build the debug APK. From the command line with Gradle 8.7, run `gradle assembleDebug`. The APK is written to `build/outputs/apk/debug/`.

Smoke test: allow camera access, capture a photo, open Last photo, find the JPEG in your gallery, and flip to the front lens. Check touch focus and flash on compatible hardware. Try denying permission and opening the app again from Settings. This is a photo-only MVP; it does not record video.
