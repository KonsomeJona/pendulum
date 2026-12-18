package com.pendulum.wear.record

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** `nights/`, in memory, with failures on demand. The real files are tested in `SessionStoreNightsTest`. */
class MemoryNights : SessionCustody.Nights {
    val map = ConcurrentHashMap<String, NightRecord>()

    /** Every write throws, as a full disk or a refused rename would. */
    @Volatile
    var failWrites = false

    /** Called inside [write], after the check of [failWrites]: lets a test fail only one state. */
    @Volatile
    var failWriteOf: (NightRecord) -> Boolean = { false }

    override fun read(hex: String) = map[hex]

    override fun write(r: NightRecord) {
        if (failWrites || failWriteOf(r)) throw IOException("write refused")
        map[r.marker.sessionHex] = r
    }

    override fun remove(hex: String) {
        map.remove(hex)
    }

    override fun hexes() = map.keys.toList()

    fun state(hex: String) = map[hex]?.state

    fun open(m: SessionMarker) = apply { map[m.sessionHex] = NightRecord(m, NightState.OPEN) }
}
