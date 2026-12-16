# Making a Shift app

Any Linux app can be a Shift app. There's no store and no server: you publish your app the way you
already do, and people add it to Shift.

## 1. Mark your app as Shift-ready

Add these keys to your app's `.desktop` file:

```ini
X-Shift-App=true
# A 16:9 picture for Shift's tiles (PNG, at least 640x360). Optional.
X-Shift-Art=/app/share/myapp/shift-banner.png
```

Shift lists marked apps in the **Shift apps** row. Being marked is a promise that the app:

- runs full screen by itself,
- can be used entirely with arrow keys, Enter and Esc/Back (a TV remote) and with a game controller,
- has text readable from across a room (at least about 24 px on a 1080p screen),
- quits or returns to Shift on Esc/Back from its top level.

## 2. Publish it

Use what you like: Flathub, your own Flatpak repository, a `.deb`, or a download on your site.

## 3. Let people add it: an app list

Host a small JSON file anywhere (GitHub Pages, a gist, your site). People add its address in Shift
(Apps → Add apps from an address), and Shift installs and updates the apps it lists.

```json
{
  "name": "Example Apps",
  "apps": [
    {
      "id": "org.example.TubeTV",
      "name": "Tube TV",
      "summary": "Watch your feeds on the big screen.",
      "art": "https://example.org/tubetv/banner.png",
      "install": { "flatpak": "org.example.TubeTV", "remote": "flathub" }
    },
    {
      "id": "org.example.Quiz",
      "name": "Couch Quiz",
      "install": { "flatpakref": "https://example.org/quiz/couchquiz.flatpakref" }
    }
  ]
}
```

`install` can be `flatpak` (an app ID with an optional `remote` and `remoteUrl`) or `flatpakref` (a link
to a .flatpakref file). Flatpak keeps each app sandboxed and lets Shift update it.

## 4. Going further (coming)

Shift will offer an optional D-Bus interface, `org.shift.Shell1`, so apps can tell Shift what's playing,
add rows to Home (Continue watching, Recently added) and hand control back when Home is pressed.
