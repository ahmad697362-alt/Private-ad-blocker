# Saaf

**Saaf** is a free Android ad blocker with a built-in ad-blocking browser.

- **Blocks ads in other apps** with a local VPN/DNS filter. Nothing leaves your phone.
- **Built-in browser** that blocks ads and pop-ups on every site (YouTube included), with switches to turn blocking on or off.
- **Block Element:** tap anything on a page and hide it for good.
- **Downloads** go straight to your Downloads folder.
- Can be your **default browser**: links from other apps open in Saaf.
- **In-app updates:** when a new version is published you get an "Update available" popup.

## Install and update

Download the APK that matches your phone from the [Releases](../../releases) page:

| File | For |
| --- | --- |
| `app-github-universal.apk` | Works on every phone |
| `app-github-arm64-v8a.apk` | Most phones from the last few years |
| `app-github-armeabi-v7a.apk` | Older 32-bit phones |

After the first install the app tells you when a newer release exists.

## Publish a new version

1. Commit your changes (the commit message becomes the "What's new" text in the update popup).
2. Tag the commit and push the tag:
   ```bash
   git tag v1.0.1
   git push origin v1.0.1
   ```
3. GitHub Actions builds the APKs and publishes the release. Phones that run an older version show the update popup; phones that already have it do not.

## Privacy

Crash reporting is switched off and the app has no analytics. To fetch filter updates it contacts these servers:

- `filter.pwhs.app` (browser ad rules), `complier.pwhs.app` (default filter lists), `edge-dns.pwhs.app` (DNS leak test)
- GitHub releases (GeoIP database, app updates)
- Any upstream DNS server and filter-list URL you choose in the app

## License

Saaf is free software released under the **GNU General Public License v3.0**; see [LICENSE](LICENSE).
It contains code from the open-source BlockAds project (Copyright © Nguyen Quang Minh and contributors, GPL-3.0),
modified in 2026. The complete source code is in this repository.
