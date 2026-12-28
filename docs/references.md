# References

> **Pendulum** measures periodic limb movements in sleep from a smartwatch worn at the ankle, and
> tracks the *rhythm* between them rather than their number. It measures; it does not
> interpret — figures to take to a physician, not a diagnosis and not a medical device — see
> [what this is, and what it is not](../README.md#what-this-is-and-what-it-is-not).

Every source used across the Pendulum project, grouped by theme. For each entry: the citation, a stable
identifier where one exists, and a one-line note on what the project takes from it.

## How to read the access column

The distinction matters and is carried over from the working documents, where several
conclusions rest on sources that were never read in full.

| Mark | Meaning |
|---|---|
| **full** | Full text or complete PDF retrieved and read |
| **abstract** | Abstract or record read; full text not obtained (paywall, no access) |
| **none** | Not accessed at all. The content is known only through secondary citation, and any figure taken from it should be verified before it is relied upon |

Where an identifier is marked *unverified*, it was not recorded in the project's working notes and
has been supplied from memory. Check it before citing Pendulum as a source for it.

---

## 1. Clinical scoring standards and diagnostic criteria

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| Ferri R. et al. **World Association of Sleep Medicine (WASM) 2016 standards for recording and scoring leg movements in polysomnograms.** *Sleep Med* 2016;26:86–95 | [PDF](https://www.irlssg.org/wp-content/uploads/2025/05/WASM-2016-Standards-for-Recording-and-Scoring-Leg-movements-2016.pdf) | **full** | The complete WASM rule set, read verbatim: interval 10–90 s, series-breaking on short and long intervals (3.3.6), a movement > 10 s ending the sequence, and the morphology criterion 3.2.1-d |
| Zucconi M. et al. **The official WASM standards for recording and scoring periodic leg movements in sleep (WASM 2006).** *Sleep Med* 2006;7(2):175–183 | [PDF](https://worldsleepsociety.org/wp-content/uploads/2018/06/PIIS1389945706000049.pdf) | **full** | The short-interval convention Pendulum adopts where the AASM manual is silent, explicitly labelled as an interpretation |
| **AASM Manual for the Scoring of Sleep and Associated Events, v3** (2023) | paywalled | **none** | Not read. The v3 numeric criteria used in Pendulum are triangulated from the three official sources below |
| **AASM Summary of Updates in Version 3** (2023) | [PDF](https://aasm.org/wp-content/uploads/2023/02/Summary-of-Updates-v3.pdf) | **full** | Confirms exactly two changes to limb-movement scoring in v3, neither numeric; the requirement that part of each movement fall in a sleep epoch |
| **AASM Sleep ISR — Scoring Limb Movements** | [isr.aasm.org](https://isr.aasm.org/helpv5/ScoringLimbMovementsL.html) | **full** | Independent confirmation that the AASM inter-movement interval is 5–90 s, not 10–90 s |
| **AASM Scoring Manual FAQ** (items M.4, M.5) | [PDF](https://aasm.org/resources/pdf/faqsscoringmanual.pdf) | **full** | Confirms that the respiratory exclusion window brackets the *entire* limb movement, not just its onset |
| **AASM Clinical Practice Guideline: Treatment of RLS and PLMD** (2025); ICSD-3 thresholds | [PDF](https://aasm.org/wp-content/uploads/2024/03/Treatment-of-RLS-and-PLMD-CPG.pdf) | **full** | The PLM index thresholds of > 15/h in adults and > 5/h in children |
| Smith M.T. et al. **Use of actigraphy for the evaluation of sleep disorders and circadian rhythm sleep-wake disorders: an AASM clinical practice guideline.** *J Clin Sleep Med* 2018;14(7):1231–1237 | [PMID 29991437](https://pubmed.ncbi.nlm.nih.gov/29991437/), doi:10.5664/jcsm.7230 | **abstract** | The AASM's **strong recommendation against** actigraphy as a replacement for EMG in diagnosing PLMD. Quoted in the README and in the limits section |
| Smith R.C. **Relationship of periodic movements in sleep (nocturnal myoclonus) and the Babinski sign.** *Sleep* 1985;8(3):239–243 | [PMID 3876585](https://pubmed.ncbi.nlm.nih.gov/3876585/) | **abstract** | The clinical morphology of the movement: dorsiflexion of the ankle in 91 % of cases, movement of the small toes in 82 %, of the great toe in 72 %, flexion of the knee and hip in 28 %. *(Listed until 2026-12-28 under PMID 4048739, which is another paper.)* |
| Montplaisir J. et al. **Clinical, polysomnographic, and genetic characteristics of restless legs syndrome: a study of 133 patients.** *Mov Disord* 1997;12(1):61–65 | [PMID 8990055](https://pubmed.ncbi.nlm.nih.gov/8990055/) | **abstract** | 80.2 % of the patients had a PLMS index above 5/h: the overlap between restless legs syndrome and the movements, on the project site |

---

## 2. Periodicity, night-to-night variability and diagnostic thresholds

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| Skeba P., Hiranniramol K., Earley C.J., Allen R.P. **Inter-movement interval as a primary stable measure of periodic limb movements of sleep.** *Sleep Med* 2016;17:138–143 | [PMID 26847989](https://pubmed.ncbi.nlm.nih.gov/26847989/) · [PMC4744335](https://pmc.ncbi.nlm.nih.gov/articles/PMC4744335/) | **full** | The reason Pendulum tracks the rhythm, not the count. 29 people with RLS off medication and 22 controls, two consecutive nights. Abstract: night-to-night variability of the mean **log** inter-movement interval 3.6 % ± 3.7 against 43.2 % ± 37.1 for PLMS/h. **In seconds** (table 2, sleep, RLS): 12.7 % ± 12.4 against 44.0 % ± 36.9, about 3.5 times less — the figure to quote, since a percentage of a logarithm cannot be compared with a percentage of a count. Table 1: standard deviation of the log interval in RLS sleep 0.52 ± 0.11. The periodicity index varied by 24.3 % against 44.0 %, not significant |
| Ferri R. et al. **Night-to-night variability of periodic leg movements during sleep in restless legs syndrome and periodic limb movement disorder.** *Sleep Med* 2013;14(3):293–296 | [PMID 23068780](https://pubmed.ncbi.nlm.nih.gov/23068780/) | **abstract** | The periodicity index varies more than 6.5× less than the PLMS index in RLS (about 2× in PLMD). 18 RLS and 9 PLMD patients; Skeba et al. did not find a gain of that size |
| Ferri R. et al. **Diagnostic accuracy of the standard and alternative periodic leg movement during sleep indices.** *Sleep Med* 2016;22:97–99 | [PMID 26922620](https://pubmed.ncbi.nlm.nih.gov/26922620/) | **abstract** | Optimal cut-offs 15–16/h (standard index), ≈ 13/h (alternative index), ≈ 0.5 (periodicity index), with comparable ROC areas. The 0.5 is a polysomnography cut-off separating RLS patients from controls; nobody has established it at the ankle |
| Ferri R. et al. **Putting the periodicity back into the periodic leg movement index: an alternative data-driven algorithm for the computation of this index during sleep and wakefulness.** *Sleep Med* 2015;16:1229–1235 | [PMID 26429751](https://pubmed.ncbi.nlm.nih.gov/26429751/) | **abstract** | The key finding that only the series-breaking rule, not the interval bound, changes results significantly. Corrects the most common secondary-source error about AASM vs WASM |
| Kobayashi M. et al. *Sleep Med* 2014;15(1):138–143 | [PMID 24269130](https://pubmed.ncbi.nlm.nih.gov/24269130/) | **abstract** | 41 people, a leg actigraph (PAM-RL) and polysomnography. A PAM-RL index of **16.0/h** was the best cut-off to predict 15/h on polysomnography. On nights recorded **at home with the PAM-RL**, an intraclass correlation of 0.9 was reached in **3 nights** above 15/h and **26 nights** below. These figures belong to that device, not to Pendulum. *(Cited until 2026-12-28 as “Aritake-Okada 2014”, a wrong first author.)* |
| Mogavero M.P. et al. Review, *Sleep* 2026;49(8):zsag149 | [PMID 42213077](https://pubmed.ncbi.nlm.nih.gov/42213077/) | **abstract** | The argument that periodicity, burst clustering, stage dependence and autonomic coupling carry more clinical information than event counts |
| Ferri R. et al. **New approaches to the study of periodic leg movements during sleep in restless legs syndrome.** *Sleep* 2006;29(6):759–769 | [PMID 16796214](https://pubmed.ncbi.nlm.nih.gov/16796214/) | **abstract** | The interval distribution in RLS: a wide peak with a maximum around 15 to 30 s, extending from 10 to 90 s, and another under 8 s (65 patients, 22 controls). Also the original definition of the periodicity index, which the abstract does not give; the formula Pendulum implements is reconstructed from three verbatim citations, one from a Ferri-co-authored methods paper. Two open questions remain: strict versus inclusive lower bound, and numerator in intervals versus movements |

| Mogavero M.P. et al. 2024 — periodicity index in RLS and controls | [PMC11236943](https://pmc.ncbi.nlm.nih.gov/articles/PMC11236943/) | **full** | RLS 0.605 ± 0.185, controls 0.220 ± 0.229. *(A second pair of values, 0.601 and 0.092, was listed here from a 2022 paper; it was not found again in the sources opened on 2026-12-28 and has been removed.)* |
| Culpepper W.J., Badia P., Shaffer J.I. **Time-of-night patterns in PLMS activity.** *Sleep* 1992;15(4) | [PMID 1519004](https://pubmed.ncbi.nlm.nih.gov/1519004/) | **abstract** | 72 patients: two patterns, one with most movements in the first part of the night, the other spread evenly. Why a truncated night cannot be corrected |
| Drakatos P. et al. *J Thorac Dis* 2021 | [PMC8662505](https://pmc.ncbi.nlm.nih.gov/articles/PMC8662505/) | **full** | The validity condition: an accurate computation of the periodicity index needs about 10 limb movements per hour or more |

---

## 3. Validation of actigraphic and accelerometric PLM detection

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| Terrill P.I., Leong M., Barton K., Freakley C., Downey C., Vanniekerk M., Jorgensen G., Douglas J. **Measuring leg movements during sleep using accelerometry: comparison with EMG and piezo-electric scored events.** *Proc IEEE EMBC* 2013 | [PMID 24111321](https://pubmed.ncbi.nlm.nih.gov/24111321/) | **abstract** (full text inaccessible) | **n = 9. The accelerometer was on the right great toe, not the ankle** — the paper's words are "high temporal resolution accelerometry of the right great toe". 39.0 % of EMG-scored movements (**range 4.8–69.6 %**) and 54.9 % of piezo-scored movements (range 26.7–76.3 %) were not associated with toe movement. **Read the caveat below before using this number.** |
| Spektor E., Fietze I., Poluektov M. **The Validation of the SOMNOwatch™ Actigraphy System for Periodic Limb Movements in Sleep Assessment.** *Clocks & Sleep* 2024;6(4):568–577 | [doi:10.3390/clockssleep6040038](https://doi.org/10.3390/clockssleep6040038) | **abstract** | Evidence that a unilateral ankle sensor can follow the index: r = 0.98, event-level sensitivity 86.7 % / specificity 92.3 %, and 85.7 % / 95.2 % for classifying PLMI ≥ 15/h, from a **unilateral** ankle sensor, n = 28. Important caveats: the scoring was manual, the cohort enriched, and a between-subject correlation is not event-level accuracy. **The device validated is a medical actigraph scored by hand**, not a consumer watch under automatic scoring. For a less favourable result, see Huang below |
| Huang C.H. et al. *Sleep Med* 2026;150:109428 | [PMID 43160153](https://pubmed.ncbi.nlm.nih.gov/43160153/) | **abstract** | 146 children, actigraphy against polysomnography at a threshold of 5/h: sensitivity 62 %, specificity 74 %. The counterweight to Spektor |
| Sicbaldi M., Di Florio P., Palmerini L., Ferri R., Chiari L., Silvani A. **Mapping the physiological landscape of body movements during nocturnal sleep and wakefulness and their cardiovascular correlates with a wearable multi-sensor array.** *Sci Rep* 2025;16:296 (PMID 41318791) | [PMC12770513](https://pmc.ncbi.nlm.nih.gov/articles/PMC12770513/) | **full** | 100 Hz, 0.1–10 Hz band, 15 mg detection threshold at the ankles and trunk (20 mg at the wrists), mean magnitude of all movements during actigraphy-defined sleep 377 ± 63 mg (Table 1, mean ± standard error, 12 healthy adults, five accelerometers on wrists, ankles and lower back, summed over the sensors a movement spans), waking movement 2506 ± 240 mg, movement duration 4.5 ± 0.4 s. The magnitudes cover all movements and several sensors: they are neither an ankle figure nor the amplitude of a leg movement |
| Sforza E. et al. **Determination of periodic leg movements with an ambulatory device (PAM-RL).** *Sleep Med* 2005;6:407–413 | [PDF](https://worldsleepsociety.org/wp-content/uploads/2018/06/Sleep-Medicine-6-2005-407%E2%80%93413.pdf) | **full** | 40 Hz, 0.3–20 Hz band, 200 mg onset / 100 mg offset thresholds, **1 s drop-out time** (a kick ends only after the signal stays below the 100 mg decay threshold for a full second); movement duration at the ankle 4.2 s and mean IMI 31.3 s in RLS — the duty-cycle figure that governs noise-floor contamination. **Correction, 2026-07-31:** the "± 0.14" and "± 1.3" formerly quoted here as dispersions are **standard errors of the mean** — §2.5 of the paper states "results in the text and in the tables are expressed as mean ± standard error of the mean", and the RLS group is 11 patients. Between-patient SD of the mean duration is thus ≈ 0.46 s; the event-level SD is not published. The 1 s drop-out time and the 100/200 mg hysteresis are the two figures that bound the intra-event structure of a 4.2 s movement (see `07-validation.md` §5.5) |
| Gschliesser V. et al. **PLM detection by actigraphy: comparison of two systems against PSG.** 2009 | [PMID 18656421](https://pubmed.ncbi.nlm.nih.gov/18656421/) | **abstract** | The Actiwatch (3 Hz high-pass) under-counts badly (21.2 ± 25.6 vs 34.4 ± 30.7, p < 0.001) while the PAM-RL (0.3 Hz corner) over-counts (63.6 ± 39.3 vs 37.0 ± 33.5, p = 0.009). Half of the inference that PLMS energy is low-frequency |
| Athavale Y. et al. **Automated PLM detection from accelerometry.** *SLEEP* 2019 | [PMID 31194873](https://pubmed.ncbi.nlm.nih.gov/31194873/) | **abstract** | 166 patients. 87.9 % sensitivity / 94.1 % specificity for PLMI ≥ 15 using a low-pass filter at 0.4 Hz (stopband 1.6 Hz). The other half of the low-frequency inference — and evidence that real discriminative information lives *below* 0.5 Hz |
| Yang M.S. et al. *Sleep Med* 2014;15(1):132–137 | [PMID 24332046](https://pubmed.ncbi.nlm.nih.gov/24332046/) | **abstract** | PAM-RL during a suggested immobilisation test, that is **while awake**: with the default parameters of the device, movements are under-detected. An argument against fixed thresholds, not a figure for sleep |
| **S-PLMAD** — automated PLM detector for EMG | identifier not recorded | **abstract** | The source of the 0.15 s RMS window inherited by Pendulum v1. Identified as a transposition error: S-PLMAD operates on 512 Hz EMG in a 10–300 Hz band, so the window is meaningless for a 1–5 Hz accelerometric signal |
| Marino M. et al. **Measuring sleep: accuracy, sensitivity and specificity of wrist actigraphy compared to PSG.** *Sleep* 2013;36(11):1747 | [PMID 24179309](https://pubmed.ncbi.nlm.nih.gov/24179309/) | **abstract** | Actigraphy sensitivity 0.965, specificity 0.329 — very good at calling sleep, very poor at calling wake |
| **NeuroMetrix patents US9731126 / US10335595** | US9731126, US10335595 | **abstract** | 50 Hz sampling, 0.5 Hz high-pass, 0.02 / 0.03 g detection thresholds — the published configuration closest to the Pendulum one, and the main anchor for the absolute floor |

> **Caveat on Terrill's 39 %, added 2026-08-05.** The project uses this figure as a floor of
> mechanically invisible movements *at the ankle*, in [`07-validation.md`](07-validation.md) §4.4,
> in the KDoc of `Rhythm.kt`, and in the report handed to a physician. **The measurement was taken
> at the great toe.** The two sites are not interchangeable, and the direction of the error is not
> neutral: during a dorsiflexion about the talocrural joint, the great toe has the largest
> effective radius of the whole limb, while a watch worn at the ankle sits *above* the joint
> axis — it neither translates nor rotates, so even the gravity vector it measures is unchanged.
> **The toe is the more favourable site**, which suggests that the true floor at
> the ankle is higher than 39 %, by an amount this project has not found measured anywhere. No published figure for an
> ankle-worn accelerometer is known to this project; if one exists it should replace this
> transposition.
>
> This matters beyond the wording. §4.4 concludes that "mechanics alone impose p ≥ 0.39" and that
> the margin available to the threshold policy is 0.39 to 0.50. **If the real floor at the ankle
> exceeds 0.50, that margin does not exist**, and the harmonic deconvolution is never identifiable
> at any setting. That conclusion has to be reopened, not merely re-worded.

---

## 4. Respiratory-related leg movements

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| Manconi M. et al. **Respiratory-related leg movements.** *Sleep* 2015;38(2):295–304 | [PMC4288611](https://pmc.ncbi.nlm.nih.gov/articles/PMC4288611) | **full** | The WASM-recommended exclusion window of −2.0 s to +10.25 s around the end of the respiratory event |
| **Comparison of AASM and WASM RRLM definitions.** *Sleep Breath* 2023 | [PMC10163289](https://pmc.ncbi.nlm.nih.gov/articles/PMC10163289/) | **full** | 90.7 ± 112.1 movements per patient (a number, not an hourly rate) classified as respiratory-related under WASM against 50.5 ± 70.2 under AASM — a factor of 1.8 between two official definitions, with the respiratory channel available |

---

## 5. Sleep/wake scoring algorithms and consumer sleep sources

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| van Hees V.T. et al. **A novel, open-access method to assess sleep duration using a wrist-worn accelerometer.** *PLOS ONE* 2015;10(11):e0142533 | [PMC4646630](https://pmc.ncbi.nlm.nih.gov/articles/PMC4646630/) | **full** | The 5° / 5 min arm-angle rule that Pendulum adopts in place of Cole-Kripke, and the epoch and sustained-immobility parameters |
| Burger et al. 2025 — wrist versus ankle placement, sleep-wake scoring in children (n = 29) | [PMID 39614600](https://pubmed.ncbi.nlm.nih.gov/39614600/) · [PMC12215244](https://pmc.ncbi.nlm.nih.gov/articles/PMC12215244/) | **full** | Total sleep time bias against PSG: Cole-Kripke at the ankle +43 min [20, 66], van Hees/GGIR at the ankle −89 min [−116, −63]. Establishes the sleep mask as the project's largest single error term. **Sole study; children only; no adult equivalent found** |
| Kim D., Joo E.Y., Choi S.J. **Validation of the Galaxy Watch 3 against polysomnography.** *J Sleep Med* 2023;20(1):28–34 | [doi:10.13078/jsm.230004](https://doi.org/10.13078/jsm.230004) | **full** | Sleep-detection sensitivity 0.954, specificity 0.524, TST bias +9.5 min, four-stage accuracy 0.651, κ 0.34–0.47. The reason for using total sleep time and refusing per-stage indices. Applies to the Watch 3, not the Watch 5 — the transfer is an extrapolation |
| Chinoy E.D. et al. **Performance of seven consumer sleep-tracking devices compared with polysomnography.** *Sleep* 2021;44(5):zsaa291 | [academic.oup.com](https://academic.oup.com/sleep/article/44/5/zsaa291/6055610) | **full** | Corroborates the same pattern across seven devices: sleep detection good, stage assessment inconsistent |

---

## 6. Signal processing

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| Solnik S. et al. **Teager-Kaiser energy operator signal conditioning improves EMG onset detection.** *Eur J Appl Physiol* 2010;110:489–498 | [PMC2945630](https://pmc.ncbi.nlm.nih.gov/articles/PMC2945630/) | **full** | The documented TKEO benefit — onset error 124 ms → 55 ms — used as the argument for **rejecting** TKEO here: Pendulum clinical criteria have 500 ms granularity, so the gain buys nothing |
| Flood M.W., O'Callaghan B.P.F., Lowery M.M. **Gait event detection from accelerometry using the Teager-Kaiser energy operator.** *IEEE Trans Biomed Eng* 2020;67(3):658–666 | [PMID 31150328](https://pubmed.ncbi.nlm.nih.gov/31150328/) | **abstract** | The operator works on shank acceleration for gait events, whose onsets are sharper than those of a leg movement in sleep. The noise argument against it here is the calculation of `03-algorithm.md` §4.1, not this paper |
| Solnik S. et al. *Acta Bioeng Biomech* 2008 | identifier not recorded | **none** | Attribution note: the widely quoted "40 ± 99 ms vs 229 ± 356 ms, p = 0.023" originates here, **not** from Li, Zhou & Aruin 2007, as secondary literature repeatedly claims |
| Li X., Zhou P., Aruin A.S. 2007 | paywalled | **abstract** | Checked only to establish the misattribution above; the abstract contains no numeric result |

---

## 7. Sensors, hardware and platform

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| **Android — sensor suspend mode** | [source.android.com](https://source.android.com/docs/core/interaction/sensors/suspend-mode) | **full** | Normative at HAL level: a wake-up sensor **must** wake the SoC before overflowing its FIFO; a non-wake-up sensor is explicitly permitted to drop the oldest samples. The whole capture strategy follows from this |
| **Android 15 behaviour changes** | [developer.android.com](https://developer.android.com/about/versions/15/behavior-changes-15) | **full** | The 6 h / 24 h foreground-service timeout applies to `dataSync` and `mediaProcessing` only; `health` has none, and `health` may be started from `BOOT_COMPLETED` |
| **Foreground service types** | [developer.android.com](https://developer.android.com/develop/background-work/services/fg-service-types) | **full** | Permission requirements for a `health` foreground service, and the while-in-use restriction on body-sensor permissions |
| **Wearable Data Layer — data items** | [developer.android.com](https://developer.android.com/training/wearables/data/data-items) | **full** | 100 KB payload ceiling per `DataItem`, buffering across disconnection, and the up-to-30-minute sync delay without `setUrgent()` |
| **Wearable Data Layer overview** | [developer.android.com](https://developer.android.com/training/wearables/data-layer) | **full** | Items sync when a connection is re-established; the Data Layer does not work with a watch paired to iOS |
| **Health Connect — data types, read, aggregate, get started, sleep sessions** | [developer.android.com](https://developer.android.com/health-and-fitness/guides/health-connect/plan/data-types) · [read](https://developer.android.com/health-and-fitness/guides/health-connect/develop/read-data) · [aggregate](https://developer.android.com/health-and-fitness/guides/health-connect/develop/aggregate-data) · [sleep](https://developer.android.com/health-and-fitness/health-connect/features/sleep-sessions) | **full** | Permission model, rationale-activity requirement, session and stage record structure |
| **`SleepSessionRecord` source** (androidx) | [android.googlesource.com](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/health/connect/connect-client/src/main/java/androidx/health/connect/client/records/SleepSessionRecord.kt) | **full** | Exact stage constants and the fact that gaps in the stage list are permitted — a choice Pendulum must make explicit |
| **Samsung Health — Health Connect integration** | [developer.samsung.com](https://developer.samsung.com/health/blog/en/managing-sleep-data-with-samsung-health-and-health-connect) · [FAQ](https://developer.samsung.com/health/health-connect-faq.html) | **full** | Strongly suggests but never states that Samsung Health writes sleep *stages* to Health Connect. Flagged as the single most important unverified point in the sleep-source document |
| **Sleep as Android — Health Connect** | [sleep.urbandroid.org](https://sleep.urbandroid.org/docs/services/health_connect.html) | **full** | Confirms stage export; written at wake time rather than after a vendor Bluetooth sync |
| **Polar Flow — Health Connect** | [support.polar.com](https://support.polar.com/en/flow-app-health-connect) | **full** | Confirmed stage support |
| **Garmin — Health Connect FAQ** | [support.garmin.com](https://support.garmin.com/en-US/?faq=JToBEy0jfe6pIygark2Ui5) | **none** (page did not render) | Data-type list known second-hand only |
| **Whoop — Google Health integration** | [support.whoop.com](https://support.whoop.com/s/article/Google-Health-Integration-For-Android) | **none** (HTTP 403) | Known only from search snippets |
| **Google / Fitbit sleep support pages** | [12201872](https://support.google.com/android/answer/12201872) · [13770384](https://support.google.com/android/answer/13770384) · [17068213](https://support.google.com/googlehealth/answer/17068213) | **full** | Account migration and sleep-data availability. Migration dates specifically remain unverified |
| **Bosch BMI270 product page** | [bosch-sensortec.com](https://www.bosch-sensortec.com/products/motion-sensors/imus/bmi270/) | **full** | The 685 µA figure that anchors the accelerometer-versus-gyroscope power argument. The remaining rows of the current table were reconstructed from a PDF text extraction and are **not** corroborated |

---

## 8. Questionnaires

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| **Single Question for Rapid Screening of RLS** | identifier not recorded | **abstract** | 100 % sensitivity / 96.8 % specificity; used as the entry filter |
| **Cambridge-Hopkins RLS questionnaire (CH-RLSq)** | Cambridge repository, PDF freely available | **abstract** | 87.2 % sensitivity / 94.4 % specificity. **Licence to be checked before integration, even for personal use** |
| **IRLS severity scale** | IRLSSG | **none** | Deliberately **excluded** — under IRLSSG copyright |

---

## 9. Prior art and patents

| Source | Identifier | Access | What the project takes from it |
|---|---|---|---|
| **US 10,335,085 — Device and method for detection of periodic leg movements** (Johns Hopkins; R.P. Allen named) | US10335085 | **none** (Justia returned HTTP 403) | Explicitly mentions an accelerometer held on the leg by a strap. Assignee, claims and maintenance status **unverified**. Raised as a fact worth knowing, not as legal advice |
| **NeuroMetrix US9731126 / US10335595** | see §3 | **abstract** | Closest published sensing configuration to the Pendulum one |
| **SOMNOwatch** (SOMNOmedics) | vendor material | **none** | Medical-grade precedent, out of reach for individual use (~€1,862) |
| **Philips PAM-RL**, **Actiwatch**, **RestEaZe** | discontinued | **none** | Discontinued precedents; the Actiwatch and PAM-RL validation data are the ones cited in §3 |

---

## Access summary

Of the sources above, the ones that most deserve to be obtained and read in full — because a
project-level conclusion currently rests on a paywall or a secondary citation — are:

1. **AASM Scoring Manual v3, chapter VII section B.** Every numeric criterion in the AASM rule set is
   currently triangulated rather than read.
2. **Ferri 2006, *Sleep* 29:759–769.** Only the abstract was read, and the periodicity index formula is reconstructed. Two ambiguities
   remain unresolved (strict versus inclusive lower bound; numerator in intervals versus movements)
   and each shifts every computed value.
3. **Terrill 2013 full text.** The 39 % figure, measured at the great toe, carries the "different
   quantity, not a noisy estimate" argument, and only the abstract has been read.
