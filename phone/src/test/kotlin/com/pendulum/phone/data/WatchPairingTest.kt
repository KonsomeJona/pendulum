package com.pendulum.phone.data

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The three pairing states, on simulated inputs.
 *
 * The classification is the only part decidable without a device, and it is also the only one that
 * can be wrong without anything showing it: all three states display as a plausible screen.
 * Conflating "no watch paired" and "application missing" sends the user off to install Pendulum on
 * a watch that is paired to nothing — the installation succeeds, it shows up nowhere, and
 * onboarding goes on saying no.
 */
class WatchPairingTest {

    @Test
    fun `with no connected node, no watch is paired`() {
        val state = WatchPairing.classify(
            connectedNodes = emptySet(),
            capableNodes = emptySet(),
        )
        assertThat(state).isEqualTo(PairingState.NO_WATCH)
    }

    @Test
    fun `a watch paired without the capability means the application is missing or out of range`() {
        val state = WatchPairing.classify(
            connectedNodes = setOf("node-a"),
            capableNodes = emptySet(),
        )
        assertThat(state).isEqualTo(PairingState.APP_MISSING_OR_OUT_OF_RANGE)
    }

    @Test
    fun `a capability found validates the step`() {
        val state = WatchPairing.classify(
            connectedNodes = setOf("node-a"),
            capableNodes = setOf("node-a"),
        )
        assertThat(state).isEqualTo(PairingState.READY)
    }

    @Test
    fun `several watches paired, only one carries the application`() {
        // The case where the old watch stays paired. One is enough to validate the step: we do not
        // ask for Pendulum to be installed on every watch in the house.
        val state = WatchPairing.classify(
            connectedNodes = setOf("old", "ankle"),
            capableNodes = setOf("ankle"),
        )
        assertThat(state).isEqualTo(PairingState.READY)
    }

    @Test
    fun `a capable node wins over an empty node list`() {
        // The two reads are not atomic. A node that announces the capability *and* is declared
        // reachable is stronger evidence than a node list read one millisecond earlier and already
        // stale. Classifying that as "no watch" would send someone whose watch is answering off to
        // the companion application.
        val state = WatchPairing.classify(
            connectedNodes = emptySet(),
            capableNodes = setOf("ankle"),
        )
        assertThat(state).isEqualTo(PairingState.READY)
    }

    @Test
    fun `the two capabilities do not carry the same name`() {
        // Data Layer symmetry: each side announces its own and looks for the other's. Conflating
        // them would give a phone that detects itself and validates the step with no watch.
        assertThat(WatchPairing.PHONE_CAPABILITY)
            .isNotEqualTo(WatchPairing.WATCH_CAPABILITY)
    }

    @Test
    fun `the install button opens the watch listing on Play, with the web listing as fallback`() {
        // Both applications are published on Google Play under `me.takohi.pendulum`. The watch's
        // Play Store resolves `market://`; the https address is what the phone opens when the
        // watch cannot be reached.
        assertThat(WatchPairing.installRoute()).isEqualTo(
            WatchPairing.InstallRoute.StoreOnWatch(
                uri = "market://details?id=me.takohi.pendulum",
                fallbackUrl = "https://play.google.com/store/apps/details?id=me.takohi.pendulum",
            ),
        )
    }

    @Test
    fun `the guide route stays one switch away for builds outside Play`() {
        assertThat(WatchPairing.installRoute(onPlay = false)).isEqualTo(
            WatchPairing.InstallRoute.GuideOnPhone("https://konsomejona.github.io/pendulum/#install"),
        )
    }

    @Test
    fun `both applications carry the Play application id`() {
        // The store link above is only right if the package it names is this one, and the Data
        // Layer only pairs the two halves if they share it.
        assertThat(com.pendulum.phone.BuildConfig.APPLICATION_ID).isEqualTo("me.takohi.pendulum")
        for (module in listOf("phone", "wear")) {
            assertThat(fileOf("$module/build.gradle.kts").readText())
                .describedAs(module)
                .contains("applicationId = \"me.takohi.pendulum\"")
        }
    }

    @Test
    fun `the guide anchor exists on the site`() {
        // A renamed section would land the person at the top of the page with nothing saying
        // where to scroll. The site is read from the repository, as it is published.
        val anchor = WatchPairing.INSTALL_GUIDE_URL.substringAfter('#')
        assertThat(fileOf("docs-site/index.html").readText()).contains("id=\"$anchor\"")
    }

    private fun fileOf(path: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$path not found from ${System.getProperty("user.dir")}")
    }
}
