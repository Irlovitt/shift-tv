# Shift TV apps: making, publishing and verifying them

Status: draft v1 · applies to Shift TV for Linux and Shift TV for Fire TV / Android TV

Anyone can make a Shift TV app. There is **no store and no Shift TV server**. Developers publish apps where
they already do (GitHub, Flathub, their own website), people add those apps to Shift TV, and Shift TV checks
on the device itself who published each app before installing it.

This document covers:

1. [What a Shift TV app is](#1-what-a-shift-tv-app-is)
2. [Only Shift TV apps appear in Shift TV](#2-only-shift-tv-apps-appear-in-shift-tv)
3. [The `shifttv.json` manifest](#3-the-shifttvjson-manifest)
4. [App lists: publishing without a store](#4-app-lists-publishing-without-a-store)
5. [Trust levels](#5-trust-levels)
6. [Verified source: open-source apps](#6-verified-source-open-source-apps)
7. [Verified publisher: companies and closed-source apps](#7-verified-publisher-companies-and-closed-source-apps)
8. [Signed: a consistent key without other proof](#8-signed-a-consistent-key-without-other-proof)
9. [What Shift TV checks when installing](#9-what-shift-tv-checks-when-installing)
10. [Updates and pinning](#10-updates-and-pinning)
11. [Permissions and the sandbox](#11-permissions-and-the-sandbox)
12. [Recalls and protected names](#12-recalls-and-protected-names)
13. [Developer quick start](#13-developer-quick-start)
14. [What this does and doesn't protect against](#14-what-this-does-and-doesnt-protect-against)

---

## 1. What a Shift TV app is

A Shift TV app is an ordinary app for its platform that also:

- works fully with a TV remote (arrow keys, OK/Enter, Back/Esc) and with a game controller,
- runs full screen, with text readable from across a room (about 24 px or more at 1080p),
- returns to Shift TV (quits or goes back) on Back/Esc from its top level,
- ships a `shifttv.json` manifest (section 3).

| Platform | Package format | Sandbox |
|---|---|---|
| Linux | Flatpak (`.flatpak` bundle, a `.flatpakref`, or a Flatpak repository such as Flathub) | Flatpak sandbox with declared permissions |
| Fire TV / Android TV | APK (or APK set) | Android's app isolation and permissions |

One app can have both, listed together under one identity.

## 2. Only Shift TV apps appear in Shift TV

**On Linux, Shift TV shows Shift TV apps and nothing else.** Ordinary desktop apps installed on the PC
(LibreOffice, a terminal, a desktop browser) never appear on Home, in the Apps grid or in Games, because
they aren't built for a TV and a remote. An app appears only when its package meets every one of these:

| Requirement | Where | Rule |
|---|---|---|
| Installed through Flatpak | system (`/var/lib/flatpak`) or the user's (`~/.local/share/flatpak`) | |
| Manifest | `/app/share/shifttv/shifttv.json` inside the package | `"schema": 1`; `id` equal to the Flatpak ID; a `name` |
| TV promise | the manifest's `tv` section | `"remote": true` and `"fullscreen": true` (`"controller": true` if it also works with a game controller) |
| Tile picture | `/app/share/shifttv/banner.png` inside the package | PNG, 16:9, at least 640x360 (1280x720 recommended) |
| Publisher match | the manifest | if `publisher` is set, `id` starts with the reversed domain |

An app that has a manifest but fails a rule is left out, and Shift TV writes the reason to its log once
(for example `org.example.App is not shown in Shift TV: banner.png must be 16:9 and at least 640x360`), so
developers can see what to fix. An app with no manifest is simply not a Shift TV app and isn't mentioned.

The app's desktop entry is still used to start it (its `Exec`, or `flatpak run <id>` when it has none)
and for its `Categories` (`Game` puts it on the Games tab), but its name comes from the manifest.

The `tv` promises are the developer's word that the app meets section 1. Shift TV can't prove them by
looking at the package; who stands behind that word is what trust levels (sections 5 to 9) are for.

**Fire TV / Android TV:** Shift TV's Home shows every TV app, because Fire TV apps are already built
for the remote. Shift TV apps there are marked in `AndroidManifest.xml`, inside `<application>`:

```xml
<meta-data android:name="org.shifttv.app" android:value="true" />
```

and Shift TV lists them in a **Shift TV apps** row ahead of other apps. Shift TV uses the app's
`android:banner` (320x180) as its tile.

## 3. The `shifttv.json` manifest

Each app has a manifest, either inside the package (Linux: `/app/share/shifttv/shifttv.json`; Android:
`assets/shifttv.json`) or linked from the app list (section 4). The copy in the app list is what Shift TV
shows **before** installing; the copy in the package must match it on `id`, `publisher` and `source`.

```json
{
  "schema": 1,
  "id": "org.example.TubeTV",
  "name": "Tube TV",
  "summary": "Watch your feeds on the big screen.",
  "publisher": "example.org",
  "source": "https://github.com/example/tubetv",
  "art": "https://example.org/tubetv/banner.png",
  "tv": { "remote": true, "fullscreen": true, "controller": true },
  "permissions": ["network", "controllers"],
  "packages": {
    "linux": { "flatpak": "org.example.TubeTV", "remote": "flathub" },
    "android": { "apk": "https://github.com/example/tubetv/releases/download/v1.4.0/tubetv.apk", "package": "org.example.tubetv" }
  }
}
```

| Field | Meaning |
|---|---|
| `id` | Reverse-domain ID. Must start with the reversed `publisher` domain when one is given (`example.org` → `org.example.`). |
| `publisher` | Optional. The domain that vouches for this app (section 7). |
| `source` | Optional. The public source repository (section 6). |
| `tv` | Required. The TV promise (section 2): `remote` and `fullscreen` must be `true`; `controller` is optional. |
| `permissions` | What the app needs, in Shift TV's plain-language vocabulary (section 11). |
| `packages` | Where to get each platform's build. |

## 4. App lists: publishing without a store

A developer hosts one JSON file at any HTTPS address (GitHub Pages, a gist, their website). People add
that address in Shift TV (**Apps → Add apps from an address**), and Shift TV shows, installs and updates the
apps it lists.

```json
{
  "schema": 1,
  "name": "Example Apps",
  "publisher": "example.org",
  "apps": [
    { "manifest": "https://example.org/tubetv/shifttv.json" },
    { "manifest": "https://example.org/couchquiz/shifttv.json" }
  ]
}
```

- Shift TV re-reads each list about once a day to find updates.
- A list is only an index. Being on a list proves nothing; every app is verified on its own (section 9).
- A publisher may host its list at `https://<domain>/.well-known/shifttv-apps.json`. Then people can add
  the publisher by typing just the domain, for example `plex.tv`.

## 5. Trust levels

Shift TV places every app in one of four levels and shows it on the install screen.

| Level | What's proven | Typical app | Shift TV's behavior |
|---|---|---|---|
| **Verified source** | Built from a specific public repository and commit, by that repository's own build service | Open-source community apps | Installs normally; shows the repository |
| **Verified publisher** | Signed with a key that a domain vouches for | Plex and other companies, closed or open source | Installs normally; shows "Published by *domain*" |
| **Signed** | Signed with a consistent key that nothing else vouches for | Hobby closed-source apps | Installs after a notice that the publisher can't be confirmed |
| **Unverified** | Nothing | — | Blocked unless *Allow unverified apps* is on in Advanced settings (off by default, PIN-protected if a parental PIN is set) |

An app that meets several levels shows the strongest one. Permissions (section 11) are shown at
every level.

## 6. Verified source: open-source apps

Proves: *this exact file was built from this public repository at this commit, by this build
workflow*. A developer can't quietly ship a binary that differs from their public code.

**Mechanism:** build provenance attestations signed through [Sigstore](https://www.sigstore.dev/)
with the build service's identity:

- GitHub Actions with GitHub artifact attestations
  ([`actions/attest-build-provenance`](https://github.com/actions/attest-build-provenance)).
- GitLab CI with Sigstore keyless signing (equivalent identity fields).

**What Shift TV checks:**

1. Computes the package's SHA-256.
2. Fetches the attestation for that digest. On GitHub:
   `GET https://api.github.com/repos/{owner}/{repo}/attestations/sha256:{digest}` (public for public
   repositories), or a `.sigstore.json` bundle published next to the package.
3. Verifies the bundle with Sigstore's trust root, which ships inside Shift TV and updates with Shift TV:
   - the signing certificate chains to Sigstore's Fulcio authority,
   - the certificate's OIDC issuer is `https://token.actions.githubusercontent.com` (GitHub) or the
     GitLab equivalent,
   - the certificate's identity is a workflow in the repository named in `source`
     (`https://github.com/{owner}/{repo}/.github/workflows/...`),
   - the signature has an inclusion proof in Sigstore's public transparency log (Rekor),
   - the attestation's subject digest equals the package's SHA-256.
4. Records the commit and workflow for display ("Built from example/tubetv at a1b2c3d").

**Requirement:** `source` must be a public repository on a supported build service. Packages built
anywhere else can reach *Signed*, or *Verified publisher* if a domain vouches for their key.

## 7. Verified publisher: companies and closed-source apps

Proves: *the organization that controls this domain published this app*. It doesn't reveal or judge
the code.

### 7.1 The publisher file

The publisher hosts, over HTTPS on its own domain:

`https://<domain>/.well-known/shifttv-publisher.json`

```json
{
  "schema": 1,
  "name": "Plex",
  "keys": [
    { "id": "2026-a", "type": "ed25519", "public": "base64…", "status": "active" },
    { "id": "2024-a", "type": "ed25519", "public": "base64…", "status": "retired" }
  ],
  "android": {
    "packages": ["com.plexapp.android"],
    "cert_sha256": ["AB:CD:…"]
  },
  "linux": {
    "flatpak_ids": ["tv.plex.PlexHTPC"]
  },
  "github_orgs": ["plexinc"]
}
```

Shift TV fetches this file straight from the domain, with normal certificate checks and no redirects to
other domains. Only whoever controls the domain can put it there, and that is the proof.

### 7.2 Ways a package can match the publisher

A package counts as published by the domain if any of these holds:

| Platform | Match |
|---|---|
| Android | The APK's signing certificate SHA-256 is in `android.cert_sha256` **or** in the domain's existing Android Digital Asset Links file (`/.well-known/assetlinks.json`) for that package name. Many companies already publish the latter, so they need to do nothing. |
| Linux | A detached signature (section 7.3) verifies against an `active` key. |
| Linux, from Flathub | The app is on Flathub with Flathub's **verified** badge for this domain, and its ID is in `linux.flatpak_ids`. |
| Either | A Sigstore attestation (as in section 6) whose workflow belongs to an organization in `github_orgs`. This also works for private repositories on GitHub plans that support attestations there; the code stays private, only the organization is shown. |

### 7.3 Detached signatures

For packages not covered by the platform's own signing:

- File: `<package file>.shifttvsig`, next to the package.
- Content (JSON): `{ "key": "2026-a", "sha256": "<hex digest>", "sig": "<base64 Ed25519 signature>" }`
- The signature covers the UTF-8 string `shifttv-package-v1\n<id>\n<sha256 hex>`, so a signature can't be
  reused for a different app ID.

### 7.4 Key rotation

- A publisher adds a new key with `"status": "active"` and marks the old one `"retired"`.
- Packages signed with a `retired` key still verify (older versions keep working); new installs and
  updates must use an `active` key.
- A key marked `"status": "revoked"` invalidates every package signed with it.
- The publisher's domain is the **only** place a new key is accepted from.

## 8. Signed: a consistent key without other proof

For developers without a domain or a supported build service:

- **Linux:** a detached signature (section 7.3) with a key embedded in the app list entry.
- **Android:** the APK's normal signing certificate.

Shift TV pins the key on first install (section 10), so later updates must come from the same developer.
It can't tell people who that developer is, and the install screen says so.

## 9. What Shift TV checks when installing

In order; any failure stops the install with a plain explanation.

1. **Recall list:** the app ID, package digest, key and publisher aren't recalled (section 12).
2. **Download:** the package is downloaded over HTTPS, and its SHA-256 is computed.
3. **Manifest:** the manifest inside the package matches the listed one on `id`, `publisher` and `source`.
4. **ID and publisher:** if `publisher` is set, `id` starts with the reversed domain (Android: the
   package name is listed in the publisher file).
5. **Protected names:** the display name isn't confusingly similar to a protected name unless the
   publisher is that name's domain (section 12).
6. **Level:** Shift TV tries Verified source (section 6), then Verified publisher (section 7), then Signed
   (section 8), and takes the strongest that passes.
7. **Pinning:** for updates, the identity matches the one pinned at first install (section 10).
8. **Install screen:** shows name, art, trust level ("Built from …" / "Published by …" / "Publisher not
   confirmed"), and permissions (section 11). The person confirms.
9. **Install:** Linux through Flatpak; Android silently through Shift TV's one-press setup, or through
   Android's installer otherwise.

All checks run on the device. Shift TV contacts only the app's own addresses, GitHub's or GitLab's
attestation API, Sigstore's public log, and Shift TV's own GitHub repository for the recall list.

## 10. Updates and pinning

At first install Shift TV records the app's **identity**:

| Level | Pinned identity |
|---|---|
| Verified source | Repository + workflow path |
| Verified publisher | Publisher domain |
| Signed | Key (Linux) or signing certificate (Android) |

Every update must show the same identity, or Shift TV refuses it and explains why. Android also enforces
same-certificate updates itself. A legitimate change (moving to a new repository, being bought by
another company) needs the person to reinstall the app and approve the new identity.

## 11. Permissions and the sandbox

Verification shows who made an app, not what it does. Permissions limit what it **can** do.

Shift TV's permission vocabulary, as shown on the install screen:

| `shifttv.json` value | Shown as | Linux (Flatpak) | Android |
|---|---|---|---|
| `network` | Uses the internet | `--share=network` | `INTERNET` |
| `controllers` | Uses game controllers and remotes | `--device=input` | (built in) |
| `videos`, `music`, `pictures` | Reads your Videos / Music / Pictures | `--filesystem=xdg-videos:ro` etc. | Media permissions |
| `files` | Reads and changes all your files | `--filesystem=home` / host | `MANAGE_EXTERNAL_STORAGE` |
| `microphone` | Uses the microphone | `--socket=pulseaudio` with input | `RECORD_AUDIO` |
| `camera` | Uses the camera | `--device=all` | `CAMERA` |
| `bluetooth` | Uses Bluetooth | `--allow=bluetooth` | Bluetooth permissions |
| `local-network` | Finds devices on your home network | `--share=network` | Nearby / multicast |
| `background` | Keeps running in the background | (none) | Foreground services |

Rules:

- **Linux:** Shift TV compares the Flatpak's actual permissions with the manifest. If the package asks for
  more than the manifest lists, Shift TV shows the package's real permissions, flags the mismatch, and
  treats the app as one level lower.
- **Android:** Shift TV reads the APK's requested permissions before installing and shows them the same
  way. Android asks again at run time for the sensitive ones. Shift TV can't remove a permission an APK
  declares, only show it before install.
- **Wide access** (`files`, `camera`, `microphone`) always gets its own line in bold, whatever the level.

## 12. Recalls and protected names

Two plain files in Shift TV's own GitHub repository. No server; Shift TV downloads them about once a day and
also ships a copy in each release.

**`trust/recalls.json`**: things Shift TV refuses to install, and warns about if already installed:

```json
{
  "schema": 1,
  "updated": "2026-12-15",
  "apps": [{ "id": "org.bad.App", "reason": "Malware found in version 2.1" }],
  "digests": ["sha256:…"],
  "keys": ["ed25519:base64…"],
  "android_certs": ["AB:CD:…"],
  "publishers": ["fake-plex-app.com"]
}
```

**`trust/protected-names.json`**: well-known names and their real domains:

```json
{ "schema": 1, "names": { "Plex": "plex.tv", "Jellyfin": "jellyfin.org", "Kodi": "kodi.tv", "Netflix": "netflix.com" } }
```

An app whose name contains or closely resembles a protected name (case-insensitive, with look-alike
characters such as `I`/`l` and `0`/`O` normalized) installs only if its publisher is that name's domain;
otherwise Shift TV warns clearly and treats it as **Unverified**.

Both files change only through public, reviewed commits, so every change is visible.

## 13. Developer quick start

### Open source on GitHub (Verified source)

1. Add `shifttv.json` (section 3) to your repository and package.
2. Put `shifttv.json` and a 16:9 `banner.png` in `/app/share/shifttv/` inside the Flatpak (section 2).
3. Build in GitHub Actions and attest the outputs:

```yaml
name: Release
on:
  push:
    tags: ["v*"]
permissions:
  contents: write
  id-token: write      # lets the workflow sign through Sigstore
  attestations: write  # stores the attestation on GitHub
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      # … build tubetv.flatpak and/or tubetv.apk …
      - uses: actions/attest-build-provenance@v2
        with:
          subject-path: |
            tubetv.flatpak
            tubetv.apk
      - uses: softprops/action-gh-release@v2
        with:
          files: |
            tubetv.flatpak
            tubetv.apk
```

4. Publish an app list (section 4) and share its address.

### A company with a domain (Verified publisher)

1. Host `/.well-known/shifttv-publisher.json` (section 7.1). For Android, an existing
   `assetlinks.json` already covers your APKs.
2. Sign Linux packages (section 7.3) or publish them on Flathub with verification.
3. Optionally host `/.well-known/shifttv-apps.json`, so people can add you by typing your domain.

## 14. What this does and doesn't protect against

**Protects against:**

- Modified or swapped downloads, and fake mirrors.
- Look-alike apps pretending to be a known publisher.
- Hijacked update channels: updates must match the identity pinned at first install.
- A binary that secretly differs from its public source (Verified source).
- Known-bad apps, keys and publishers, through the recall list.

**Does not protect against:**

- Malicious code published openly: open source isn't the same as audited. The sandbox and permission
  screen are the defense here.
- A real publisher's own behavior, such as data collection in a closed-source app. Verification proves
  who, not what.
- A publisher whose domain, signing key or build pipeline is compromised, until it's discovered and
  recalled.
- Apps installed outside Shift TV (sideloaded APKs, software installed with a package manager). Shift TV can
  mark them as "installed outside Shift TV" but doesn't check them.
