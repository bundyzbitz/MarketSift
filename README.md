# MarketSift

A strict Facebook Marketplace search app for Android. It has its own search screen and its own results list. It does its own filtering, so Facebook's loose matching, ignored distance and "results outside your search" don't get through.

## How it works

1. You log in to Facebook once inside the app (the **Facebook login** button). The login stays on your phone.
2. When you search, a hidden browser inside the app loads the Marketplace search, scrolls through the results and reads each listing's title, price, suburb and photo.
3. MarketSift then filters those listings itself:
   - **every search word must be in the title** (model numbers must match exactly, so 3060 doesn't match 3070)
   - optional must-have words, "at least one of" words, and excluded words (e.g. `wanted broken parts`)
   - price range
   - **distance**: each listing's suburb is located with the phone's geocoder and measured from your GPS position or a suburb you type
   - Facebook's "results outside your search" section is dropped
4. Tap a listing to open it inside the app. Its **Message** button hands off to Messenger. **Open in app** opens the listing in the Facebook app.

Saved searches mark listings you haven't seen before as **NEW**.

## Build the APK

**Android Studio (PC):** File → Open → this folder. Let it sync, then Build → Build App Bundle(s) / APK(s) → Build APK(s). The APK ends up in `app/build/outputs/apk/`. Copy it to your phone and open it to install (allow "install unknown apps" when asked).

**GitHub (no Android Studio):** push this folder to a GitHub repo. The included workflow builds the APK. Open the repo's **Actions** tab, then the latest run, and download **MarketSift-apk**.

## Notes

- The "Facebook region" setting is the city Facebook searches in, as it appears in Marketplace web addresses (`sydney`, `newcastle`, `wollongong`…). Choose the one that covers your area. Distance is then filtered by the app.
- Facebook's own condition and "listed within" filters are passed along, but Facebook doesn't always apply them. Search words, excluded words, price and distance are enforced by the app.
- Facebook's terms don't allow automated reading of its pages. The app only loads pages the way you'd browse them, at a normal pace, but heavy use could still get your account flagged.
- If Facebook changes its page layout and results stop appearing, the part to update is the `EXTRACT` script in `Scraper.kt`.
