<div align="center">

<img src=".github/readme-images/tegaki-glyph.png" width="160" height="160" alt="Tegaki"/>

# Tegaki

</div>

**Tegaki** is a personal fork of [Komikku](https://github.com/komikku-app/komikku), a free and open-source manga reader for Android — which is itself based on [Mihon](https://github.com/mihonapp/mihon) and [TachiyomiSY](https://github.com/jobobby04/TachiyomiSY).

It adds a handful of personal features on top of Komikku, mostly around migrating between sources, covers, and reading on foldables. **It is not affiliated with or endorsed by the Komikku project.** For the official app, releases, documentation, and support, please go to [komikku-app/komikku](https://github.com/komikku-app/komikku).

> **Note:** The added features in this fork were implemented with AI assistance (Claude Code).

*Requires Android 8.0 or higher.*

## Download

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22moe.tegaki%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FMyNameHand%2FTegaki%22%2C%22author%22%3A%22MyNameHand%22%2C%22name%22%3A%22Tegaki%22%7D"><img src=".github/readme-images/badge_obtainium.png" height="72" alt="Get it on Obtainium"/></a>

[Obtainium](https://github.com/ImranR98/Obtainium) installs the right APK for your phone and keeps Tegaki updated. You can also download the APK from [Releases](https://github.com/MyNameHand/Tegaki/releases/latest): *arm64-v8a* fits most phones, *universal* fits any.

## Added features

Everything Komikku already does, plus:

### Migration
- **Never migrates to a source that is behind** — an automatic pick must have at least the chapters your entry has; if no selected source does, the entry stays where it is. The closest match is shown with what it's missing, and *Use anyway* accepts it.
- **Matches the right series** — candidates are checked against every title the series is known by (the alternative titles in Comick, Comix and Bato descriptions) and must share its distinctive words, so romaji and English titles match each other and look-alike titles don't.
- **Spread across sources** — an option that sends each entry to the least-used of the selected sources that are up to date, so a big migration doesn't all land on one site.
- **Runs in the background** — matching and migrating keep going when you switch to another app, with a progress notification; if matching finishes while you're away, a notification takes you back to the list.
- **Problems first** — when matching ends, entries with no match, or only a source that's behind, move to the top of the list.

### Covers
- **Best cover** — compares an entry's cover with MangaDex's and Comick's and uses theirs when it's as sharp; their images load reliably and outlive any reading site. Runs while migrating (with *Choose cover* to pick by hand), on one entry (cover → edit → *Find best cover*), or on a library selection (*Find best covers*). Covers you picked or set yourself are never replaced.
- **Full-size covers** — loads the original image where a site serves a reduced copy.

### Reader
- **Two pages on foldables and tablets** — the *Automatic* page layout shows two pages on any wide screen, so an unfolded foldable switches to two pages and folding goes back to one, keeping your place.
- **Page curl** — pages turn like paper, following your finger or animating on a tap, for single pages and two-page spreads alike (Android 13+). It can wait for a page to load before turning to it, so a blank page never shows.
- **Lone pages sit on their side** — in two-page view, a page with no partner stays on its side of the spread instead of moving to the middle.
- **Cover when folded** — on foldables, folding the phone shut while reading shows the manga's cover, like a closed book; tap it to keep reading.
- **Bubble zoom** — double-tap a speech bubble to enlarge it, sharpened from the full-size page; swipe down or up for the next or previous bubble (Android 9+).
- **Opening animation** — on foldables, unfolding the phone opens the book: the cover swings open and the page comes into focus, with a shadow down the spine while the phone is partly open.
- **Two columns for long strips** — on unfolded foldables and tablets held sideways, a long strip runs down the left half and carries on at the top of the right.
- **Long strip from page shape** — for sources that don't say whether a title is a manhwa or webtoon, titles with tall, narrow pages open in long strip, while their own reading mode stays on Default. Off by default (Settings → Reader → *Detect long strip from page shape*).

### Library and browsing
- **Priority-based scanlator filter** — set a per-manga priority order for scanlators so duplicate chapters are deduplicated down to your preferred scanlator's release; scanlators can also be hidden entirely. Based on [@AwkwardPeak7](https://github.com/AwkwardPeak7)'s Mihon PR [#2828](https://github.com/mihonapp/mihon/pull/2828).
- **In-app WebView ad-blocker** — blocks ad/tracker requests, popunders, and redirects in the built-in WebView (using the HaGeZi Pro++ blocklist). Toggle it and manage the filter lists under **Settings → Browse → Ad-blocker**. (Network-level blocking; no cosmetic element-hiding.)

For the full base feature set, see the [upstream Komikku README](https://github.com/komikku-app/komikku#readme).

## Credits

All credit for the base app goes to the authors and contributors of
[Komikku](https://github.com/komikku-app/komikku),
[TachiyomiSY](https://github.com/jobobby04/TachiyomiSY),
and [Mihon](https://github.com/mihonapp/mihon).

The priority-based scanlator filter is adapted from [@AwkwardPeak7](https://github.com/AwkwardPeak7)'s
Mihon pull request [#2828](https://github.com/mihonapp/mihon/pull/2828) (unmerged upstream at the time
of writing). Any bugs in this fork's version of it are this fork's own.

The page curl's geometry and shading are adapted from the curl in
[webgpuviewer](https://github.com/mpreg-ca/webgpuviewer) (MIT), found through
[Foldchiyomi](https://github.com/GarrettKK/Foldchiyomi). Tegaki ports it to Android's own runtime
shaders; its MIT notice is kept in `PageCurl.kt`.

Finding speech bubbles is adapted from Foldchiyomi's bubble zoom (Apache-2.0, in its copy of
webgpuviewer).

## Disclaimer

The developers of this application do not have any affiliation with the content providers available, and this application hosts zero content.

## License

    Copyright 2015 Javier Tomás

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
