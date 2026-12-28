# Pendulum — leg movements

**[Project site](https://konsomejona.github.io/pendulum/)** ·
**[Download a release](https://github.com/KonsomeJona/pendulum/releases/latest)** ·
**[Documentation](docs/)**

Some people's legs twitch or jerk repeatedly through the night. It happens during sleep, so it is
often a bed partner who notices rather than the sleeper. Those movements are a motor sign associated
with **restless legs syndrome** (RLS) and **periodic limb movement disorder** (PLMD).

**Pendulum records those movements with an ordinary smartwatch strapped to the ankle, and measures
the rhythm between them.** Over several nights it produces a measurement you can show a doctor
alongside your own description.

It measures; it does not interpret. It can show that your legs move in a regular rhythm at
night; it cannot tell you what that means.

## What this is, and what it is not

> **It is** a measurement, with weaknesses stated in figures. The
> accelerometer readings are real. The published rules for the duration of a movement and for what
> makes a series are applied to them, but the detection thresholds are this project's own choice,
> because the published ones are defined on muscle activity (EMG), not on acceleration. On synthetic
> nights where the truth is known, the index the application computes keeps about half of the true
> index on a typical night (48 %, from 19 % to 71 % across nights) and 15 % when the leg movements
> are strong, and a rhythm is returned on 9 nights out of 20
> ([`docs/07-validation.md`](docs/07-validation.md#4-current-status-stated-plainly)). A high figure
> over several nights is a reason to show these nights to a sleep physician. **A low figure is not a reason not to
> worry**: it is what this chain produces even when the movements are numerous.
>
> **It is not** a medical device, an official health application, or a diagnosis. It has not been
> reviewed or approved by any health authority, it is not affiliated with any medical body, and it
> has never been validated against a sleep study. Its numbers are on a different scale from the
> ones a laboratory produces, for reasons set out in [Limits](#limits).
>
> **It is not finished.** Everything below describes a program that builds, installs and runs. See
> [where the project stands](#where-the-project-stands).
>
> **So:** take any result to a physician. Do not take a treatment decision from it, and do not let
> a reassuring number stop you from seeing someone if you have symptoms.

**Depending on why you are here.** If your legs move at night and you want the plain version, the
[project site](https://konsomejona.github.io/pendulum/) is the only page written for a reader who is
not an engineer. If you are a physician, [`docs/02-science.md`](docs/02-science.md) states what is
claimed and what is inferred, and [`docs/07-validation.md`](docs/07-validation.md) states what has
been measured, and how. If you want to read or change the code, start at
[`docs/01-overview.md`](docs/01-overview.md), then [`docs/04-architecture.md`](docs/04-architecture.md).

## How a night goes

1. **In the evening**, you fill in a short record on the phone — dose, which leg, which strap,
   alcohol, coffee after 16:00, alone in bed — and seal it. It cannot be edited afterwards.
2. **The watch will not start recording until that record is sealed.** This is a refusal in the
   code, not a reminder: a context entered after seeing the result would be shaped by the result.
3. **You wear the watch at the ankle**, on the front of the shin, just above the ankle bones. Same
   leg, same strap, every night. The orientation of the case does not matter.
4. **Overnight** the watch samples its accelerometer and pushes what it has recorded to the phone
   every fifteen minutes, so an interruption costs about twenty minutes rather than the whole night.
5. **In the morning** you put the watch on its charger. (If you have not by the stop time, 10:00
   unless you changed it, the watch stops on its own — see [the three ways to lose a night](#the-watch-and-the-three-ways-to-lose-a-night).)
   The phone collects the rest, asks Health Connect for last night's sleep period, and scores the
   night. If the sleep period has not arrived yet — it often arrives hours later — the result is
   marked provisional and recomputed on its own.

<img src="docs/images/where-to-wear.svg" width="340" alt="Drawing: a watch worn on the front of the shin above the two ankle bones, with the same watch crossed out over the bones themselves; below, the same watch drawn three times with its button in a different position, showing that the orientation of the case is free.">

Nothing aggregate is shown before **three eligible nights**, and there is no way to override that. A
single night carries no information about a trend: in untreated restless legs patients measured in a
sleep laboratory, the hourly count varies by 43.2 % on average from one night to the next (Skeba et
al., *Sleep Med* 2016).

## What you need

Pendulum deliberately requires **two** devices, and this is not a limitation that can be engineered
away.

| Where | What | Why |
|---|---|---|
| **Ankle** | A Wear OS watch, API 33 or later (developed against a Pixel Watch 3) | The application needs the **raw** accelerometer samples, all night, and Wear OS gives them to a third-party application. Rings and closed bands publish scores computed by the vendor, which cannot be analysed again. Other watch platforms may expose raw samples too (Garmin's Connect IQ has an accelerometer API); this project supports Wear OS only. |
| **Wrist, finger, or under the mattress** | Any source that writes sleep sessions to **Health Connect** | It supplies the denominator. One sensor cannot honestly measure both the movements and the sleep they happen in — signal processing that suppresses movements would lower the count and raise the sleep time in the same gesture. |

For the second device, [`docs/05-devices.md`](docs/05-devices.md) compares twelve sources and ranks
them; the two that cost nothing if you already own the hardware are a Galaxy Watch with Samsung
Health, and Sleep as Android. The phone application needs Android 11 or later.

**The applications send nothing to the developer or to anyone else.** Neither declares the
`INTERNET` permission, so neither can open a connection of its own — it is a property of the manifest
rather than a promise. What you record stays on your watch and your phone. Between the two it
travels through Google Play services' Data Layer: over Bluetooth, which Google Play services
encrypts, or, when Bluetooth is unavailable, through Google's servers, end-to-end encrypted.
Beyond that pair, data leaves only as a file you ask for, saved where you choose: a report meant for
a physician, or a raw bundle of one night. The full statement is the
[privacy policy](https://konsomejona.github.io/pendulum/privacy.html) (source:
[`docs-site/privacy.html`](docs-site/privacy.html)).

## What you see

| | |
|---|---|
| <img src="docs/images/screenshots/trend-numbers.png" width="290" alt="Trend screen: a boxed sentence saying the interval spans the 15 per hour threshold, above a chart of nightly points with a dashed band"> | <img src="docs/images/screenshots/night-result.png" width="290" alt="One night: movements detected, of which in sleep and awake, those excluded for posture or cut by a gap, the median interval, the estimated rhythm, then the list of what the hourly count was computed from"> |
| **The application says when it cannot tell.** Here the confidence interval spans the 15/h threshold, so it says so in a box rather than picking a side. Below it, nightly values are drawn as points and never joined — a line would assert a continuity the measurement does not have — with a dashed band for the smallest change this method can detect, and a Y axis anchored at zero. | **One night, including what undermines it.** Movements detected, of which in sleep and awake, and deliberately next to them the ones excluded for posture or cut by a gap. The estimated rhythm carries its own caveat: a sensor on one leg sees a doubled interval when movements alternate between legs. |
| <img src="docs/images/screens/home.png" width="290" alt="Home screen on an empty database: three cards, a warning that the context is not sealed, and two disabled buttons each stating its reason"> | <img src="docs/images/screenshots/watch.png" width="290" alt="The watch screen: Ready, battery, free space, then a message in red saying the watch will not start until the evening form is sealed"> |
| **A disabled button always says why.** This is a fresh installation with no nights in it. A card with nothing to say is disabled rather than removed, because a screen whose layout changes between 23:00 and 05:00 is worse than one that admits it has nothing. | **The watch refuses to start.** One static screen, no animation — every recomposition wakes the processor. It will not begin recording until the evening record is sealed on the phone. |

The full set, with the three defects that only a real render exposed, is in
[`docs/08-screens.md`](docs/08-screens.md). The trend and the night above were captured
on an emulator on 28 December 2026, on synthetic nights; the watch on an emulator on 1 August, and the
home screen on a real phone on 4 August.

## Your first nights, step by step

What follows is one run of the current build, in the order you would meet it: the six setup steps,
one evening, the watch, the morning after, and the screen you will look at when nothing seems to be
happening. Captured on 28 December 2026 on a phone emulator (Android 14, 1080 × 2400), except the home
screen after sealing and the watch, a Pixel Watch 3, which are from 13 August.

**The nights on these screens are synthetic.** The populated screens were filled by a seeding path
that exists in the debug build only and is not compiled into a release. The screens are real; the
nights are not.

### Setting up, in six steps

| | |
|---|---|
| <img src="docs/images/screens/walk-01-notice.png" width="290" alt="Step 1 of 6, What Pendulum cannot do: the end of the notice text, then a card of four separate confirmations all unticked, a greyed button reading I have read and understood, and below it the reason: confirm the four limits above"> | <img src="docs/images/screens/walk-02-requirements.png" width="290" alt="Step 2 of 6, What Pendulum needs: three blocks, a Wear OS watch at the ankle, a source of sleep stages, and three nights minimum with five to seven preferred"> |
| **1 — What it cannot do.** The notice cannot be swiped past. The button stays disabled until the text has been scrolled to the end and each of the four limits has been ticked separately, and the greyed button carries whichever of the two is still missing. | **2 — What it needs.** Stated before anything is installed: a watch at the ankle, a separate source of sleep stages, and three nights before there is anything to read. |
| <img src="docs/images/screens/walk-03-pairing.png" width="290" alt="Step 3 of 6, Watch pairing: a card saying no watch is paired with this phone, a link to open the watch companion app, a disabled Continue button, and a link reading continue without a watch for now"> | <img src="docs/images/screens/walk-04-where-to-wear.png" width="290" alt="Step 4 of 6, Where to wear the watch: a drawing of a lower leg seen from the front with the watch on the shin above the ankle bone, three rules underneath, and a field for the strap setting"> |
| **3 — The watch.** The check happens before the first night rather than after it. Here nothing is paired, so `Continue` is disabled and the only way past is an explicit choice to go on without a watch. | **4 — Where to wear it.** On the front of the shin, just above the ankle bone; never on the bone itself. The case orientation is free. The strap hole is recorded here, because a looser strap changes the amplitude. |
| <img src="docs/images/screens/walk-05-sleep-source.png" width="290" alt="Step 5 of 6, Where do your sleep stages come from: a card explaining why a second device is needed, an Allow Health Connect button, a disabled Continue button with the reason allow Health Connect first, and a link reading continue without a hypnogram"> | <img src="docs/images/screens/walk-06-notifications.png" width="290" alt="Step 6 of 6, Notifications and measurement conditions: a button to allow notifications, a paragraph saying which two kinds are posted and that neither carries a result, and the Finish button"> |
| **5 — Where sleep comes from.** The second device is not optional, and the step says why: one sensor cannot honestly measure both the movements and the sleep they happen in. A phone with no source at all is the state described under [when nothing appears](#when-nothing-appears). | **6 — Notifications.** The permission buys two notifications, neither carrying a result: in the evening, when the watch asks for the evening form and cannot open it on the phone by itself; and when a night ends, once per night, when the watch has finished recording — tapping it opens that night. |

### The evening, and the seal

| | | |
|---|---|---|
| <img src="docs/images/screens/walk-07-evening-form.png" width="220" alt="The evening record: left or right leg, a strap and hole field reading hole 4, then switches for alone in bed, coffee after 16:00 and unusual exercise, and an alcohol field"> | <img src="docs/images/screens/walk-08-seal.png" width="220" alt="A confirmation dialog over the form: once sealed, this context can no longer be changed, check the leg and the strap hole, with a seal button and a read it again button"> | <img src="docs/images/screens/walk-09-home-armed.png" width="220" alt="Home after sealing: the strap line reads hole 4 left leg, the sentence press START on the watch, an enabled button to start recording on the watch, and a note saying the context is sealed on this phone"> |
| **The record.** Which leg, which strap hole, alone in bed, coffee after 16:00, unusual exercise, alcohol, and the evening dose as free text. | **What sealing costs.** The dialog states it before you agree: once sealed, this context cannot be changed. | **Armed.** The phone now says what to do next, and it is on the watch. |

### The watch, and the three ways to lose a night

<img src="docs/images/screens/walk-10-watch-blocked.png" width="290" alt="The round watch screen, pure black: Not ready, battery 100 per cent, free space 12.0 GB, then in amber, fill in the evening form on the phone, the watch will not start until it is sealed">

One static screen, no animation, and no result of any kind. Three things routinely cost a night here:

- **The seal comes first.** The watch will not start until the evening record is sealed on the
  phone. This is a refusal in the code, not a reminder, and the watch says so rather than failing
  quietly.
- **The charger stops the recording.** Charging sustained for a minute is read as the end of the
  night, alongside waking and a ten-hour limit. Starting a recording with the watch still on its
  charger therefore ends it about a minute later.
- **The recording stops at 10:00 in the morning by default**, local time, once it has run for more
  than an hour. The time can be set between 05:00 and 12:00, by quarters of an hour, in the phone's
  Settings ("Stop time"); it applies from the next night the watch starts after receiving it (out of
  range, the watch keeps the last time it received). Whatever the time, a recording stops after
  ten hours, so a night that starts late — after a night shift, for instance — can still be cut
  short.

### The morning

| | |
|---|---|
| <img src="docs/images/screens/walk-11-home-morning.png" width="290" alt="Home in the morning: the night of 26 December recorded and quality checked, a paragraph saying the figure of a single night is not put in front of you at waking, and a button reading show the result"> | <img src="docs/images/screens/walk-12-nights.png" width="290" alt="The list of nights: one marked excluded because the recording was cut short, one marked excluded with the reason not alone in bed, others marked eligible, and a card saying nights are excluded by criteria set before the computation and that there is no way to exclude one by hand"> |
| **The figure is not put in front of you.** The night is recorded and its quality checked; showing the figure is a deliberate tap, and the time of that tap is written into the report. | **Every night keeps its state and its reason.** Eligible, provisional, excluded — and no button to exclude a night by hand, since a night removed after seeing its figure would manufacture the trend. |

### Three eligible nights, then a trend

<img src="docs/images/screens/walk-13-trend.png" width="290" alt="The trend chart: nightly values drawn as separate points between 19 and 24 seconds, never joined, two dashed horizontal bands, a calendar X axis from 11 to 25 December, and a Y axis starting at zero">

Points, never a line. Two dashed bands: the interval, and the smallest change this method can
detect. A calendar X axis, so a night not recorded leaves a hole rather than being closed up. Y
anchored at zero. What each element is for is argued in
[`docs/06-interface.md`](docs/06-interface.md).

### When nothing appears

| | |
|---|---|
| <img src="docs/images/screens/walk-14-trend-refused.png" width="290" alt="The trend screen with two nights of three: no chart at all, the four recorded nights listed with their durations, and a disabled export button reading export unavailable, three nights minimum"> | <img src="docs/images/screens/walk-15-settings.png" width="290" alt="Settings: counting rule, preferred sleep source, parameter profile, wearing reference, automatic stop on the charger, on waking, after ten hours or at the stop time, which can be changed, then a paragraph on the accelerometer mask, then a devices block where watch and Health Connect both read as a dash"> |
| **This is the ordinary case, not a fault.** Below three eligible nights there is no chart, no median and no export — and there is no code path that produces one. Four nights were recorded here and two of them are eligible; the refusal lists all four, so you can see they arrived. | **Where to look.** `Preferred sleep source` and the `Health Connect` line say whether a second source was found. Home carries the same line, as `sleep source not identified`. |

The discouraging case is the one that looks exactly like a bug and is not. **A night recorded
without an independent sleep record is captured, transferred, analysed and stored like any other. It
appears in the list, scored against Pendulum's own accelerometer denominator and marked provisional,
and it never enters the trend** — so the count of eligible nights does not move and the chart stays
refused, night after night. The night is not lost: it is on the phone, with its raw signal and its
result, and it is re-scored from raw the day a hypnogram covers it. What the list cannot show is
that none is coming: a provisional row reads the same whether its sleep period is an hour late or
will never exist, which is why this page insists on the point. The reason is on the settings screen
in the application's own words: *the accelerometer mask alone cannot carry the main result — the
denominator would be computed from the same signal as the numerator.* The fix is not in Pendulum: it
is a second application writing sleep sessions into Health Connect — a wrist wearable, a ring, an
under-mattress sensor. [`docs/05-devices.md`](docs/05-devices.md) compares twelve sources and marks
which of them are confirmed to write there rather than assumed to.

The screens this walk-through leaves out — one night in detail, the report for a physician, the
hardware feasibility gate, erasure — are in [`docs/08-screens.md`](docs/08-screens.md), and what the
application does with a night from reception to score is in
[`docs/01-overview.md`](docs/01-overview.md).

## Why the rhythm, and not the usual number

For small swings, a pendulum's period hardly depends on how far it swings. That is why pendulums
became clocks: the *amplitude* decays, the *period* holds. The name comes from there, and so does the
choice of what to follow.

The clinical convention is the PLM index — movements per hour of sleep, with a threshold at 15/h.
Pendulum computes it and puts it in the report a physician would read, because that is the number a
sleep specialist looks for. But it is not the number the application tracks over time:

- **It is less stable than the interval.** In 29 people with RLS recorded two nights running in a
  laboratory, the hourly count varied by 44.0 % on average from one night to the next, and the mean
  interval between movements, in seconds, by 12.7 %: about three and a half times less (Skeba et al.,
  *Sleep Med* 2016, table 2, movements during sleep). The abstract of the same paper gives 3.6 %
  against 43.2 %; that 3.6 % is the variability of the **logarithm** of the interval, not of the
  interval, so the two must not be read as a factor of twelve.
- **It needs a denominator**, and the interval does not. The sleep estimate still decides which
  movements count as asleep, but nothing is divided by hours of sleep.
- **It is on the wrong scale.** In nine people, 39 % of the movements scored on EMG (from 4.8 % to
  69.6 % depending on the person) produced no movement detectable by an accelerometer on the **great
  toe** (Terrill et al., EMBC 2013). The figure for the ankle is not published; geometry suggests it
  is higher. An accelerometric count is
  a different quantity, not a noisy version of the laboratory one, so the 15/h threshold does not
  transfer to it.

![Two panels over the same fourteen illustrative nights. The hourly count scatters widely; the mean interval between movements, in seconds, scatters about three and a half times less.](docs/images/why-the-rhythm.svg)

*Fourteen illustrative nights, drawn at random so that two consecutive nights differ on average by the
published figures: 44.0 % for the hourly count, 12.7 % for the interval in seconds (Skeba et al. 2016,
table 2). Not recorded data, and not this application's output.*

So the quantity tracked is the **fundamental rhythm in seconds**, recovered by separating the
harmonics of the interval distribution: a missed movement merges two 21 s intervals into one 42 s
interval, which is structure rather than noise. The full argument is in
[`docs/02-science.md`](docs/02-science.md) §3, the estimator in
[`docs/03-algorithm.md`](docs/03-algorithm.md) §6.

**What this software's estimator adds on top of that is measured on synthetic nights.** The 12.7 %
belongs to the movements as a laboratory scores them, not to the code. On the nominal
synthetic night the estimator's median relative error on the fundamental is **11.3 %** — as large, on
its own, as the night-to-night variation it is meant to follow — and the deconvolution declares only **2 fits valid out of 20** in
the test harness (9 out of 20 with the chain the application runs, §4.6 of the document below);
sweeping the one threshold that governs this reaches 11 out of 20 at an error near 6 % and no
further, because the generator makes 39 % of the movements invisible to the sensor, after Terrill
([`docs/07-validation.md`](docs/07-validation.md) §4.3 and §4.4). The argument for tracking the
rhythm is an argument about the quantity; **the current estimator does not reach that quantity under
the current settings.** On a night it cannot resolve, the application returns no rhythm and says so
on screen.

## Limits

These are not disclaimers added for form. They are the reasons the output must not be read as a
diagnosis.

- **A leg sensor cannot diagnose restless legs syndrome.** The diagnosis is clinical — five IRLSSG
  criteria based on waking symptoms. Periodic limb movements are a supporting criterion, nothing
  more.
- **The AASM issues a strong recommendation against actigraphy** as a replacement for EMG in
  diagnosing periodic limb movement disorder (Smith et al., *JCSM* 2018).
- **Without a respiratory channel**, respiratory-related leg movements cannot be excluded. In the
  presence of sleep apnoea the index is structurally **overestimated**.
- **A unilateral sensor** misses movements of the opposite leg, biasing the count downward. This
  does not cancel the previous bias; do not assume the two compensate.
- **A single night means nothing.** The interface refuses to draw a trend below three nights, by
  design and not by warning.

The application is built to make the convenient mistake hard rather than merely discouraged: the
evening record is sealed before the watch will start, the result is hidden by default on waking and
revealing it is logged, parameters cannot be changed for one night only, there is no button to
exclude a night by hand, and no word meaning *improvement* exists anywhere in the interface strings —
a unit test asserts that on the resource file itself. The reasoning behind each of these is in
[`docs/01-overview.md`](docs/01-overview.md) §4.

## Where the project stands

**Pre-alpha.** All five modules build. The two pure-JVM modules carry the unit tests of the signal
chain, a few of them disabled on purpose because they are long measurements run by hand; the two
applications carry their own, some of which run only in the debug or only in the release build; the
bench module `sleepwriter` has its own; and the instrumented tests need a real device or an
emulator. No count is written here: CI reports it on every run. The signal
chain is exercised against synthetic nights with injected ground truth, by a harness that reports
where it fails and not only where it passes ([`docs/07-validation.md`](docs/07-validation.md)).

The roadmap declares a hardware feasibility gate blocking — three consecutive nights at 99 % sample
coverage with battery to spare — and the rest of the project was built without waiting for its
verdict. That gate is instrumented: the application computes it from the nights it records, displays
it in Settings › Measurement and exports it, so the verdict is read there rather than asserted here.
[`docs/01-overview.md`](docs/01-overview.md) §5 records the departure from the plan and what it costs.

Nothing has been validated against polysomnography, and there is no plan that would make that
possible for an individual.

## Installing

Pendulum is two applications, one for the phone and one for the watch, and **both are needed**: the
watch records, the phone analyses.

**From a GitHub release.** Download the two APK files from the
[latest release](https://github.com/KonsomeJona/pendulum/releases/latest). The phone file can be
opened on the phone itself; the watch file has to be sent from a computer, over Wi-Fi, with `adb`.
**The step-by-step guide for someone who is not a developer is on the
[project site](https://konsomejona.github.io/pendulum/#install)**, including where to put the watch
and what to do with it in the morning.

**From Google Play**, when the listing is live: install
[Pendulum](https://play.google.com/store/apps/details?id=me.takohi.pendulum) on the phone, then
install it from the Play Store on the watch. If that link answers "not found", the listing is not
online yet, and the GitHub release is the way.

**The signature has to match.** The two applications share an identifier (`me.takohi.pendulum`), and
the Wearable Data Layer only exchanges data between applications that share both the identifier and
the signature; when the signatures differ, nothing arrives and nothing says so. From 0.3.2, the APKs
on GitHub are the ones signed by Google Play, so the two sources carry the same signature and you can
go from one to the other without uninstalling. Versions 0.3.0 and 0.3.1 were signed with an older
key: to leave them, export your nights (see below), uninstall Pendulum on the phone **and** on the
watch, then install 0.3.2 or later on both. Only the **Raw bundle** can be read back: open each night,
choose **Export this night › Raw bundle**, check that the file is there, and bring it back afterwards
with **Settings › Import a night bundle**. The Markdown and CSV reports cannot be imported. A build you compile yourself carries yet another signature.

For the watch, `adb connect` alone is not enough on current Wear OS: the computer has to be paired
once through **Developer options › Wireless debugging › Pair new device**, which shows a pairing
code and a pairing port, and the connection then uses the port shown on the **Wireless debugging**
screen itself, which is usually a different one
([Android documentation](https://developer.android.com/training/wearables/get-started/debug-wifi)).

```bash
adb install pendulum-phone-<version>.apk                      # phone, over USB
adb pair <watch-ip>:<pairing-port>                            # once; asks for the pairing code
adb connect <watch-ip>:<port>
adb -s <watch-ip>:<port> install pendulum-watch-<version>.apk
```

[`docs/09-release.md`](docs/09-release.md) covers verifying the checksums and the signature, the first-run sequence, and how to cut a release.

## Building

```
pendulum/
├─ format/   Kotlin JVM   append-only chunk codec, CRC-protected, wire structures
├─ algo/     Kotlin JVM   integrity, timeline, DSP, detection, sleep mask, indices, synthetic truth
├─ wear/     Android      foreground capture service, incremental sync
├─ phone/    Android      ingestion, Health Connect, storage, Compose UI
└─ sleepwriter/ Android   bench only, never published: writes test sleep sessions into Health Connect
```

Everything testable on a JVM lives outside the Android modules. `algo` depends on nothing at all —
not on Android, not even on `format` — so it can be exercised against synthetic signals with
injected ground truth.

```bash
./gradlew :format:test :algo:test                                # pure JVM
./gradlew :wear:testDebugUnitTest :phone:testDebugUnitTest
./gradlew :wear:assembleDebug :phone:assembleDebug
```

Requires JDK 17 and an Android SDK with platform 36. On WSL, a build directory on a `drvfs`/9p
Windows mount makes Gradle fail on `chmod`; remount with the `metadata` option, or point
`-Ppendulum.buildRoot` at a native filesystem path.
[`docs/04-architecture.md`](docs/04-architecture.md) is the module map, the capture path and the
transfer protocol.

## Documentation

Nineteen documents: the ten below, the eight working documents under `docs/workings/`, and the
index. Start at [`docs/README.md`](docs/README.md), which gives a reading order by type of reader.

| Document | Contents |
|---|---|
| [`docs/01-overview.md`](docs/01-overview.md) | What the project is, how a night flows through it, the design decisions, the guard rails, and the roadmap with its current status |
| [`docs/02-science.md`](docs/02-science.md) | The phenomenon, the two scoring rule sets, why periodicity rather than a count, and an explicit list of what is genuinely unknown |
| [`docs/03-algorithm.md`](docs/03-algorithm.md) | The processing chain stage by stage, rejected alternatives, a worked numerical example, full parameter tables |
| [`docs/04-architecture.md`](docs/04-architecture.md) | Module map, capture on the watch, chunk format, transfer protocol, energy budget |
| [`docs/05-devices.md`](docs/05-devices.md) | Choosing the hardware and the sleep source; twelve sources compared; Health Connect integration and its traps |
| [`docs/06-interface.md`](docs/06-interface.md) | Interface principles as verifiable constraints, screen by screen, and how an uncertain number is displayed |
| [`docs/07-validation.md`](docs/07-validation.md) | The synthetic ground truth, the non-regression suite, and the current status including what fails and why |
| [`docs/08-screens.md`](docs/08-screens.md) | Screenshots of the running application, and the three defects only a real render exposed |
| [`docs/09-release.md`](docs/09-release.md) | Installing a release, verifying it, and cutting the next one |
| [`docs/references.md`](docs/references.md) | Bibliography, each source marked by whether it was read in full, as an abstract, or not at all |

The original working documents are under [`docs/workings/`](docs/workings/) and are considerably more
detailed: the full parameter tables, the energy arithmetic, and the things that were checked and
turned out to be wrong. [`docs/workings/BENCH-LOG.md`](docs/workings/BENCH-LOG.md) has no condensed
counterpart — it is the bench log, every measurement taken on real hardware, and the most frequently
updated file in the repository. Authority is by subject; `docs/README.md` says which document wins on
which subject.

## Licence

Pendulum is **source-available, free for non-commercial use (PolyForm Noncommercial 1.0.0); commercial
use reserved to the author**. The source code is under the **[PolyForm Noncommercial License
1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0/)** ([`LICENSE`](LICENSE)): read,
study, run, modify and share it for any non-commercial purpose — personal use, research, hobby
projects, and use by charities, educational, public research, health and government institutions.
It does not meet the OSI definition, which requires allowing commercial use. The
documentation — `docs/`, and the prose of this README and of the site — is under
**[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/)**
([`LICENSE-docs`](LICENSE-docs)).

**Earlier versions.** Everything published before 2026-12-19 was under the GNU Affero General Public
License v3.0: the releases v0.1.0 to v0.3.0, and the `main` branch up to and including commit `b68082a`.
It remains under that licence for anyone who received it (its section 2 grants its rights irrevocably,
provided its conditions are met). The new licence applies from the next commit, which replaced
[`LICENSE`](LICENSE).

**Commercial licensing.** Commercial use is reserved to the author. To use Pendulum commercially,
open an issue titled `commercial licence`. A licence cannot compel anyone to share revenue; nothing
stops a company reading the specification and reimplementing the method, since copyright protects
the expression and not the algorithm.

## Contributing

Issues and bug reports are welcome; external code contributions are not accepted for now, so that
the author can keep licensing the code commercially — see [`CONTRIBUTING.md`](CONTRIBUTING.md).
Security reports go through [`SECURITY.md`](SECURITY.md).

## Prior art

No consumer application or open-source project performing this measurement was found. The precedents
are clinical devices (SOMNOwatch, PAM-RL, Actiwatch) and research prototypes. The feasibility argument
rests on Spektor et al., *Clocks & Sleep* 2024, which compares a unilateral ankle triaxial
accelerometer with polysomnography in 28 patients and finds a close agreement (r = 0.98) — with
**manual** scoring of the signal. Automatic scoring does less well: in 146 children wearing a device
of the same family at the ankle, Huang et al. (*Sleep Med* 2026) report 62 % sensitivity and 74 %
specificity for an index of 5/h or more. Note also US patent
10,335,085 (Johns Hopkins), which mentions an accelerometer held on the leg by a strap for detecting
periodic leg movements; its claims and status have not been examined. This is information, not legal advice.
