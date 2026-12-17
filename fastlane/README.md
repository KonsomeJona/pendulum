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
fastlane supply --aab pendulum-phone-<version>.aab --track internal
```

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
- The **Health apps declaration form**, discussed above.
- **Data safety** answers, which are unusually simple here: no data collected, none shared, none
  transmitted, because the application cannot transmit anything.
