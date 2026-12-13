# FAYROOZ

Android app source for internal playback-audio translation and spoken translation output.

## Build

Push this project to GitHub. The included GitHub Actions workflow builds `app-debug.apk` and uploads it as the `FAYROOZ-debug-apk` artifact. It uses Java 17, Android SDK and Gradle 8.9; no Gradle wrapper is required.

## First run

1. Install the APK on Android 10 or newer.
2. Enter your own Gemini API key in the app and save.
3. Grant the overlay permission.
4. Tap Start and approve Android's system audio-capture prompt.
5. Start playing media in another app.

## Important technical limits

- The app captures Android playback audio using `AudioPlaybackCapture` and does not open the microphone. Android requires the `RECORD_AUDIO` runtime permission as part of its playback-capture API; this implementation does not use microphone input.
- Android and individual source apps can prohibit playback capture. Protected media and apps that opt out cannot be captured.
- The current implementation sends short WAV chunks to Gemini 2.5 Flash using the API key entered by the user. It is chunk-based, not a zero-latency live streaming connection; latency and API charges depend on network and provider response time.
- Dubbing uses Android's installed Arabic text-to-speech engine. The available accent and voice quality depend on the device's installed TTS voices; Iraqi-accent speech is not guaranteed by the Android Arabic voice.
- The overlay is text-only. Drag it by touching and moving the text; settings are changed inside the app.
- Gemini API usage may incur charges. Keep the API key private. This initial build stores the key in the app's private preferences; do not share the APK with a key embedded in it.
