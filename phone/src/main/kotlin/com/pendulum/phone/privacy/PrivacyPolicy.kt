package com.pendulum.phone.privacy

/**
 * Where the privacy policy is published.
 *
 * One constant for every place the application shows it — the Health Connect rationale screen and
 * Settings › About — so that the two cannot point at different pages. It must stay the canonical
 * address declared by `docs-site/privacy.html`, which `PrivacyLinkTest` checks. The application
 * declares no `INTERNET` permission and needs none to show it: the browser fetches the page.
 */
object PrivacyPolicy {
    const val URL = "https://konsomejona.github.io/pendulum/privacy.html"
}
