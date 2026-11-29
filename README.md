# RingMe

Ring a phone on your Wi-Fi so you can find it. Ringing uses the alarm stream at full volume and vibrates for 30 seconds, or until you press Stop.

## Install on a phone

1. Open the repo's **Releases** page on the phone and download `RingMe-vX.Y.apk`.
2. Open the file. If Android asks, allow your browser or file manager to **install unknown apps**.
3. Open RingMe once and allow notifications. It keeps running in the background and starts again after a reboot.
4. Recommended: Settings → Apps → RingMe → Battery → **Unrestricted**, so the system doesn't kill it.

Every APK is signed with the same key, which is committed at `keystore/ringme.jks`. A new release installs over the old one, so you never need to uninstall first.

## Ring from your Mac

```sh
python3 mac/ringme.py
```

This opens http://localhost:8080. It finds phones automatically using the Mac's built-in `dns-sd`, and nothing needs installing. If your network blocks discovery, add a phone by its IP address, which the RingMe app shows on its screen. Manually added phones are saved in `~/.ringme.json`.

Options: `--port 9000`, `--no-browser`.

## Phone API

`http://<phone-ip>:8765/ring`, `/stop`, `/status`

## Making a release

```sh
git tag v1.1
git push --tags
```

GitHub Actions builds the APK and attaches it to a new release. Pushes to `main` also build one, which you can download from the run's artifacts.

Local build: `./gradlew assembleRelease`
