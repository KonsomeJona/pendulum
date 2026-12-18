# Contributing to Pendulum

Contributions are welcome. Before you spend time on a change, please read this — in particular the
section on licensing and sign-off, which says under what terms your contribution enters the project.

## Licensing of contributions, and sign-off

There is no Contributor Licence Agreement to sign. Contributions are accepted under the licence of the
files they touch — the same terms you received them under ("inbound = outbound"):

- source code and build files: **AGPL-3.0**, see [`LICENSE`](LICENSE);
- documentation — the documents in `docs/`, and the prose of the README and of the site:
  **CC BY-NC-SA 4.0**, see [`LICENSE-docs`](LICENSE-docs).

You keep your copyright. Please sign off each commit with a `Signed-off-by:` line, which certifies the
[Developer Certificate of Origin](https://developercertificate.org/): that you wrote the change, or
otherwise have the right to submit it under the licence above. Git adds the line for you:

```bash
git commit -s
```

Forgot it? `git commit --amend -s` for the last commit, or `git rebase --signoff <base>` for a series.

One consequence worth stating, because the README offers a separate commercial licence: that offer
can only cover what the maintainer holds the rights to. A contribution received under the AGPL (code)
or under CC BY-NC-SA (documentation) stays under that licence, and including it in a commercially
licensed build would need its author's separate permission. Nothing is asked of you here on that
account.

Bug reports, measurements, and reviews need no sign-off at all, and are just as valuable.

## What is most useful

In rough order of value to the project:

1. **Real measurements.** The specification lists several quantities that are simply absent from the
   published literature: how much a mattress transmits movement to an ankle sensor, whether
   breathing is visible at the ankle at all, and whether a given person's movements alternate
   between legs from one night to the next. Two control nights are worth more than any amount of
   further reading.
2. **Corrections to the clinical rules.** The AASM v3 numbers used here were triangulated from
   secondary sources because the manual is paywalled. The Periodicity Index has two contradictory
   formulations circulating in its own author's publications. If you have the primary texts and the
   implementation is wrong, that is the most valuable bug report possible.
3. **Independent implementations of the detector**, to compare against. Divergence between two
   honest implementations is information.
4. Code, in the usual sense.

## Ground rules for code

- **`algo` depends on nothing.** No Android, no `format`, no third-party library. Its input is the
  `SampleBlock` interface. This is what makes it testable against synthetic signals, and it is not
  negotiable.
- **Pure functions, explicit sampling rate, no wall clock, no un-seeded randomness.** The whole
  module must be reproducible bit-for-bit from the same input. That is a rule the module is written
  to, not a property anything asserts end to end: T13, the determinism row of the non-regression
  table, is not written (`docs/07-validation.md` §3). What is checked is one stage of it —
  `ImmobilityMaskTest` builds the same mask twice and compares. So the rule is yours to keep; no
  test will catch you breaking it.
- **Parameters come from the tables in `docs/03-algorithm.md` §8 (or `docs/workings/ALGO-v2.md` §6, the authoritative original)**, with their published justification.
  A parameter without a reason recorded next to it will be questioned.
- **Every clinical rule cites its source.** AASM v3 and WASM 2016 differ in ways that matter — most
  importantly in how a series is broken — and code that silently picks one is a defect.
- Comments explain *why*, not *what*. Match the density of the surrounding code, which is
  deliberately heavy on rationale and light on restating the obvious. Comments are in English,
  throughout.

## Tests

```bash
./gradlew :format:test :algo:test
```

That is the fast half. CI also runs the Android modules' own unit tests —
`:wear:testDebugUnitTest`, `:phone:testDebugUnitTest`, `:sleepwriter:testSourceADebugUnitTest` and
the two release-variant guard rails — and it requires **each of those tasks to have executed at
least one test**, so a test source set that no longer compiles fails the job by its own empty
report instead of passing under cover of the hundreds of tests the other modules did run. The
instrumented tests run on top of that, on an emulator.

A change to the detector must come with a regression case in `algo/src/test/kotlin/com/pendulum/algo/regression/`. The
suite is built on a synthetic night generator with injected ground truth, precisely so that
detector changes can be judged against something other than intuition.

Note that ground truth comes in **two** label sets: `emgTruth`, everything generated, and
`accelTruth`, the subset mechanically visible to an ankle sensor. Detector metrics are scored
against `accelTruth`. Scoring against `emgTruth` would make the target unreachable for reasons that
have nothing to do with the algorithm.

## What will be refused

- Anything that presents the estimate as a diagnosis, or compares it to the 15/h clinical threshold
  as though the two were the same quantity. They are not; the reasoning is in `docs/02-science.md`.
- Per-night adjustable parameters in the interface. Parameters are global, versioned by a hash, and
  a change re-scores every night from the raw data. The alternative is a machine for finding the
  result you expected.
- Analytics, crash reporting, or any network dependency in the phone application. The app declares
  no `INTERNET` permission, and the absence of that permission is a verifiable guarantee in a way
  that a privacy policy is not.
