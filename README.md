<div align="center">

<img src=".github/readme-images/tegaki-glyph.png" width="160" height="160" alt="Tegaki"/>

# Tegaki

</div>

**Tegaki** is a personal fork of [Komikku](https://github.com/komikku-app/komikku), a free and open-source manga reader for Android — which is itself based on [Mihon](https://github.com/mihonapp/mihon) and [TachiyomiSY](https://github.com/jobobby04/TachiyomiSY).

It adds a handful of personal features on top of Komikku, mostly around migrating between sources and covers. **It is not affiliated with or endorsed by the Komikku project.** For the official app, releases, documentation, and support, please go to [komikku-app/komikku](https://github.com/komikku-app/komikku).

> **Note:** The added features in this fork were implemented with AI assistance (Claude Code).

*Requires Android 8.0 or higher.*

## Added features

Everything Komikku already does, plus:

### Migration
- **Never migrates to a source that is behind** — an automatic pick must have at least the chapters your entry has; if no selected source does, the entry stays where it is. The closest match is shown with what it's missing, and *Use anyway* accepts it.
- **Matches the right series** — candidates are checked against every title the series is known by (the alternative titles in Comick, Comix and Bato descriptions) and must share its distinctive words, so romaji and English titles match each other and look-alike titles don't.
- **Spread across sources** — an option that sends each entry to the least-used of the selected sources that are up to date, so a big migration doesn't all land on one site.
- **Runs in the background** — matching and migrating keep going when you switch to another app, with a progress notification; if matching finishes while you're away, a notification takes you back to the list. Matches are saved as they're found, so if Android closes the app meanwhile, the list picks up where it left off.
- **Problems first** — when matching ends, entries with no match, or only a source that's behind, move to the top of the list.
- **Safe to cancel** — an entry that's mid-move when you cancel finishes moving, so nothing is left half on each source.

### Covers
- **Best cover** — compares an entry's cover with MangaDex's and Comick's and uses theirs when it's as sharp; their images load reliably and outlive any reading site. Runs while migrating (with *Choose cover* to pick by hand), on one entry (cover → edit → *Find best cover*), or on a library selection (*Find best covers*). When migrating, the entry's current cover stays if it's clearly the sharpest. Covers you picked or set yourself are never replaced.
- **Full-size covers** — loads the original image where a site serves a reduced copy (unless the "original" is actually smaller), and falls back to the source's own cover if a picked cover's link stops working.

### Library and browsing
- **Priority-based scanlator filter** — set a per-manga priority order for scanlators so duplicate chapters are deduplicated down to your preferred scanlator's release; scanlators can also be hidden entirely. (Replaces the previous exclude-only system.) Based on [@AwkwardPeak7](https://github.com/AwkwardPeak7)'s Mihon PR [#2828](https://github.com/mihonapp/mihon/pull/2828).
- **In-app WebView ad-blocker** — blocks ad/tracker requests, popunders, and redirects in the built-in WebView (using the HaGeZi Pro++ blocklist), so browsing ad-heavy source sites is far cleaner. Toggle it and manage the filter lists under **Settings → Browse → Ad-blocker**. (Network-level blocking; no cosmetic element-hiding.)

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
