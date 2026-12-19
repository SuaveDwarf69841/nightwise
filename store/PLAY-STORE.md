# Nightwise: Google Play release kit

Everything Play Console asks for, in the order it asks. Assets are in this folder.

## 1. Build the release

1. Push the project to GitHub. The workflow builds three things on every push:
   - **nightwise-apk**: the test APK (install directly on your phone).
   - **nightwise-release**: `app-release.aab` (upload this to Play), `app-release.apk`, and `mapping.txt` (crash-report symbols).
   - **upload-key** (first run only): your new upload key and a README with the four values to save.
2. After the first run, open the **upload-key** download and add the four repository secrets it lists (Settings → Secrets and variables → Actions): `NW_KEYSTORE_BASE64`, `NW_KEYSTORE_PASSWORD`, `NW_KEY_ALIAS`, `NW_KEY_PASSWORD`. Keep the key file somewhere safe, then delete that download from GitHub.
3. Push again (or re-run the workflow). From now on every release bundle is signed with the same upload key.
4. In Play Console, use **Play App Signing** (the default). Google keeps the app signing key; you only ever use the upload key.

Version: `versionName 1.2.1`, `versionCode 60`. Raise `versionCode` in `app/build.gradle.kts` for every upload.

## 2. Privacy policy URL

`docs/privacy.html` is the privacy policy as a web page. Turn on GitHub Pages (repository Settings → Pages → Deploy from a branch → `main` / `/docs`). The URL is then `https://<your-user>.github.io/<repo>/privacy.html`. Paste that URL into Play Console (App content → Privacy policy) and into the store listing. The same policy is inside the app (Journal → Your data → Privacy policy), and Health Connect opens it from its own permissions screen.

## 3. Store listing

**App name:** Nightwise

**Short description (80 max):**
Sleep tracker and smart alarm that learns your body clock and plans your week.

**Full description:**

Nightwise is a sleep tracker and smart alarm clock that learns how you sleep and plans your sleep around your life.

TRACK YOUR SLEEP
• Put your phone on the mattress, or on the bedside table with listening on.
• A dim bedside sleep screen shows the time, your alarm and a live picture of the sounds it hears. Slide up to wake.
• See your night as a sleep curve: deep, light and awake, with snoring and sounds marked.
• Air conditioners and fans are recognised as background noise and ignored.
• Wear a Galaxy Watch or other watch? Its stages are combined with what your phone heard.
• Hear your snoring, sleep talk and coughs in short clips, analysed on your phone.
• Sleep quality score for every night, with what made it.

WAKE UP GENTLY
• Smart alarm rings at a light moment inside a 15, 30 or 45-minute window.
• Sunrise screen and slowly rising sound.
• Smart snooze gets shorter each time, so you're still up on time.
• Turn it off by sliding up, solving sums, shaking or typing a phrase.
• Reliability checklist makes sure alarms ring on every phone.

KNOW YOUR SLEEP TYPE
• Your body-clock group, from extreme early to extreme late.
• Your sleeper type: good, irregular, restless, short sleeper or napper.
• A six-part sleep-health chart and the one change that would help most.
• Your personal sleep need, learned from your own nights.

A WEEK PLANNED AROUND YOUR LIFE
• Add your work or school hours and evening plans.
• Nightwise plans each night's lights-out and wake time.
• It eases you toward better timing 20 minutes a night and helps you pay back sleep debt.
• Bedtime reminders and alarms follow the plan.

FIND WHAT WORKS FOR YOU
• Tag caffeine, alcohol, exercise, screens and more, and see how they change your nights.
• Run 7 to 14-day experiments, including snore remedies, and see clear before-and-after results.
• Weekly and monthly recaps.

MORE
• Bedtime sounds: pink, brown and white noise, rain, ocean and fan, with a fade-out timer.
• Jet-lag and shift-work plans with light timing.
• A sleep apnoea check and a printable sleep diary to take to your doctor.
• Import your history from Sleep Cycle, and sync both ways with Samsung Health, Fitbit, Pixel Watch and others through Health Connect.
• Home-screen widget.

PRIVATE BY DESIGN
Nightwise has no accounts, no ads and no analytics, and never sends your data anywhere. Your nights, sounds and answers stay on your phone.

Nightwise is a wellness app and does not diagnose or treat any condition.

**Category:** Health & Fitness
**Tags:** Sleep tracking, Alarm clock, Health
**Contact email:** your developer email (required)

**Graphics:**
- App icon: `icon-512.png` (512 × 512)
- Feature graphic: `feature-graphic-1024x500.png`
- Phone screenshots (1080 × 1919): `screenshots/1-tonight.png` … `6-alarms.png`

## 4. App content (Policy → App content)

| Section | Answer |
| --- | --- |
| Privacy policy | Your GitHub Pages URL from step 2 |
| Ads | No, the app has no ads |
| App access | All functionality is available without special access (no login) |
| Content rating | Questionnaire category "Utility, Productivity, Communication or Other": answer No to every question. Expected rating: Everyone / PEGI 3 |
| Target audience | 18 and over |
| News app | No |
| Government app | No |
| Financial features | None |
| Health apps | Health & fitness → **Sleep management**. Not a medical device |

### Internet permission

The app declares `INTERNET` only for the GitHub update check in `Updates.kt`. Installs from Google Play are detected (installer `com.android.vending`) and never check or download anything, so the Play build complies with the Device and Network Abuse policy (no updates outside Play).

### Data safety

- Does your app collect or share any of the required user data types? **No.** All data is processed and stored only on the device; nothing is sent off the device by the app.
- (If asked about Health Connect: data read from and written to Health Connect stays on the device and isn't transmitted by the app.)

### Health Connect (Health apps declaration → Health Connect)

| Permission | Why |
| --- | --- |
| Read sleep | Import sleep sessions and stages from apps such as Samsung Health, to learn sleep need and body-clock timing and show history |
| Write sleep | Save nights tracked in Nightwise, with stages, so the user's other health apps can show them (off until the user turns it on) |
| Read health data history | Import sleep recorded before Nightwise was installed, so the model starts from the user's real history |

### Foreground services (App content → Foreground service permissions)

| Type | Feature | What happens without it | Video to record |
| --- | --- | --- | --- |
| Health | Overnight sleep tracking with the motion sensor, started by the user with "Start sleep tracking" | Tracking stops when the screen turns off, so nights and the smart alarm don't work | Tap Start sleep tracking, lock the phone, unlock: the "Tracking your sleep" notification is showing |
| Microphone | Optional "Listen while I sleep" snoring and sound detection, started by the user with tracking | Snoring, sleep talk and cough detection stop when the screen turns off | Turn on Listen while I sleep, start tracking, lock and unlock |
| Media playback | Bedtime sounds (white noise, rain…) with a fade-out timer, started by the user | Sound stops when the screen turns off | Tap Pink noise, lock the phone: sound keeps playing with a Stop button in the notification |

### Other permission declarations

| Permission | Declaration |
| --- | --- |
| USE_EXACT_ALARM | Alarm clock: the app's core function is a user-set wake-up alarm |
| USE_FULL_SCREEN_INTENT | Alarm clock: shows the ringing alarm over the lock screen |
| RECORD_AUDIO | Requested only when the user turns on "Listen while I sleep"; sound is analysed on the device |

## 5. Release

1. Create the app in Play Console (free app, Health & Fitness).
2. Testing → Internal testing → Create release → upload `app-release.aab`. New personal developer accounts must run a closed test with at least 12 testers for 14 days before production access; internal testing is instant.
3. Fill in sections 3 and 4 above.
4. Promote to Production when the test is done.

## 6. Pre-launch checks

The Pre-launch report runs automatically on the bundle. Before production, also check on a real phone:
- An alarm rings with the screen off, locked, after a restart, and with battery saver on.
- Tracking runs all night plugged in; the smart alarm wakes you inside the window.
- Listening records clips; sleep sounds keep playing with the screen off.
- Health Connect import and write-back with Samsung Health.
- Print or save the doctor report as a PDF.
