# Footprint

Footprint is a Windows desktop app (WPF, .NET 10) for username OSINT. Type a username and it checks up to
**~12,000 site rules from 21 engines** in parallel.

Every engine is a native C# port of one open-source tool from
[soxoj/osint-namecheckers-list](https://github.com/soxoj/osint-namecheckers-list). Footprint runs each tool's own
site database with that tool's own detection rules, so you don't need to install Python, Go, Node or Bash tools.

## Engines

28 of the 30 open-source tools in the list are integrated, either as their own engine or through the database they
use.

**On by default.** These are maintained databases with precise rules for each site.

| Engine | Sites | Source of rules |
| --- | ---: | --- |
| [WhatsMyName](https://github.com/WebBreacher/WhatsMyName) | ~715 | `wmn-data.json`: `e_code`/`e_string` vs `m_code`/`m_string` |
| [Sherlock](https://github.com/sherlock-project/sherlock) | ~480 | `data.json`: `status_code` / `message` / `response_url` |
| [Maigret](https://github.com/soxoj/maigret) | ~7,200 | `data.json`: engine templates, presence/absence strings, error markers |
| [social-analyzer](https://github.com/qeeqbox/social-analyzer) | ~960 | `sites.json`: every "normal" detection must pass ("good" = 100%) |
| [DetectDee](https://github.com/piaolin/DetectDee) | ~370 | `data.json`: status code plus exist/non-exist regexes |
| [Linkook](https://github.com/JackJuly/linkook) | ~55 | `provider.json`: Match / notMatch keywords |
| [tookie-osint](https://github.com/Alfredredbird/tookie-osint) | ~260 | `sites.json`: not-found message, username kept in the final URL |
| [Stalkie](https://github.com/ashendilantha/stalkie) | 13 | `sites.json`: multi-signal score of at least 50 |
| [Socialscan](https://github.com/iojw/socialscan) | 2 | Sign-up APIs (GitLab, Reddit): exact "taken" answers |

**Opt-in.** These are older snapshots and tools that apply one generic rule to every site.

| Engine | Sites | Rule |
| --- | ---: | --- |
| [Enola](https://github.com/TheYahya/enola) | ~480 | Sherlock format with Enola's redirect-aware rules |
| [nexfil](https://github.com/thewhiteh4t/nexfil) | ~310 | HEAD status codes, redirect, string and API tests |
| [Aliens Eye](https://github.com/arxhr007/Aliens_eye) | ~840 | Profile-page heuristic (its feature scoring, without the ML model) |
| [sagemode](https://github.com/senran101604/sagemode) | ~130 | 200, username on the page, no soft-404 phrase |
| [thorndyke](https://github.com/rly0nheart/thorndyke) | ~230 | 200 without redirects |
| [Search4](https://github.com/0xknown/Search4) | 35 | 200 |
| [Userrecon](https://github.com/wishihab/userrecon) | 76 | Not-found phrases and 404s from `userrecon.sh` |
| [Arina-OSINT](https://github.com/AlexC-ux/Arina-OSINT) | 46 | Its checker registry (404 / 200 / markers / redirect markers) |
| [NicknameFinder](https://github.com/restanse/NicknameFinder) | 46 | 200 |
| [Gideon](https://github.com/YouVBeenHacked/gideon) | 44 | 200 |
| [netizenship](https://github.com/rahulrajpl/netizenship) | 35 | Successful response, plus a few page-text exceptions |
| [GhostTrack](https://github.com/HunxByts/GhostTrack) | 23 | 200 |

**Covered through another engine's data.** Blackbird, Naminter and recon-ng use the WhatsMyName data. vesper,
Investigo and sherlock-go use the Sherlock data. username_searcher uses the social-analyzer list.

**Not integrated.**
- **Snoop:** its database license forbids use without the author's written consent.
- **SocialPath:** it needs personal API keys for its handful of platforms.

Databases are downloaded from each project's GitHub repository on first use and cached; refresh them from the
**Engines** tab. Tools that hardcode their sites in source code (Userrecon, Arina, NicknameFinder, Gideon,
GhostTrack, netizenship) were ported into `src/Footprint.Core/Resources/hardcoded-lists.json`.

## Accuracy features

- **Control check.** When a site reports an account, Footprint also asks it about a random username. If that one
  "exists" too, the hit is downgraded to *Unclear*. With all 21 engines on, a made-up username returned 2 false hits
  out of 6,480 checks.
- **Bot-protection detection.** Cloudflare, DDoS-Guard and Incapsula pages, captchas, 429 and 999 responses become
  *Unclear* instead of a wrong verdict. The markers come from Maigret.
- **Cross-engine merging.** Results are grouped by the profile URL's host, so "Codewars" and "codewars.com" from
  two engines count as one site.
- **Confidence score.** Each found site gets a score from how many engines agree versus disagree, plus a bonus
  when a profile name or bio was extracted.
- **Per-engine site limit.** Each engine checks only its most popular sites, by rank, up to a limit you set
  (default 1,500). A default search runs about 4,200 checks in roughly 1.5–2 minutes.

## The app

- **Search.** Pick engines and categories, include adult sites only if you opt in, and watch live progress. Results
  are filtered by Found, Unclear, Not found or Error, and each shows its engine badges, confidence and extracted
  profile info. You can export JSON, CSV or a printable HTML report. Suggested username variations
  (`john.doe` → `johndoe`, `doe.john`, `jdoe`…) can be searched with one click.
- **Tools catalog.** The whole namecheckers list, searchable and filterable, showing how Footprint uses each tool.
- **Engines.** Site counts, licenses and database dates for each engine, with a button to update all databases.
- **History.** Every search is saved locally, and you can reopen one or delete it.
- **Settings.** Timeout, parallel requests, sites per engine, proxy (HTTP or SOCKS, e.g. Tor), and whether the
  control check runs.

The app uses the Windows 11 Fluent theme and follows the system's light or dark mode. Data (cached databases,
history, settings) lives in `%LOCALAPPDATA%\Footprint`.

## Build and run

You need the [.NET 10 SDK](https://dotnet.microsoft.com/download).

```powershell
dotnet run --project src/Footprint.App            # the desktop app
dotnet test                                        # unit tests (no network needed)

# Single-file, self-contained Footprint.exe:
dotnet publish src/Footprint.App -c Release -r win-x64 --self-contained -p:PublishSingleFile=true -o publish
```

CI (`.github/workflows/build.yml`) builds and tests on Linux, then publishes `Footprint.exe` on Windows as a
downloadable artifact.

### Command line (Windows, Linux, macOS)

The same engine is available as a cross-platform CLI:

```bash
dotnet run --project src/Footprint.Cli -- search johndoe
dotnet run --project src/Footprint.Cli -- search johndoe --engines maigret,sherlock --categories coding -o report.html
dotnet run --project src/Footprint.Cli -- engines      # engines and site counts
dotnet run --project src/Footprint.Cli -- catalog      # the tool list and what is integrated
dotnet run --project src/Footprint.Cli -- update       # re-download all databases
```

## Android app (Kotlin)

`android/` holds a native Android version (Android 8.0+), written entirely in Kotlin with Jetpack Compose. Its `core`
module is a Kotlin port of `Footprint.Core`: the same 21 engines, detection rules, control check, merging, reports and
history format. A search keeps running, with a progress notification, while you use other apps.

A search checks about 150 well-known networks first (`KnownSites.kt`), then everything else, and shows the profile
pictures it finds. Type a full name instead of a username to check every usual username format of it on those
networks at once, and to search Bluesky, Mastodon and GitHub for people with that name.
Names can be in any language: `Romanizer.kt` writes Arabic, Hebrew and Cyrillic names in their usual Latin spellings, and
Android's own transliterator (Android 10+) covers the rest. A name search also asks DuckDuckGo, Bing, Wikipedia, Google News and Bing News
for pages that mention the name (`WebSearch.kt`), and can show the AI modes of Google, Bing, Brave and DuckDuckGo inside the app.

Tap an engine to browse all of its site rules, and set how many sites a search checks per engine, up to all of them.

It can also search by image: choose a photo or paste an image link, and the app asks Google Lens, Yandex Images, TinEye,
SauceNAO, IQDB and trace.moe at once and shows the merged matches in one list. The photo is shrunk, stripped of its
metadata and sent to every service you leave selected. Google Lens and TinEye only answer to a browser, so their pages
run hidden inside the app; if one asks for a robot check, you can complete it there. These services offer no public
interface for this, so a change on their side can break them until the app is updated.

The app then compares each result with your photo and lists the copies, by site, under *Copies*. It compares whole
pictures (also resized, cropped or in a screenshot), not faces: another photo of the same person is not a match.

On first start the app shows its terms of use and privacy notice (`Terms.kt`) and asks for agreement.

The app logs what it does on the phone. Settings > Log > Share log sends that log as a text file, with usernames you
searched for masked.

You need JDK 17 or newer and the Android SDK (API 36).

```bash
cd android
./gradlew :core:test             # unit tests (no network needed)
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease   # signed when android/keystore.properties exists
```

`keystore.properties` contains `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Keep the keystore safe and out
of git: Android only installs an update that is signed with the same key.

## Project layout

```
src/Footprint.Core     engines, search runner, merging, reports, catalog (net10.0, cross-platform)
  Engines/             one file per ported tool; UrlListEngines.cs covers the plain URL-list tools
  Resources/           namecheckers README snapshot, hardcoded lists ported from tools without data files
src/Footprint.App      WPF desktop app (MVVM with CommunityToolkit.Mvvm)
src/Footprint.Cli      command-line front end
tests/                 xUnit tests with a fake HTTP handler
android/core           Kotlin port of Footprint.Core (plain JVM module, unit tested)
android/app            Android app (Jetpack Compose)
```

To add an engine, implement `ISiteEngine`, or subclass `DatasetEngine` for a downloadable database. Compile each
site into a `SiteDefinition` (request builder plus evaluator) and register the engine in `EngineRegistry`.

## Security notes

- Usernames are limited to `[A-Za-z0-9._-]{1,64}`. Some checks put the username in the hostname, so this stops a
  crafted name from sending requests to other hosts.
- Links from site data are opened only when they are `http` or `https`.
- HTML reports are escaped, and CSV cells are protected against spreadsheet formula injection.

## Responsible use

Use Footprint lawfully and ethically, for example to check your own exposure, protect a brand, or run an authorised
investigation. Respect each platform's terms of service and the law. A "found" result means a site's response matched
a pattern; it does not prove two accounts belong to the same person.

## Credits and licenses

Footprint is released under the MIT License. It builds on the tools and data listed above. Each database is
downloaded from its project at runtime and stays under its own license (shown in the Engines tab); none is
redistributed with Footprint, except the small hardcoded URL lists and the namecheckers README snapshot
(MIT, © soxoj).
