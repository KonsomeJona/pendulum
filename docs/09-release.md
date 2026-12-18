# Installing and releasing

> **Pendulum** measures periodic limb movements in sleep from a smartwatch worn at the ankle, and
> tracks the *rhythm* between them rather than their number. It measures; it does not
> interpret — a real measurement to take to a physician, not a diagnosis and not a medical device — see
> [what this is, and what it is not](../README.md#what-this-is-and-what-it-is-not).

Two audiences, in order: someone who wants to install a release, and whoever cuts the next one.

---

## 1. Installing a release

Pendulum is also published on Google Play, under the same application id: install the phone
application from Play, then install Pendulum from the Play Store on the watch. This section is for
the other way, the files of a GitHub release.

### What is in a release

| File | What to do with it |
|---|---|
| `pendulum-phone-<version>.apk` | Install on an Android phone, API 30 or later |
| `pendulum-watch-<version>.apk` | Install on a Wear OS watch, API 33 or later |
| `pendulum-phone-<version>.aab` | Not installable. This is the format the Play Store consumes |
| `pendulum-watch-<version>.aab` | Same |
| `SHA256SUMS.txt` | Covers all four |

Both applications share the application id `me.takohi.pendulum` and are signed with the same key. That is
not incidental: **the Wearable Data Layer only exchanges data between applications that share an id
and a signature.** Installing the phone build from a release and the watch build from a local debug
build produces two applications that will never see each other, and the failure mode is silence.
The same holds between Google Play and a release: Google Play signs its copies with a key of its
own, so a Play build and a GitHub build do not carry the same signature. Take both halves from the
same source — both from Play, or both from the same release. The phone application's "Install on the
watch" button follows that rule: it opens the watch's Play listing only for a phone application
installed from Play, and the installation guide otherwise.

### Coming from 0.1.0 or 0.2.0

Those releases used the application id `com.pendulum`. From 0.3.0 it is `me.takohi.pendulum`, which
Android treats as another application: it does not update the old one and does not read its data.
Export your nights from the old application first (keep the files), then uninstall `com.pendulum`
on the phone **and** on the watch, and install `me.takohi.pendulum` on both. Left side by side, the
old watch application goes on recording and sending to the old phone application, and the new one
receives nothing; the two show the same name, Pendulum.

### Verifying what you downloaded

Worth doing. This is a health-adjacent application that reads your sleep data, and it is distributed
both through Google Play and by sideloading; a sideloaded file has had no store review.

```bash
sha256sum -c SHA256SUMS.txt
```

You can also check that a release was signed with the project's key rather than someone else's:

```bash
apksigner verify --print-certs pendulum-phone-<version>.apk
```

The certificate should read `CN=Pendulum` with SHA-256 digest
`74ab5e3d315ed4eda4eef4344d4b3e5bbbaeffdf7ea0c78cf417cf98cb4bfd9b`. Both applications carry the same
one — they have to, or they could not exchange data.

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
already present — typically a debug build. Uninstall it first (`adb uninstall me.takohi.pendulum`), which
also deletes its data.

### What you need beyond the two applications

A **second, independent** source of sleep timing that writes to Health Connect. Pendulum does not
estimate your sleep period from the ankle sensor, because the movements it counts and the sleep it
would infer come from the same signal, and a metric whose numerator and denominator are
anti-correlated amplifies its own effect. [`05-devices.md`](05-devices.md) compares eleven sources
and gives a ranked recommendation.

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
and produces almost no signal. [`02-science.md`](02-science.md) §4 gives the arithmetic: the same
movement reads 184 mg at a 22 cm radius and about 34 mg at 2 cm, falling to nothing when the housing
rests on the tibia.

The instruction that matters more than the exact spot is **the same spot every night**, on the same
leg, with the strap at the same hole. Between-night comparability rests on it: the application
estimates a mechanical gain from body turns during the night, which is a subdued correction, not a
strong one, and a strap moved by one hole moves the index by more than most things it is meant to
measure.

Nothing aggregate appears before **three eligible nights**. That is not a loading state and there is
no way to override it: in untreated patients measured in a sleep laboratory, the hourly count varies
by 43.2 % on average from one night to the next (Skeba et al. 2016), so a single night carries no
information about a trend.

---

## 2. Cutting a release

### One-time setup

Generate a signing key and keep it somewhere you will not lose it. **If it is lost, no future
release can update an installed build** — Android identifies an application by its signature, and
there is no recovery path.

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
git tag v0.2.0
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
one of those tasks produced no report at all, builds the four signed artifacts, computes their
hashes, and attaches everything to a GitHub release.

### Why the release job refuses to fall back to debug signing

If the secrets are missing, the job fails rather than producing an unsigned or debug-signed
artifact. A debug-signed APK published as a release installs and runs perfectly — and then can never
be upgraded, because the real release key will not match. Failing loudly at build time is much
cheaper than discovering this after people have installed it.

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
