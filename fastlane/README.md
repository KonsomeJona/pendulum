# Play Store metadata

Store listing text and screenshots, in the layout Fastlane's `supply` expects, so that a listing can
be assembled without retyping anything. Nothing here uploads on its own — see below for why that is
deliberate.

```
fastlane/metadata/android/<locale>/
  title.txt              30 characters maximum
  short_description.txt  80 characters maximum
  full_description.txt   4000 characters maximum
  changelogs/<code>.txt  500 characters maximum, named after versionCode
  images/phoneScreenshots/
  images/wearScreenshots/
```

Locales: `en-US`, `fr-FR`. The French is written, not translated. That was originally justified by
the interface being in French; **the interface is in English now**, and the reason has changed
rather than disappeared: a machine-translated listing reads exactly like what it is, and a listing
about a sleep disorder is the last place to sound automated. The French listing therefore stays
hand-written, and it should say plainly that the application itself is in English.

## Publishing is not automated, on purpose

The release workflow builds and signs the two AABs and attaches them to a GitHub release. It does not
push them to Play. The reason is not laziness:

**A health application does not get published by a cron job.** Play requires a Health apps
declaration form, and the answers are a legal commitment about intended use. Someone has to read the
questions and answer them.

**The decision to publish on Play was taken by the maintainer on 2026-12-18**, and the metadata here
is what it uses. The regulatory question it raises remains: sideloading is outside the scope of the EU Medical Device Regulation, which applies to
placing a device on the market, and a store listing is placing it on the market. An application that
produces a figure about a sleep disorder could be read as falling under Annex VIII rule 11, and a
disclaimer does not change that — the regulator judges the claimed purpose, not the small print. That
is why the listings keep to what the application measures and say, near the top, what it is not.

The upload, once the declarations below are done, is:

```bash
fastlane supply --package_name me.takohi.pendulum --aab pendulum-phone-<version>.aab --track internal
fastlane supply --package_name me.takohi.pendulum --aab pendulum-watch-<version>.aab --track wear:internal
```

The AAB names are those `release.yml` attaches to the GitHub release. The watch application is a
second AAB under the same `applicationId`, `me.takohi.pendulum`; it goes to the Wear OS form
factor track, named `wear:internal` in the Play Developer API. That name is from Google's API
documentation and has not been exercised by an upload from this repository: check it against the
Console before the first upload.

## Store listing constraints already handled

- Both titles are under 30 characters, both short descriptions under 80. Checked, not assumed —
  the first drafts were over.
- Every listing states, in its first lines, what the application is (a measurement tool that produces a
  real measurement) and what it is not (a medical device, an official health application, a
  diagnosis). Both halves are near the top, not at the bottom: Play truncates the full description in
  the list view, and a qualification below the fold is one nobody reads.
- The **512×512 listing icon** is in place for both locales (`images/icon.png`), and both
  applications carry a launcher icon of their own rather than the system default.
- The screenshots are real captures of the running application, not renderings. They come from
  `docs/images/screenshots/`, which is the same set the documentation shows.

## What is still missing before a listing could go live

- A **feature graphic**, 1024×500, which Play requires and which does not exist.
- ~~A privacy policy at a public URL~~ — now `docs-site/privacy.html`, served at
  <https://konsomejona.github.io/pendulum/privacy.html> once the site is published. Check that URL
  answers 200 before entering it in the Console.
- The **Health apps declaration form**, discussed above. Answers are a legal commitment; they are
  the maintainer's to give.
- The other declarations of the **App content** page, listed below, which a reviewer will compare with
  the manifest.

## Declarations in the Play Console

Everything below was read from the merged **release** manifests of `:phone` and `:wear`
(`processReleaseMainManifest` output), not from the source manifests.

**Health apps**: declared as a health application (sleep measurement); not a medical device, no
diagnosis, see the regulatory paragraph above.

**Health Connect permissions** (phone). The Console asks for a justification for each; the wording
below is drawn from the comments of `phone/src/main/AndroidManifest.xml`.

| Permission | Justification |
|---|---|
| `READ_SLEEP` | Reads the sleep sessions and stages written by the user's sleep-tracking source, to compare them with the night's leg movements. Read only; nothing is written to Health Connect. |
| `READ_HEALTH_DATA_IN_BACKGROUND` | `SleepFetchWorker` reads the night's sleep after the recording ends, with the application closed: the source writes to Health Connect when its own battery policy decides. Without it the read fails silently outside the foreground. |
| `READ_HEALTH_DATA_HISTORY` | Beyond 30 days, reading data written by another application is refused. `RescoreAllWorker` re-reads the sleep of every night when the analysis is recomputed over a campaign longer than a month. |

The privacy policy states the limited use of this data (no advertising, no sale, no transfer, used
only for the visible features); it is `docs-site/privacy.html`, section Health information. Google's
Play policy text (Permissions and APIs that Access Sensitive Information, Health Connect) was read on
2026-12-18: it requires a privacy policy that reflects the limited use and forbids selling or
transferring the data to advertising platforms, data brokers or resellers, using it to serve ads, or
using it for credit decisions. It does not prescribe a fixed sentence to copy.

**Foreground service** (`:wear`): type `health`, permission `FOREGROUND_SERVICE_HEALTH`, declared on
`RecordingService`. It records the accelerometer for the whole night; the user starts it, and a
notification stays visible while it runs. `HIGH_SAMPLING_RATE_SENSORS` is the permission that qualifies
it without a runtime prompt. The phone has no foreground service. The Console asks, per foreground
service type, for a description **and a short video** of the feature: record one showing a recording
started from the watch and its notification before the first submission.

**Other permissions in the merged manifests**: `POST_NOTIFICATIONS` (both), `WAKE_LOCK` and
`RECEIVE_BOOT_COMPLETED` (watch: resume a recording after a reboot; phone: added by WorkManager),
`FOREGROUND_SERVICE` and `ACCESS_NETWORK_STATE` (both: added by WorkManager, which also adds
`FOREGROUND_SERVICE` on the phone). `ACCESS_NETWORK_STATE` is not the network permission: it only
lets the system report whether a network is up.

## Data safety

**Answer: No data collected or shared.** (The section "Does your app collect or share any of the
required user data types?" is answered **No**. The Security practices questions then do not appear.)
Line by line:

- **No `INTERNET` permission.** Measured on the merged release manifests of `:phone` and `:wear`
  after the changes of this branch: none. Neither application can open a connection of its own.
  CI checks it on every run: `ci.yml` merges both release manifests and
  `tools/ci/verifier-manifestes.py` fails if either declares `INTERNET` or carries another package
  than `me.takohi.pendulum`.
- **Watch to phone: end-to-end encrypted.** The Wearable Data Layer carries the recording by Bluetooth
  — encrypted by the Bluetooth link, whose keys exist only on the two paired devices, as managed by
  Google Play services; this is our reading, not a sentence of Google's — or, without Bluetooth,
  through Google's servers; Google's documentation states that data
  transferred through Google Cloud is end-to-end encrypted
  (<https://developer.android.com/training/wearables/data/overview>). Play's definition is that
  "collect" means "transmitting data from your app off a user's device", and that user data sent off
  device but unreadable by anyone other than the sender and the recipient as a result of end-to-end
  encryption does not need to be disclosed
  (<https://support.google.com/googleplay/android-developer/answer/10787469>). The two ends are the
  same user's watch and phone.
- **Health Connect is read on the device.** It is a local read by the phone application; nothing is
  sent from it.
- **Export and import are started by the user.** The export screen writes to a location the user picks
  in the system file picker; the import reads a file the user picks. Play's definition of sharing
  excludes a transfer "based on a specific user-initiated action" that the user reasonably expects.
- **No third-party SDK** that collects or sends anything: no Firebase, analytics, crash reporting,
  advertising or HTTP client in any module.
- **Backup and device transfer are excluded** for both applications (`dataExtractionRules`,
  `fullBackupContent`).

Confidence: medium. The reading that an end-to-end encrypted route through Google's servers is not a
"collection" rests on the exemption quoted above and on Google's own description of the Data Layer.

**The cautious alternative**, if Play or the maintainer judges that the Data Layer's cloud route is a
transmission: declare **Health and fitness**, health info and fitness info, as **collected**, not
shared, not ephemeral, required, purpose App functionality; data is encrypted in transit; users can
request deletion (Settings, *Erase all data*, or uninstall). Only the watch's raw recording and
telemetry cross the Data Layer; the evening form, questionnaire answers and Health Connect data
stay on the phone. This over-declares: the listing would show that the application collects health
data.

**Ads**: No. **Target audience**: the maintainer's choice; the application is not aimed at children.
