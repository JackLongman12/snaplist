# Snaplist

*Formerly Listing Prep.* Turn a pile of photos into ready-to-post Facebook Marketplace listings, entirely on your Android phone.

![Snaplist: shoot it, sort it, describe it, post it](assets/social-preview.png)

## What it does

- **Built-in camera.** Shoot every angle of one item, tap *Next item*, repeat. Each group becomes an item. Photos stay inside the app.
- **Or use photos you have.** *From gallery*: the photos you pick become one item.
- **Writes the listing.** The phone's built-in Gemini Nano reads brand names and labels from the photos and writes a title and description in the background; a notification says when they're ready. Nothing is uploaded.
- **Better descriptions with Claude (optional).** Turn on Settings → *Better descriptions (cloud)* and add your own [Anthropic API key](https://console.anthropic.com): Claude looks at up to 4 photos of each item and writes much more accurate listings, at about 5 cents per listing billed to your key. Off by default; when it's on, the item's photos (shrunk) and what was read from them go to api.anthropic.com. If Claude can't be reached, the phone writes it.
- **Reads barcodes and QR codes** in your photos on the phone and gives them to the AI.
- **Your writing style.** Settings → *AI writing style* sets how every description reads (presets or your own instructions).
- **Price starting point.** When the AI recognises the product, the price field starts at its original retail price (MSRP); set your own.
- **Posts it fast.** *Share to Marketplace* saves the photos cover-first, opens Facebook's Create listing form in the browser (or the Facebook app for listings with more than 5 photos, since its picker takes several at once), and shows a floating panel with one-tap copy buttons for the title and description. *Done* marks the item posted.
- **Tracks what's sold.** Items move from *To post* to *Posted* to *Sold*. Delete a sold item and its photos go too: in-app shots, the copies made for Facebook and, if you choose, the gallery originals. Long-press to select several; deletes and status changes can be undone.

## Install

1. On your phone, open the [latest release](https://github.com/JackLongman12/snaplist/releases/latest) and download `ListingPrep-N.apk`.
2. Open it and allow installs from your browser when Android asks.
3. That's it on phones with Gemini Nano (recent Galaxy and Pixel phones; Android fetches it by itself). On other phones, add an Anthropic API key in Settings to write descriptions with Claude.

After that the app updates itself: it checks this repo's releases, downloads the new build, verifies its checksum and signing key, and installs it silently the next time you leave the app. The first update asks you once to allow Snaplist to install updates.

Built and tested for the Galaxy S26 Ultra (Android 13+, 64-bit ARM).

## Privacy

Photos, items and AI writing stay on the phone unless you turn on cloud writing with Claude. The app only connects to GitHub (updates), the crash-report relay and, when it's on, Claude (api.anthropic.com); all other connections are blocked. If the app crashes, an anonymous report (app build, Android version, phone model, the day and the code lines that failed; no messages or personal data) is posted to this repo's [issue board](https://github.com/JackLongman12/snaplist/issues?q=label%3Acrash); you can turn this off in Settings. Shared photos carry no location data. See [SECURITY.md](SECURITY.md) for details and how to report a problem.

## Build from source

GitHub Actions builds and signs every push to `main` (see `.github/workflows/build.yml`). To build locally, open the project in Android Studio, or run `gradle assembleDebug` with JDK 17 and the Android SDK.

## FAQ

**Android or Play Protect warns me when installing.** That's normal for apps installed from outside the Play Store. Tap *More details → Install anyway*. Genuine builds are only published in this repo's [Releases](https://github.com/JackLongman12/snaplist/releases), signed with the certificate whose SHA-256 is listed in [SECURITY.md](SECURITY.md).

**Why can't I pick several photos at once on Facebook's website?** Facebook's mobile website takes one photo at a time. Listings with more than 5 photos open the Facebook app instead, whose picker takes several at once (tap *Sell*, then add photos).

**Does the app post to Facebook for me?** No. Facebook has no public way for apps to create Marketplace listings. The app saves the photos, opens Facebook and gives you one-tap copy buttons; you post it yourself.

**Something's wrong or I have an idea.** [Open an issue](https://github.com/JackLongman12/snaplist/issues/new/choose).

## Credits

Optional cloud writing uses [Claude](https://www.anthropic.com/claude) by Anthropic through the [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) (MIT).

AI on the phone: Gemini Nano via Android AICore, and ML Kit (text and barcode recognition), by Google.

## License

Snaplist is open source under the [MIT License](LICENSE): you may use, copy, change and share it, including in your own projects, as long as you keep the copyright and license notice. Third-party parts keep their own licenses (see Credits). Builds up to 58 were released under GPL-3.0.

Snaplist is an independent project, not affiliated with, endorsed or sponsored by Meta Platforms, Inc. Facebook and Marketplace are trademarks of Meta Platforms, Inc.
