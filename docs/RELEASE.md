# Kineto Release Checklist

Use this list for every release. Keep the same signing key for all releases. A
different key blocks the in-place upgrade on every phone.

## 1. Prepare the version

1. Set `versionCode` in `app/build.gradle.kts` to the next whole number. It must
   be higher than the last release. Android uses it to detect an upgrade.
2. Leave `versionName` alone in the file. It comes from the git tag, for example
   `v1.3.0` becomes `1.3.0`. You can also pass
   `-PkinetoVersionName=X.Y.Z` to the build.
3. Update the "What's New" section in `README.md`.

## 2. Check the build

```bash
./gradlew assembleDebug testDebugUnitTest --console=plain
```

Both must pass before you tag.

## 3. Tag the release

```bash
git tag vX.Y.Z
git push origin vX.Y.Z
```

Use a tag that starts with `v` and follows semantic versioning (`vX.Y.Z`).

## 4. Build the signed release APK

Keep the keystore file and `keystore.properties` outside Git. The build reads
the signing values from environment variables first, then from
`keystore.properties`:

- `KINETO_STORE_FILE`
- `KINETO_STORE_PASSWORD`
- `KINETO_KEY_ALIAS`
- `KINETO_KEY_PASSWORD`

Build from the tagged commit:

```powershell
.\gradlew.bat :app:assembleRelease --console=plain
```

Output: `app/build/outputs/apk/release/app-release.apk`

Check the signing key before you upload:

```bash
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

The certificate SHA-256 must match the key used for the last release.

## 5. Test the upgrade on a phone

1. Install the previous release on a phone.
2. Set up some state: queue a file, save a PIN, pair a peer.
3. Install the new `app-release.apk` over it. Do not uninstall first.
4. Confirm the install succeeds and the app keeps its settings.
5. Check the main flows: start the server, open the PC page, preview a video
   and seek, send a file to another phone, NFC tap, QR pairing, and the widget.

If the install fails with a signature error, the key is different. Stop and fix
the key before you publish.

## 6. Write the release notes

Use this format:

```markdown
## vX.Y.Z

### New
- Short item in plain words.

### Fixed
- Short item in plain words.

### Notes
- Upgrade steps, known limits, or checksum information.
```

Add the download link and the APK file to the GitHub release.

## 7. Keep the signing key

- Do not commit the `.jks` file or `keystore.properties`.
- Store a backup of the key and its passwords in a safe place. Without the same
  key, users cannot install updates over their current Kineto app.
