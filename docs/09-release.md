# Installing and releasing

> **Pendulum** measures periodic limb movements in sleep from a smartwatch worn at the ankle, and
> tracks the *rhythm* between them rather than their number. It measures; it does not
> interpret — figures to take to a physician, not a diagnosis and not a medical device — see
> [what this is, and what it is not](../README.md#what-this-is-and-what-it-is-not).

Two audiences, in order: someone who wants to install a release, and whoever cuts the next one.

---

## 1. Installing a release

Pendulum is two applications, one for the phone and one for the watch, and both are needed: the watch
records, the phone analyses. This section covers the files of a GitHub release. When the
[Google Play listing](https://play.google.com/store/apps/details?id=me.takohi.pendulum) is live, the
other way is to install the phone application from Play, then Pendulum from the Play Store on the
watch; until then that link answers "not found".

### What is in a release

| File | What to do with it |
|---|---|
| `pendulum-phone-<version>.apk` | Install on an Android phone, API 30 or later |
| `pendulum-watch-<version>.apk` | Install on a Wear OS watch, API 33 or later |
| `pendulum-phone-<version>.aab`, if present | Not installable. The bundle format, and not the build sent to Google Play (see [`fastlane/README.md`](../fastlane/README.md)) |
| `pendulum-watch-<version>.aab`, if present | Same |
| `SHA256SUMS.txt` | The checksums of the other files |

Both applications share the application id `me.takohi.pendulum` and are signed with the same key. That
is required: **the Wearable Data Layer only exchanges data between applications that share an id
and a signature.** Installing the phone build from a release and the watch build from a local debug
build produces two applications that will never see each other, and the failure mode is silence.
**Take both applications from the same source.** Versions 0.3.0 and 0.3.1 on GitHub are signed with the
project's own key, the Google Play version with a key held by Google: a phone application from one does
not see a watch application from the other. From 0.3.3, the APKs of a GitHub release are to be the ones
signed by Google Play, and the two sources will match. GitHub offers no APK for 0.3.2: those Google
signed for it refuse to open when they were not installed by the Play Store.

The phone application's "Install on the watch" button opens the watch's Play listing only when the
phone application was itself installed by the Play Store, and the installation guide otherwise.

### Coming from 0.3.0 or 0.3.1

Android refuses to update an application with one signed by another key. To go from 0.3.0 or 0.3.1 to
the Google Play version, or to 0.3.3 or later on GitHub:

1. save every night: open it, **Export this night › Raw bundle**, and check that the file is there (the
   Markdown and CSV reports cannot be imported);
2. uninstall Pendulum on the phone **and** on the watch — this erases what they recorded, hence
   step 1;
3. install the new version on both, and bring each file back with **Settings › Import a night bundle**.

Doing only one of the two devices leaves two applications with different signatures, which never see
each other and do not say so.

### Coming from 0.1.0 or 0.2.0

Those releases used the application id `com.pendulum`. From 0.3.0 it is `me.takohi.pendulum`, which
Android treats as another application: it does not update the old one and does not read its data.
Save the raw bundle of each night from the old application first, then uninstall `com.pendulum`
on the phone **and** on the watch, and install `me.takohi.pendulum` on both. Left side by side, the
old watch application goes on recording and sending to the old phone application, and the new one
receives nothing; the two show the same name, Pendulum.

### Verifying what you downloaded

Worth doing for a file you sideload: nobody but its publisher has checked it, and this application
reads your sleep data.

```bash
sha256sum -c SHA256SUMS.txt
```

You can also read the certificate a file was signed with:

```bash
apksigner verify --print-certs pendulum-phone-<version>.apk
```

The phone file and the watch file of one release must show the same digest, or they could not
exchange data.

- **On GitHub up to 0.3.1**, the certificate reads `CN=Pendulum`, with SHA-256 digest
  `74ab5e3d315ed4eda4eef4344d4b3e5bbbaeffdf7ea0c78cf417cf98cb4bfd9b`.
- **On Google Play, and on GitHub from 0.3.3**, it is the certificate Google Play signs this application with, digest
  `cd31fd248b5082ffabf810cea66909afb89973ca004c45c62c6f896cbf7e9202`. The digest above must not appear
  any more.

Note that `keytool -printcert -jarfile` returns nothing on these files. That is not a problem with
the signature: the APKs are signed with scheme v2/v3 only, which `keytool` does not read. Use
`apksigner`.

### Installing

```bash
# Phone, over USB
adb install pendulum-phone-<version>.apk

# Watch, over Wi-Fi debugging — developer options and Wireless debugging turned on
adb pair <watch-ip>:<pairing-port>        # once; the code, IP and port are under "Pair new device"
adb connect <watch-ip>:<port>             # the port shown on the Wireless debugging screen itself
adb -s <watch-ip>:<port> install pendulum-watch-<version>.apk
```

The pairing port and the connection port are usually different, and both are chosen by the watch:
this is not the fixed `5555` of the older `adb tcpip` method, which needs a USB connection to set
up, and the documentation requires an `adb pair` before the first `adb connect`.
Pairing is done once per computer; the connection has to be made again whenever wireless debugging
is restarted or the Wi-Fi changes ([Android documentation](https://developer.android.com/training/wearables/get-started/debug-wifi)).
The same steps, written for someone who is not a developer and including where to wear the watch, are
on the [project site](https://konsomejona.github.io/pendulum/#install).

If an install fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, a build signed with a different key is
already present: 0.3.0 or 0.3.1, or a debug build. Save the raw bundle of each night first, then uninstall it
(`adb uninstall me.takohi.pendulum`), which also deletes its data.

### What you need beyond the two applications

A **second, independent** source of sleep timing that writes to Health Connect. Without one, Pendulum
falls back on the immobility seen by the ankle sensor and marks the night as provisional; such a night
does not enter the trend, because the movements it counts and the sleep it infers would come from the
same signal. [`05-devices.md`](05-devices.md) compares twelve sources and gives a ranked
recommendation.

### First run

1. On the phone, the six setup steps, in this order: read the warning through — it cannot be passed
   until it has been scrolled to the end and its four limits ticked — then what Pendulum needs, the
   watch check (both applications installed and the watch reachable), where to wear the watch and
   the strap hole, Health Connect access to sleep sessions, and the notification permission.
2. The watch must already be paired with the phone in its companion application for step 3 to find
   it.
3. In the evening, fill in the evening record on the phone and seal it. **The watch will refuse to
   start recording until this is done**, by design: a night recorded without its context cannot be
   compared to any other night.
4. Wear the watch at the ankle, strap snug, same leg every night.
5. In the morning, put the watch on its charger. Transfer happens on its own. The recording also
   stops by itself on waking, after ten hours, or at the stop time once it has run for more than an
   hour: 10:00 local time by default, adjustable between 05:00 and 12:00 in the phone's Settings,
   from the next night the watch starts after receiving it.

**Where exactly to put it**, because a few centimetres change what the sensor can see:

![Where to wear the watch: on the front of the shin just above the ankle bones, never on the bones themselves; the case may be rotated freely in its own plane](images/where-to-wear.svg)

On the **front of the shin, just above the ankle bones** — not on a bone. The rotation of the case in
its own plane does not matter; the position along the leg does. A sensor sitting directly over the
joint axis has an effective radius near zero, so a pure ankle movement barely translates it at all
and produces almost no signal. [`02-science.md`](02-science.md) §4 gives the arithmetic: in the
model used here, the same movement reads 184 mg at a 22 cm radius and about 34 mg at 2 cm.

The instruction that matters more than the exact spot is **the same spot every night**, on the same
leg, with the strap at the same hole. Between-night comparability rests on it: the application
estimates a mechanical gain from body turns during the night, which is a subdued correction, not a
strong one, and a strap moved by one hole changes the amplitude the sensor sees.

Nothing aggregate appears before **three eligible nights**. That is not a loading state and there is
no way to override it: in untreated patients measured in a sleep laboratory, the hourly count varies
by 43.2 % on average from one night to the next (Skeba et al. 2016), so a single night carries no
information about a trend.

---

## 2. Cutting a release

### One-time setup

**Two keys are involved, and only one of them is held here.** What people install from Google Play,
and from GitHub starting with 0.3.3, is signed by Google Play, with a key Google generates and keeps (Play App Signing); the build sent to Play is
signed with a separate upload key ([`fastlane/README.md`](../fastlane/README.md)). The key described
below is the project's own, the one `release.yml` signs with. It signed every published APK up to
0.3.1, and no application signed with it can be updated by one signed by Google Play.

To set up a copy of the workflow, generate a key and keep it somewhere you will not lose it. **If it is
lost, no future build can update one it signed** — Android identifies an application by its signature.

```bash
keytool -genkeypair -v \
  -keystore release.keystore -alias pendulum \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype PKCS12
```

Then add four repository secrets, under **Settings → Secrets and variables → Actions**:

| Secret | Value |
|---|---|
| `PENDULUM_KEYSTORE_BASE64` | `base64 -w0 release.keystore` (macOS: `base64 -i release.keystore`) |
| `PENDULUM_KEYSTORE_PASSWORD` | The store password |
| `PENDULUM_KEY_ALIAS` | `pendulum`, unless you chose otherwise |
| `PENDULUM_KEY_PASSWORD` | The key password, if different from the store password |

The keystore is never committed. It is written to the runner's working directory, used, and deleted
in an `always()` step so that a failed build does not leave it behind.

### Releasing

```bash
git tag v0.3.3
git push origin main --tags
```

**There is no version to bump by hand.** Both modules read `versionCode` and `versionName` from
`rootProject.extra`, which the root build fills from `-Ppendulum.versionCode` and
`-Ppendulum.versionName`, and the workflow derives the two from the tag: `v1.2.3` gives the name
`1.2.3` and the code `10203`, monotonic for as long as minor and patch stay below 100. A local build
passing neither property carries `0.0.0-dev` and code 1, which is what tells a hand-built artefact
apart from a released one. A ref that does not read as `vMAJOR.MINOR.PATCH` is refused in the first
second rather than published as version 0.

The phone carries that code as it is, the watch carries it plus 1 000 000: `v1.2.3` gives the phone
10203 and the watch 1010203. Google Play requires a version code unique across form factors under
one package, and both applications are one package there; the Data Layer, for its part, depends on
the application id and the signature, not on the version code. The root build refuses a code of
1 000 000 or more, so the two ranges never meet.

Running the workflow by hand — Actions → Release → Run workflow — takes the tag from the input, for
the checkout **and** for the version. That matters because the branch chosen in "Use workflow from"
is not the thing being released: a manual run publishes the version of the tag typed in.

The tag triggers [`release.yml`](../.github/workflows/release.yml), which runs every module's unit
tests plus the release-variant guard rails and lint, refuses to publish if any of them fails or if
one of those tasks produced no report at all, builds four artifacts signed with the project's own key,
computes their hashes, and attaches everything to a draft GitHub release.

**From 0.3.3 the workflow's APKs are not the ones to hand out.** They carry the project's own key, and
the release page says its APKs are signed by Google Play. After the same version has been uploaded to
Play, download the phone and watch APKs that Play signed (Play Console, App bundle explorer), replace
the two APKs of the release with them, and write `SHA256SUMS.txt` again over the files actually
attached, then publish it. The workflow leaves the release as a **draft** for that reason. Check both
files with `apksigner verify --print-certs`: same digest on both, and not the old one of §1.

**Then install both by hand and open them before publishing.** Google Play adds an installer check to the
APKs it signs unless it is turned off (Play Console, Protected with Play, automatic protection), and an
APK that carries it does not open when it was not installed by the Play Store: the phone shows
"Something went wrong", the watch sends to the Play Store. That is what kept 0.3.2 off GitHub.

### Why the release job refuses to fall back to debug signing

If the secrets are missing, the job fails rather than producing an unsigned or debug-signed
artifact. A debug-signed APK published as a release installs and runs — and then can never
be upgraded, because the release key will not match. Failing at build time is cheaper than
discovering this after people have installed it.

The keystore and the store password are checked for that before anything is built, and **a blank
value counts as a missing one**: a secret that was never created still reaches the runner as an
empty string, not as an absent variable. The same reading applies in the two `build.gradle.kts`,
which is what makes the last two rows of the table above true — leave the alias unset and it really
does fall back to `pendulum`, leave the key password unset and it really does fall back to the store
password, instead of the signer being handed an empty string twenty minutes into the job.

### No test is allowed to fail

The project tolerated one failure by name for a long time, T6, and this section used to say so —
"T6, and only T6" — long after the workflows had stopped doing it. That exception no longer exists:
T6 passes since its denominator was redefined, and the under-count it excluded became a published,
monitored quantity of its own, T22. The history is in [`07-validation.md`](07-validation.md) §4.1.
The stale paragraph was not harmless: a contributor who saw T6 red after touching the detector and
read here that this was the documented state would have stopped looking for the regression, and
someone cutting a release would have expected the tag to publish over it. It does not.

Both workflows now go through [`tools/ci/verifier-tests.py`](../tools/ci/verifier-tests.py), which
fails on any red test — and also when Gradle produced **no** report at all, the case of a
compilation error, which reading the XML reports alone would let through as a silent success. It is
given **one glob per test task** rather than one glob over the runner, so each task named answers
for itself: a module whose test source set stops compiling is caught by its own empty report instead
of being covered by the hundreds of tests another module did run. Do not reintroduce a named
exception under another form.
