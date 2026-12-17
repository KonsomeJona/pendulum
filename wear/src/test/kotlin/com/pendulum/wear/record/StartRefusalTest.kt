package com.pendulum.wear.record

import android.content.SharedPreferences
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * A refused start must not grey "Start" out for good (A4).
 *
 * The service writes `fgs_refused = true` when `startForeground` is refused — typically a start
 * from the background (watchdog, `START_STICKY`, a request from the phone). The preflight turns
 * it into a blocker, and the only line that set it back to `false` was a successful start: which
 * the greyed-out button forbids. Restarting the watch, as the message advised, did not touch the
 * preference either. Only clearing the application's data lifted it.
 */
class StartRefusalTest {

    /** Map-backed preferences: enough for what the preflight reads and writes. */
    private class FakePrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?) = map[key] as String? ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = map[key] as Int? ?: defValue
        override fun getLong(key: String?, defValue: Long) = map[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float) = map[key] as Float? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = map[key] as Boolean? ?: defValue
        override fun contains(key: String?) = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = HashMap<String, Any?>()
            val removed = HashSet<String>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { removed += map.keys }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    @Test
    @DisplayName("a recorded refusal blocks, and asking again lifts it")
    fun `the refusal is lifted by the next attempt`() {
        val prefs = FakePrefs()
        prefs.edit().putBoolean(Preflight.PREF_FGS_REFUSED, true).apply()
        assertThat(Preflight.refusalBlockers(prefs).map { it.id }).containsExactly(IssueId.FGS_REFUSED)

        // "Check again" — the button the blocker's message points to.
        Preflight.clearStartRefusals(prefs)

        assertThat(Preflight.refusalBlockers(prefs)).isEmpty()
    }

    @Test
    @DisplayName("the bench scale refusal is lifted the same way")
    fun `the scale refusal is lifted too`() {
        val prefs = FakePrefs()
        prefs.edit().putBoolean(Preflight.PREF_SCALE_MISMATCH, true).apply()
        assertThat(Preflight.refusalBlockers(prefs).map { it.id })
            .containsExactly(IssueId.BENCH_SCALE_MISMATCH)

        Preflight.clearStartRefusals(prefs)

        assertThat(Preflight.refusalBlockers(prefs)).isEmpty()
    }
}
