package com.pendulum.wear.record

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.pendulum.format.ChunkFormat
import com.pendulum.format.TelemetryPoint
import com.pendulum.format.wire.LivePreview
import com.pendulum.format.wire.SessionHeader
import com.pendulum.format.wire.SessionState
import com.pendulum.format.wire.StopReason
import com.pendulum.wear.R
import com.pendulum.wear.Watchdog
import com.pendulum.wear.time.Durations
import com.pendulum.wear.transfer.DataLayerTransfer
import com.pendulum.wear.transfer.SyncWorker
import com.pendulum.wear.ui.MainActivity
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service of type `health`: the capture, and everything that must survive eight hours
 * with the screen off.
 *
 * **Why `health` and not `dataSync`.** On Android 15 the six-hours-per-twenty-four limit applies
 * to `dataSync` and `mediaProcessing`: an eight-hour night crosses it at the sixth hour,
 * `onTimeout()` is called, and a missing `stopSelf()` produces a fatal `RemoteServiceException`.
 * `health` has **no documented limit**. And `dataSync` cannot be started from `BOOT_COMPLETED` by
 * an application targeting Android 15 or later, whereas `health` is not on that list — that is
 * what makes the resume after reboot legal. The service is qualified by
 * `HIGH_SAMPLING_RATE_SENSORS`, a normal permission, and not by `BODY_SENSORS`, which is
 * while-in-use and would break precisely that resume.
 *
 * The service never gives up on its own: `START_STICKY`, and `onTaskRemoved` does nothing.
 * Swiping the task away must not stop a night.
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_START = "com.pendulum.wear.action.START"
        const val ACTION_RESUME = "com.pendulum.wear.action.RESUME"
        const val ACTION_STOP = "com.pendulum.wear.action.STOP"

        private const val TAG = "PendulumRecord"
        private const val CHANNEL_ID = "pendulum_recording"
        private const val NOTIF_ID = 1

        const val RATE_HZ = 50

        /** The period of the `fsync`, and the unit the 30 s and 60 s jobs are multiples of. See
         *  [periodic]. */
        private val TICK_MS = Durations.ACTIVE.serviceTickMs

        /**
         * The instance recording, by its [token] (revue lot 1c, constat 1). Only the instance that
         * set it clears it: one being destroyed clears it late, on its own recording thread, and
         * must not erase the next instance's night.
         */
        private val running = AtomicReference<Any?>(null)

        /** Seen from the watchdog: a `bindService` to answer a binary question would cost more
         *  in complexity than the atomic it reads. */
        val isRunning: Boolean get() = running.get() != null
    }

    /** This instance, as [running] knows it. */
    private val token = Any()

    private lateinit var recordThread: HandlerThread
    private lateinit var handler: Handler
    private val syncExecutor = Executors.newSingleThreadExecutor()

    /** The bounded read of the phone's settings at a start: see [StopTimeSetting]. */
    private val settingsExecutor = Executors.newSingleThreadExecutor()

    private lateinit var sessionStore: SessionStore
    private var marker: SessionMarker? = null
    private var store: ChunkStore? = null
    private var pipeline: SensorPipeline? = null
    private var gaps: GapMonitor? = null
    private var envelope: PreviewEnvelope? = null
    private var wakeDetector = WakeDetector()
    private var stopConditions: StopConditions? = null
    private var mode: AcquisitionMode? = null
    private var source: SensorSource? = null
    private var offBodySensor: Sensor? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var startElapsedMs = 0L
    private var schedule: TickSchedule? = null
    private var silence: SensorSilence? = null
    private var closedChunks = 0
    private var lastClosedIdx = -1

    /** Written by the transfer thread, read by the recording thread. */
    @Volatile
    private var backlogged = false

    /** Written by the off-body sensor, read by the pipeline. */
    @Volatile
    private var offBody = false
    private var offBodySeconds = 0L
    private val batterySeries = ArrayList<Int>(600)
    private var stopping = false

    /** A write of the night's signal failed: no other is attempted, see [onWriteFailure]. */
    private var writeFailed = false

    /**
     * Set first thing in [onDestroy], read by a [startSession] already running on the recording
     * thread (revue lot 1b, constat 2): `removeCallbacksAndMessages` drops the starts still
     * queued, not the one under way.
     */
    @Volatile
    private var destroyed = false

    // --- lifecycle ---

    override fun onCreate() {
        super.onCreate()
        sessionStore = SessionStore(this)
        createChannel()
        recordThread = HandlerThread("pendulum-rec", android.os.Process.THREAD_PRIORITY_FOREGROUND)
        recordThread.start()
        handler = Handler(recordThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First useful instruction, before any I/O: five seconds of delay and the system throws
        // ForegroundServiceDidNotStartInTimeException.
        if (!promoteToForeground()) return START_NOT_STICKY

        // A restart through START_STICKY delivers a null intent: this is a resume, not a start,
        // and above all not a new session.
        val action = intent?.action ?: ACTION_RESUME
        handler.post {
            when (action) {
                ACTION_START -> startSession(resume = false, intent = intent)
                ACTION_RESUME -> startSession(resume = true, intent = intent)
                ACTION_STOP -> finalizeSession(StopReason.USER)
            }
        }
        return START_STICKY
    }

    /** Deliberately does nothing: the service survives the task being swiped away. */
    override fun onTaskRemoved(rootIntent: Intent?) = Unit

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        // `finalizeSession` releases everything before it stops the service. When the system
        // destroys the service any other way — the `stopSelf` of a refused `promoteToForeground`
        // while a night was running — nothing did: the wake lock stayed held until the process
        // died, the sensor kept delivering into a looper that had quit, and the open chunk was
        // never `fsync`ed. Released on the recording thread, which owns the store, as the last
        // message before `quitSafely`. The chunk is not closed: the marker stays, and the resume
        // or the finalisation seals it (`UnfinishedChunks`).
        //
        // `isRunning` and the writer are cleared there too, not here (revue lot 1b, constats 2
        // and 7): here, on the main thread, the sensor is still delivering and a start may still
        // be running on the recording thread — declared dead now, the writer could see its live
        // chunk sealed by a crash close, and a start finishing afterwards would set `isRunning`
        // and the writer again, for good. The recording thread runs `releaseOnDestroy` after
        // whatever it is doing, and after the sensor has stopped.
        //
        // Posted whatever `stopping` says (revue lot 1c, constat 3): a STOP sets it, and a START
        // that comes in before this `onDestroy` starts a night on this instance. Skipped, nothing
        // cleared `isRunning` again before the process died, and the night stayed OPEN with the
        // wake lock held. After a completed `finalizeSession` it finds nothing left to do: every
        // step is idempotent.
        handler.post(::releaseOnDestroy)
        recordThread.quitSafely()
        syncExecutor.shutdown()
        settingsExecutor.shutdown()
        super.onDestroy()
    }

    /** Idempotent: a stopped source, an unregistered listener, a closed store and a released
     *  wake lock are all left as they are. */
    private fun releaseOnDestroy() {
        source?.stop()
        source = null
        offBodySensor?.let { getSystemService(SensorManager::class.java).unregisterListener(offBodyListener) }
        offBodySensor = null
        try {
            store?.sync()
        } catch (e: Exception) {
            Log.e(TAG, "fsync on destroy failed", e)
        }
        releaseWakeLock()
        running.compareAndSet(token, null)
        SessionCustody.detach(marker?.sessionHex, token)
    }

    /**
     * `health` is not subject to the foreground service timeout. It is implemented anyway: if a
     * future version were to subject it to one, the default behaviour would be a crash six hours
     * into the night, every night. Cost if useless: zero. Cost if needed and absent: half of
     * every night.
     */
    @RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) = onTimeoutCommon()

    @RequiresApi(34)
    override fun onTimeout(startId: Int) = onTimeoutCommon()

    private fun onTimeoutCommon() {
        Log.w(TAG, "onTimeout: clean close then restart of a new session")
        handler.post {
            finalizeSession(StopReason.MAX_DURATION, waitForTransfer = false)
            // A fresh session, with a new identifier, thirty seconds later. The restart goes
            // through WorkManager rather than an exact alarm: that avoids declaring
            // SCHEDULE_EXACT_ALARM for a path which, in principle, never runs.
            Watchdog.restartAfterTimeout(this)
        }
    }

    // --- start ---

    /**
     * @param intent the one from `onStartCommand`, null after a restart through `START_STICKY`.
     *   It is only read by [SourceFactory], which only does anything with it in the debug variant.
     */
    private fun startSession(resume: Boolean, intent: Intent?) {
        if (isRunning || destroyed) return

        val existing = sessionStore.readMarker()
        if (resume && existing == null) {
            Log.i(TAG, "resume requested with no marker: nothing to resume")
            stopSelfClean()
            return
        }
        // The same guard rails as BootReceiver, because this path is also that of a restart
        // through START_STICKY: never restart a night whose time has passed.
        if (resume && existing != null) {
            if (existing.isStale(System.currentTimeMillis())) {
                Log.i(TAG, "resume refused: the night is over, finalising")
                SyncWorker.enqueue(this, existing.sessionHex)
                stopSelfClean()
                return
            }
            // On the charger the night is over, and resuming it would record a bedside table and
            // close as CHARGING a night that crashed hours earlier. Not closed from here either: a
            // magnetic charger makes brief false contacts, and the watchdog already waits the
            // minute that tells one from the other (`Watchdog.decide`).
            val charging = getSystemService(BatteryManager::class.java)?.isCharging == true
            if (charging && !com.pendulum.wear.time.Bench.IGNORE_CHARGER) {
                Log.i(TAG, "resume left to the watchdog: the watch is on its charger")
                stopSelfClean()
                return
            }
        }
        if (!resume) {
            val pre = Preflight.check(this)
            if (!pre.canStart) {
                Log.w(TAG, "preflight blocking: ${pre.blockers.map { it.id }}")
                RecordingState.update { it.copy(phase = RecordPhase.IDLE) }
                stopSelfClean()
                return
            }
        }

        val sm = getSystemService(SensorManager::class.java)
        val src = SourceFactory.create(this, intent)
        val acc = src.describe()
        if (acc == null) {
            Log.e(TAG, "no accelerometer")
            stopSelfClean()
            return
        }
        source = src

        // The scale guard rail, placed here and not earlier: it is `SourceFactory.create` that
        // transcribes the intent extras into the preference, so the source is only known from
        // this line onwards. The refusal is recorded the way the foreground service refusal is —
        // a preference that the next preflight turns into a readable blocker — because a
        // recording that stops by itself after fourteen seconds tells nobody anything.
        if (Preflight.scaleMismatch(
                divisor = com.pendulum.wear.time.TimeScaling.DIVISOR,
                syntheticSource = SourceFactory.syntheticSourceEnabled(this),
            )
        ) {
            Log.e(
                TAG,
                "start refused: bench build at scale " +
                    "${com.pendulum.wear.time.TimeScaling.DIVISOR} on the real sensor. " +
                    "The divisor only compresses wall-clock time; the FIFO burst latency does " +
                    "not compress, and the cut-off time would cut the night before the first " +
                    "sample. Rebuild without -Ppendulum.temps.diviseur, or start with " +
                    "--ez pendulum.synth true.",
            )
            prefs().edit().putBoolean(Preflight.PREF_SCALE_MISMATCH, true).commit()
            RecordingState.update { it.copy(phase = RecordPhase.IDLE) }
            src.stop()
            source = null
            stopSelfClean()
            return
        }
        prefs().edit().putBoolean(Preflight.PREF_SCALE_MISMATCH, false).apply()

        // The strategy is decided here, at run time, on `fifoReservedEventCount`: the share
        // *guaranteed* to this application. `fifoMaxEventCount` is shared between every client of
        // the sensor, and budgeting on it amounts to betting that nobody else is listening.
        val m = if (resume && existing != null) {
            SensorStrategy.decide(acc.wakeUp, acc.fifoReserved, existing.nominalRateHz)
        } else {
            SensorStrategy.decide(acc.wakeUp, acc.fifoReserved, RATE_HZ)
        }
        mode = m
        Log.i(
            TAG,
            "sensor=${acc.name} wakeUp=${acc.wakeUp} " +
                "reserved=${acc.fifoReserved} max=${acc.fifoMax} mode=${m.label}",
        )

        val now = System.currentTimeMillis()
        val current = if (resume && existing != null) {
            // The chunk being written when the process died has no end marker, and a chunk
            // without one is never sent. No writer is attached to this directory yet: it is
            // sealed now, the marker rewritten and this service declared its writer, in one step
            // under `SessionCustody` — a crash close running at the same moment either sees the
            // writer and leaves the night alone, or has already closed it and we stop here.
            val claim = SessionCustody.tryResume(
                hex = existing.sessionHex,
                token = token,
                dir = sessionStore.sessionDir(existing.sessionHex),
                nights = sessionStore.nights,
                giveUp = { destroyed },
            ) { it.copy(modeFlags = m.modeFlags, nominalRateHz = m.rateHz) }
            if (claim is SessionCustody.ResumeClaim.Failed) {
                // As for a new night below: no state on disk, no recording. The night stays as it
                // was, and the watchdog comes back to it.
                Log.e(TAG, "the resume of ${existing.sessionHex} could not be written down", claim.cause)
                src.stop()
                source = null
                stopSelfClean()
                return
            }
            val resumed = (claim as? SessionCustody.ResumeClaim.Claimed)?.resumed
            if (resumed == null) {
                Log.i(TAG, "resume abandoned: ${existing.sessionHex} is no longer open, or this instance was destroyed")
                src.stop()
                source = null
                // A destroyed instance does not stop the service: by now `stopSelf` would stop
                // the next instance, the one that may have taken the night.
                if (!destroyed) stopSelfClean()
                return
            }
            val settled = resumed.settled
            if (settled.sealed.isNotEmpty() || settled.discarded.isNotEmpty() || settled.failed.isNotEmpty()) {
                Log.i(
                    TAG,
                    "resume: sealed ${settled.sealed}, removed empty ${settled.discarded}, " +
                        "left unsealed ${settled.failed}",
                )
            }
            resumed.marker
        } else {
            // Resolved now, and frozen into the night's state: a change on the phone applies from
            // the next night the watch starts after receiving it, and a resume keeps the time
            // the night started with. The read waits two seconds at most (`StopTimeSetting`).
            val stopAtMinutes = StopTimeSetting.resolve(
                read = { DataLayerTransfer.readSettings(this)?.stopAtLocalMinutes },
                store = StopTimeSetting.of(prefs()),
                executor = settingsExecutor,
            )
            val fresh = SessionMarker(
                sessionHex = SessionStore.newSessionHex(),
                startWallMs = now,
                plannedStopWallMs = StopConditions.plannedStopWallMs(now, stopAtMinutes, TimeZone.getDefault()),
                lastChunkIndex = -1,
                modeFlags = m.modeFlags,
                nominalRateHz = m.rateHz,
                zoneId = SessionStore.currentZoneId(),
                stopAtLocalMinutes = stopAtMinutes,
            )
            val left = try {
                SessionCustody.beginNew(fresh, token, sessionStore.nights, giveUp = { destroyed })
            } catch (e: Exception) {
                // No state on disk, no night: a recording nothing could resume or close.
                Log.e(TAG, "the new night could not be written down", e)
                src.stop()
                source = null
                stopSelfClean()
                return
            }
            if (left == null) {
                // Destroyed while this start waited: nothing opened, and no `stopSelf` — by now
                // it would stop the next instance (revue lot refonte, constat 1).
                Log.i(TAG, "start abandoned: the service was destroyed before the night opened")
                src.stop()
                source = null
                return
            }
            // Nights a dead service left OPEN: closed as CRASH, no longer overwritten.
            left.forEach { SyncWorker.enqueue(this, it) }
            fresh
        }
        marker = current

        if (destroyed) {
            // `onDestroy` came in while this start was claiming the session: nothing is opened
            // and no sensor started. A resumed night keeps its marker, for the next resume or the
            // crash close; a new one takes its marker with it (revue lot 1c, constat 4).
            Log.i(TAG, "start abandoned: the service was destroyed meanwhile")
            src.stop()
            source = null
            if (resume) {
                SessionCustody.detach(current.sessionHex, token)
            } else {
                SessionCustody.abandonNew(
                    current.sessionHex,
                    token,
                    sessionStore.nights,
                    sessionStore.sessionDir(current.sessionHex),
                )
            }
            return
        }

        val cs = ChunkStore(
            sessionDir = sessionStore.sessionDir(current.sessionHex),
            sessionUuid = SessionStore.uuidBytes(current.sessionHex),
            sensorResolution = acc.resolution,
            sensorMaxRange = acc.maxRange,
            fifoReserved = acc.fifoReserved,
            startIndex = current.lastChunkIndex + 1,
            rateHz = m.rateHz,
            modeFlags = m.modeFlags,
        )
        val gm = GapMonitor(m.rateHz)
        val env = PreviewEnvelope(m.rateHz) { rms, tsNs -> wakeDetector.onSecond(rms, tsNs) }
        val pl = SensorPipeline(
            store = cs,
            gaps = gm,
            envelope = env,
            rateHz = m.rateHz,
            onChunkClosed = ::onChunkClosed,
            offBody = { offBody },
        )
        store = cs
        gaps = gm
        envelope = env
        pipeline = pl
        // From the marker, not from the preference read above: on a resume the cut-off is the one
        // the night started with, in the zone it started in.
        stopConditions = StopConditions(
            current.startWallMs,
            StopConditions.cutoffWallMs(
                current.startWallMs,
                current.stopAtLocalMinutes,
                TimeZone.getTimeZone(current.zoneId),
            ),
        )
        wakeDetector = WakeDetector()
        batterySeries.clear()
        closedChunks = 0
        lastClosedIdx = current.lastChunkIndex
        startElapsedMs = SystemClock.elapsedRealtime()
        schedule = TickSchedule(TICK_MS, startElapsedMs)
        silence = SensorSilence(startElapsedMs)
        stopping = false
        writeFailed = false

        if (resume) {
            // The first block after a resume carries the trace of the interruption: without it,
            // the gap would be invisible on replay and the analysis would date events wrongly.
            pl.markNextBlock(ChunkFormat.FLAG_GAP_BEFORE)
        }

        publishSessionOpen(current)

        src.start(m, handler, sink)
        offBodySensor = sm.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)?.also {
            // Logged, never acted on: at the ankle, off-body very probably reads "not worn"
            // permanently, and trusting it would cut every night in its first minute.
            sm.registerListener(offBodyListener, it, SensorManager.SENSOR_DELAY_NORMAL, handler)
        }
        if (m.needsWakeLock) acquireWakeLock()

        running.set(token)
        Watchdog.start(this)
        handler.postDelayed(::tick, TICK_MS)
        publishUiState()
        // The notification posted by `onStartCommand` was built before the night existed.
        updateNotification()
    }

    private fun stopSelfClean() {
        running.compareAndSet(token, null)
        SessionCustody.detach(marker?.sessionHex, token)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // --- loop ---

    /** Samples, wherever they come from, go here and nowhere else. */
    private val sink = SampleSink { x, y, z, tsNs, arrivalNs, nowMs ->
        silence?.onSample(nowMs)
        writing { pipeline?.onEvent(x, y, z, tsNs, arrivalNs, nowMs) }
        // `nowMs` is `SystemClock.elapsedRealtime()`: the one clock that advances while the SoC
        // is suspended. Deciding the periods here, in the wake of a wake-up that draining the
        // FIFO causes anyway, costs no wake-up and bounds their latency by `maxReportLatencyUs`.
        periodic(nowMs)
    }

    /**
     * Runs a write of the night's signal. An `IOException` used to leave the recording thread and
     * take the process down before the night was closed; it now closes the night. By the time one
     * gets here, [SensorPipeline] has already tried again on a new chunk.
     */
    private inline fun writing(block: () -> Unit) {
        if (writeFailed) return
        try {
            block()
        } catch (e: IOException) {
            onWriteFailure(e)
        }
    }

    /**
     * Posted, not run in line: the failure can come from the middle of a burst of samples. The
     * space is read when the night closes, and says whether the disk was really full.
     */
    private fun onWriteFailure(e: IOException) {
        if (writeFailed || stopping) return
        writeFailed = true
        Log.e(TAG, "the signal could not be written, closing the night", e)
        handler.post { finalizeSession(StopConditions.writeFailureReason(freeBytes())) }
    }

    /** Null when the volume does not answer: `usableSpace` then says 0, as on a full disk. */
    private fun freeBytes(): Long? = filesDir.takeIf { it.totalSpace > 0L }?.usableSpace

    /** Off-body stays wired straight to `SensorManager`: it does not go through [SensorPipeline],
     *  it is logged and never acted on, so there is nothing about it to simulate. */
    private val offBodyListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            // 0.0 = not worn. We merely remember it.
            if (event.sensor.type == Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) {
                offBody = event.values[0] == 0f
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /**
     * Single timer, every ten seconds of uptime. A `Handler` does not advance while the SoC is
     * suspended: this tick causes **no wake-up**, it runs in the wake of the wake-ups that
     * draining the FIFO causes anyway. It is the safety net of [periodic] for the stretches in
     * which no sample arrives — the decision itself is not taken here, and not on this clock.
     */
    private fun tick() {
        if (!isRunning || stopping) return
        periodic(SystemClock.elapsedRealtime())
        handler.postDelayed(::tick, TICK_MS)
    }

    /**
     * The periodic work, decided on `elapsedRealtime` and never on the ticks of the `Handler`.
     *
     * The three periods — `fsync`, state publication, the minute — used to be counted in ticks of
     * [tick], that is, in **uptime**, which does not advance while the SoC is suspended. In the
     * nominal `WAKEUP 30 s` mode the processor is awake a few per cent of the time between two
     * bursts, so sixty seconds of uptime were on the order of half an hour of night: the six
     * stop conditions were evaluated every half hour (a `LOW_BATTERY` seen thirty minutes late is
     * a watch the system switches off before the clean close and the final burst; the 10:00
     * cut-off fell towards 10:30), the telemetry points the phone counts as "one a minute" came
     * one per half hour, and the "five points per chunk" the rotation was supposed to guarantee
     * did not exist — the rotation runs on `elapsedRealtime`, the tick did not. The bench never
     * saw it, running on the dock with adb attached, which keeps the processor awake; nor did the
     * degraded modes, whose wake lock is exactly what makes the two clocks agree.
     *
     * Called from the sink at every sample and from [tick]: cheap when nothing is due, and the
     * work is **posted** rather than run in line. Coming from the sink we are in the middle of a
     * burst, and the minute can finalise the session — closing the store under the samples still
     * being delivered would open a new chunk after the close. The post runs once the burst is
     * drained, on this same thread.
     */
    private fun periodic(nowElapsedMs: Long) {
        if (!isRunning || stopping) return
        val due = schedule?.due(nowElapsedMs) ?: return
        if (!due.any) return
        handler.post { runDue(due) }
    }

    private fun runDue(due: TickSchedule.Due) {
        if (!isRunning || stopping) return
        if (due.sync) {
            try {
                store?.sync()
            } catch (e: Exception) {
                Log.e(TAG, "fsync failed", e)
            }
            gaps?.consumePendingStep()?.let(::applyDegradation)
        }
        if (due.ui) publishUiState()
        due.minuteCoveredMs?.let(::minuteTick)
    }

    /** @param sinceMs real elapsed time since the previous minute job: what the off-body counter
     *   has to add, since a minute job that comes late covers more than sixty seconds. */
    private fun minuteTick(sinceMs: Long) {
        val bm = getSystemService(BatteryManager::class.java)
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = bm?.isCharging ?: false
        if (pct >= 0) batterySeries += pct
        if (offBody) offBodySeconds += sinceMs / 1_000
        writing { writeTelemetry(bm, pct, charging) }

        val reason = stopConditions?.evaluate(
            nowMs = System.currentTimeMillis(),
            elapsedMs = SystemClock.elapsedRealtime(),
            isCharging = charging,
            batteryPct = pct,
            freeBytes = filesDir.usableSpace,
            wakeRatio = wakeDetector.ratio,
        )
        if (reason != null) {
            Log.i(TAG, "automatic stop: $reason")
            finalizeSession(reason)
            return
        }
        if (silence?.due(SystemClock.elapsedRealtime()) == true) {
            val m = mode
            val src = source
            if (m != null && src != null) {
                Log.w(TAG, "no sample for ${SensorSilence.LIMIT_MS} ms: registering the sensor again")
                src.stop()
                writing { pipeline?.onSensorRestarted(m.rateHz, SystemClock.elapsedRealtime()) }
                if (writeFailed) return
                src.start(m, handler, sink)
            }
        }
        // The notification is only rewritten once a minute: it is the only way to check at a
        // glance that the night is running, but every rewrite is work.
        updateNotification()
    }

    /**
     * The telemetry point for the minute, written **into the current chunk**.
     *
     * ### Why here, and not on a clock of its own
     *
     * The standby measurement of 3 August 2026 gives ten log
     * lines, zero gaps, zero escalation, no wake lock and the same PID over thirty-two minutes of
     * deep Doze. That is the result not to spoil. Telemetry therefore adds **no periodic
     * `Handler`, no alarm and no wake lock**: it is carried by [minuteTick], that is, by the
     * minute of [periodic], decided on `elapsedRealtime` in the wake of a FIFO flush. The point
     * therefore falls in the wake of a wake-up that draining the FIFO causes anyway, and never in
     * place of a stretch of sleep.
     *
     * The choice of the minute rather than another period follows the same logic: it is the
     * branch that **already reads the battery**, and its period is also that of [GapMonitor]'s
     * measurement window — each point therefore carries a freshly closed window rather than a
     * half-filled one. And 60 s divides the 300 s of the chunk rotation, which guarantees that a
     * complete chunk carries five points: without that division, a lost chunk would take with it
     * a telemetry gap that no other chunk would fill. That guarantee only holds because both
     * periods now run on the same clock — counted in uptime, the minute stretched to half an hour
     * in batched mode and a chunk carried zero or one point. See
     * [WireProtocol.TELEMETRY_PERIOD_MS][com.pendulum.format.wire.WireProtocol.TELEMETRY_PERIOD_MS].
     *
     * The counters are only consumed if the point can actually go out: otherwise we would lose
     * them while they describe time that has already passed.
     */
    private fun writeTelemetry(bm: BatteryManager?, pct: Int, charging: Boolean) {
        val cs = store ?: return
        val pl = pipeline ?: return
        if (!cs.telemetryFits) return
        val gm = gaps
        val writes = cs.consumeFlashWrites()
        val clipped = cs.consumeClippedSamples()
        pl.writeTelemetry(
            TelemetryPoint(
                elapsedRealtimeNs = SystemClock.elapsedRealtimeNanos(),
                sensorTsNs = gm?.lastTimestampNs ?: 0L,
                // Already returns Integer.MIN_VALUE when the device cannot count coulombs, which
                // is exactly the format's sentinel.
                batteryChargeUah = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                    ?: TelemetryPoint.CHARGE_UNKNOWN,
                maxIntervalUs = TelemetryPoint.clampU32(gm?.maxIntervalUs ?: 0L),
                fsyncTotalUs = TelemetryPoint.clampU32(writes.totalUs),
                fsyncMaxUs = TelemetryPoint.clampU32(writes.maxUs),
                temperatureDeciC = temperatureDeciC(),
                measuredRateCentiHz = TelemetryPoint.clampU16(
                    Math.round((gm?.measuredRateHz ?: 0.0) * 100),
                ),
                jitterStdUs = TelemetryPoint.clampU16(Math.round(gm?.jitterStdUs ?: 0.0)),
                clippedSamples = TelemetryPoint.clampU16(clipped),
                fsyncCount = TelemetryPoint.clampU16(writes.count.toLong()),
                batteryPct = if (pct in 0..100) pct else TelemetryPoint.BATTERY_UNKNOWN,
                offBody = when {
                    offBodySensor == null -> TelemetryPoint.OFF_BODY_ABSENT
                    offBody -> TelemetryPoint.OFF_BODY_REMOVED
                    else -> TelemetryPoint.OFF_BODY_WORN
                },
                charging = charging,
            ),
        )
    }

    /**
     * Battery temperature, in tenths of a degree Celsius.
     *
     * **A synchronous read of an already published state, not a receiver that would live on.**
     * `registerReceiver(null, ...)` on a sticky broadcast returns the current intent and registers
     * nothing: no wake-up, no alarm, nothing running between two calls. It is the same order of
     * cost as the battery `getIntProperty` done right next to it.
     *
     * It is also the only source available to an ordinary application: `BatteryManager` exposes
     * no temperature property, `TYPE_AMBIENT_TEMPERATURE` is absent from very nearly every watch,
     * and `HardwarePropertiesManager` is reserved for the system. What is measured is therefore
     * the **battery** temperature, which follows that of the case with a few minutes of delay —
     * fine enough to see a watch leave a wrist, too coarse for anything else, and that is exactly
     * the use made of it.
     */
    private fun temperatureDeciC(): Int = try {
        val state = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val deci = state?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (deci == Int.MIN_VALUE) TelemetryPoint.TEMPERATURE_UNKNOWN else deci.coerceIn(-32768, 32767)
    } catch (e: Exception) {
        // A missing temperature has never been worth losing the night that goes with it.
        Log.w(TAG, "temperature unreadable", e)
        TelemetryPoint.TEMPERATURE_UNKNOWN
    }

    /**
     * Self-degradation. **Monotonic**: a step never comes back down within the same session,
     * otherwise the system oscillates between two modes all night. Every step forces a chunk
     * rotation, because `modeFlags` and `nominalRateHz` live in the file header and the format is
     * append-only: they will never be rewritten.
     */
    private fun applyDegradation(step: Int) {
        val old = mode ?: return
        val src = source ?: return
        val next = old.degradedTo(step)
        Log.w(TAG, "degradation step $step: ${old.label} -> ${next.label}")
        mode = next

        src.stop()
        writing {
            pipeline?.rotate(next.rateHz, next.modeFlags, SystemClock.elapsedRealtime())
            // At every step, not only when the rate changes: the sensor is registered again each
            // time, and the interruption is ours, not a gap to count against the hardware.
            pipeline?.onSensorRestarted(next.rateHz, SystemClock.elapsedRealtime())
        }
        if (writeFailed) return
        if (next.needsWakeLock) acquireWakeLock()
        src.start(next, handler, sink)

        marker = marker?.copy(modeFlags = next.modeFlags, nominalRateHz = next.rateHz)
        updateNight { it.copy(modeFlags = next.modeFlags, nominalRateHz = next.rateHz) }
    }

    private fun onChunkClosed(idx: Int) {
        closedChunks++
        lastClosedIdx = idx
        val closedAt = System.currentTimeMillis()
        updateNight { it.copy(lastChunkIndex = idx, lastWriteWallMs = closedAt) }
        marker = marker?.copy(lastChunkIndex = idx, lastWriteWallMs = closedAt)
        writeSidecar(null, null)
        // Erased from the phone while it was being recorded. `AckObserver` asks the service to stop,
        // but the system may refuse that request from the background; the recording stops here then.
        if (sessionStore.isKnownErased(marker?.sessionHex ?: return)) {
            handler.post { finalizeSession(StopReason.USER) }
            return
        }
        // One burst every three closed chunks, that is, a quarter of an hour. Going to one burst
        // per chunk would only multiply the cost by 1.7 — the fixed wake-up dominates the
        // transmission time — but as long as the battery budget is not measured, we keep the
        // cautious version.
        if (closedChunks % DataLayerTransfer.PUSH_EVERY_N_CHUNKS == 0) push(force = false)
    }

    /**
     * The night's state on disk, updated under `SessionCustody` and only while it is still OPEN and
     * this instance's: an erasure's tombstone is never overwritten by the next chunk index. A
     * failed write is logged — the next chunk writes again — rather than thrown on the recording
     * thread.
     */
    private fun updateNight(change: (SessionMarker) -> SessionMarker) {
        val hex = marker?.sessionHex ?: return
        try {
            SessionCustody.update(hex, token, sessionStore.nights, change)
        } catch (e: Exception) {
            Log.w(TAG, "state of night $hex not updated", e)
        }
    }

    /** The push lives on its own thread: it blocks for several seconds and has no reason to
     *  delay writing the next block. */
    private fun push(force: Boolean) {
        val m = marker ?: return
        val env = envelope?.snapshot() ?: return
        val samples = store?.totalSamples ?: 0
        val bytes = store?.totalBytes ?: 0
        val elapsed = SystemClock.elapsedRealtime() - startElapsedMs
        val battery = batterySeries.lastOrNull() ?: 0
        val gapCount = gaps?.gapCount ?: 0
        val gapMs = gaps?.gapTotalMs ?: 0
        val idx = lastClosedIdx
        val flags = m.modeFlags
        syncExecutor.execute {
            try {
                // The announcement is a prerequisite of the burst, not a courtesy. On the phone
                // the chunk row carries a cascading foreign key to the session row: a chunk that
                // lands before `/pendulum/session/<hex>` is written to disk, then rejected by the
                // key, swallowed, and acknowledged as nothing — the watch keeps pushing, the
                // phone keeps ignoring, and the night shows two hours out of eight. If the
                // announcement failed at START it is retried here, before any chunk leaves.
                if (!sessionAnnounced) {
                    sessionAnnounced = announceSession(m)
                    if (!sessionAnnounced) {
                        Log.w(TAG, "burst withheld: session not announced yet")
                        return@execute
                    }
                }
                val dir = sessionStore.sessionDir(m.sessionHex)
                backlogged = DataLayerTransfer.pushChunks(this, m.sessionHex, dir, urgentLast = true)
                DataLayerTransfer.putLive(
                    this,
                    LivePreview(
                        sessionHex = m.sessionHex,
                        lastUpdateMs = System.currentTimeMillis(),
                        elapsedMs = elapsed,
                        samplesWritten = samples,
                        bytesWritten = bytes,
                        batteryPct = battery.coerceIn(0, 100),
                        gapCount = gapCount,
                        gapTotalMs = gapMs,
                        modeFlags = flags,
                        lastClosedChunkIdx = idx,
                        syncBacklogged = backlogged,
                        envU8 = env,
                    ),
                )
            } catch (e: Exception) {
                // The Data Layer buffers and resynchronises on its own: a failure here is not a
                // loss, only a delay. The disk remains the source of truth.
                Log.w(TAG, "burst failed, postponed", e)
                if (force) SyncWorker.enqueue(this)
            }
        }
    }

    // --- closing ---

    /**
     * @param waitForTransfer false when the system only leaves the service a few seconds
     *   ([onTimeout]): the last burst then goes on by itself, and `SyncWorker` covers what it
     *   does not finish.
     */
    private fun finalizeSession(reason: StopReason, waitForTransfer: Boolean = true) {
        if (stopping) return
        stopping = true
        val m = marker
        Log.i(TAG, "session close, reason $reason")
        RecordingState.update { it.copy(phase = RecordPhase.FINALIZING) }
        updateNotification(finalizing = true)

        source?.stop()
        offBodySensor?.let { getSystemService(SensorManager::class.java).unregisterListener(offBodyListener) }
        handler.removeCallbacksAndMessages(null)

        // A disk that refuses the last block must not keep the night from being closed and sent: the
        // chunk left without its end marker is settled by `SyncWorker`, like that of a crash.
        try {
            if (!writeFailed) pipeline?.flushBlock(SystemClock.elapsedRealtime())
            store?.close()?.let { idx ->
                closedChunks++
                lastClosedIdx = idx
            }
        } catch (e: IOException) {
            Log.e(TAG, "the last chunk could not be closed", e)
            store?.abandon()
        }
        // That chunk is sent once sealed, so the total counts it (see `ChunkStore.chunkTotal`).
        if (m != null) lastClosedIdx = ChunkStore.chunkTotal(lastClosedIdx, sessionStore.sessionDir(m.sessionHex)) - 1
        writeSidecar(System.currentTimeMillis(), reason)

        if (m != null) {
            // OPEN → CLOSING under `SessionCustody`, with what the announcement says fixed now: a
            // failed announcement is retried by `SyncWorker` from this state, and says the same
            // thing. Null when the night was erased meanwhile: nothing is announced.
            val decided = NightClose(lastClosedIdx + 1, System.currentTimeMillis(), reason)
            val stop = SessionCustody.closeOnStop(m.sessionHex, token, sessionStore.nights, decided)
            val closing = when (stop) {
                is SessionCustody.StopClose.Closing -> stop.record
                SessionCustody.StopClose.NothingToAnnounce -> null
                SessionCustody.StopClose.Unwritten -> {
                    // Retried and still refused by the disk. This instance has already let go of
                    // the night and `SessionCustody` holds the stop, so in this process it is not
                    // resumed, the work enqueued now does not find it alive, and it closes the
                    // night with this stop's reason — carried in the work's input too, for a
                    // close that runs in a new process. Only a reboot before that close is written
                    // would see the night OPEN on disk (see `closeOnStop`).
                    SyncWorker.enqueue(this, m.sessionHex, decided)
                    null
                }
            }
            // We wait for the last burst: it is what turns "the watch died at 3 a.m." into "the
            // watch closed at 3 a.m. and sent everything".
            val task = syncExecutor.submit {
                if (closing != null) {
                    val outcome = SessionCustody.announceClose(m.sessionHex, sessionStore.nights) { r ->
                        SyncWorker.announceClose(this, r)
                    }
                    if (outcome == SessionCustody.CrashClose.FAILED) SyncWorker.enqueue(this, m.sessionHex)
                }
                try {
                    val dir = sessionStore.sessionDir(m.sessionHex)
                    DataLayerTransfer.pushChunks(this, m.sessionHex, dir, urgentLast = true)
                } catch (e: Exception) {
                    Log.w(TAG, "final burst failed", e)
                }
            }
            if (waitForTransfer) {
                try {
                    task.get(90, java.util.concurrent.TimeUnit.SECONDS)
                } catch (e: Exception) {
                    Log.w(TAG, "final burst did not finish within the timeout", e)
                }
            } else {
                SyncWorker.enqueue(this, m.sessionHex)
            }
        }

        releaseWakeLock()
        Watchdog.stop(this)
        SyncWorker.enqueue(this)

        RecordingState.set(
            RecordUiState(
                phase = RecordPhase.IDLE,
                lastStopReason = reason,
                batteryPct = batterySeries.lastOrNull() ?: -1,
                chunksPending = Preflight.pendingChunkCount(sessionStore.chunksRoot),
            ),
        )
        stopSelfClean()
    }

    /** The sidecar describes the night, it does not carry it: a failed write is logged. */
    private fun writeSidecar(endWallMs: Long?, reason: StopReason?) {
        val m = marker ?: return
        try {
            sessionStore.writeSidecar(m.sessionHex, sidecar(m, endWallMs, reason))
        } catch (e: Exception) {
            Log.w(TAG, "sidecar of ${m.sessionHex} not written", e)
        }
    }

    private fun sidecar(m: SessionMarker, endWallMs: Long?, reason: StopReason?) =
        Sidecar(
            startWallMs = m.startWallMs,
            endWallMs = endWallMs,
            zoneId = m.zoneId,
            nominalRateHz = m.nominalRateHz,
            measuredRateHz = gaps?.measuredRateHz ?: 0.0,
            modeFlags = m.modeFlags,
            degradationStep = gaps?.step ?: 0,
            gapCount = gaps?.gapCount ?: 0,
            gapTotalMs = gaps?.gapTotalMs ?: 0,
            offBodySeconds = offBodySeconds,
            samples = store?.totalSamples ?: 0,
            bytes = store?.totalBytes ?: 0,
            totalChunks = lastClosedIdx + 1,
            stopReason = reason,
            batterySeries = batterySeries.toList(),
        )

    // --- utilities ---

    /** True once `/pendulum/session/<hex>` has been put with `OPEN`. Written and read on the
     *  transfer thread only. */
    private var sessionAnnounced = false

    private fun publishSessionOpen(m: SessionMarker) {
        syncExecutor.execute { sessionAnnounced = announceSession(m) }
    }

    /**
     * Puts the `OPEN` header. Transfer thread only.
     *
     * The failure used to be logged as "a display delay, not a loss of data", and never retried:
     * the phone would learn of the night from its first chunk. It does not — the chunk row on the
     * phone is the child of a cascading foreign key to the session row, so a chunk without its
     * session is rejected, swallowed and acknowledged as nothing, and the whole night after it
     * with it. [push] calls this again before every burst until it succeeds.
     */
    private fun announceSession(m: SessionMarker): Boolean = try {
        DataLayerTransfer.putSession(
            this,
            SessionHeader(
                sessionHex = m.sessionHex,
                startWallMs = m.startWallMs,
                tzOffsetMin = TimeZone.getDefault().getOffset(m.startWallMs) / 60_000,
                zoneId = m.zoneId,
                nominalRateHz = m.nominalRateHz,
                modeFlags = m.modeFlags,
                plannedStopWallMs = m.plannedStopWallMs,
                state = SessionState.OPEN,
            ),
        )
        true
    } catch (e: Exception) {
        Log.w(TAG, "session announcement failed, retried at the next burst", e)
        false
    }

    private fun publishUiState() {
        val m = mode
        RecordingState.set(
            RecordUiState(
                phase = if (stopping) RecordPhase.FINALIZING else RecordPhase.RECORDING,
                elapsedMs = SystemClock.elapsedRealtime() - startElapsedMs,
                samples = store?.totalSamples ?: 0,
                bytesWritten = store?.totalBytes ?: 0,
                batteryPct = batterySeries.lastOrNull() ?: -1,
                gapCount = gaps?.gapCount ?: 0,
                gapTotalMs = gaps?.gapTotalMs ?: 0,
                modeLabel = m?.label ?: "",
                // This night's closed chunks only: the one being written cannot have been sent, and
                // those of earlier nights are counted before the start.
                chunksPending = marker?.let { m ->
                    Preflight.closedChunksPending(
                        sessionStore.sessionDir(m.sessionHex),
                        chunkOpen = store?.chunkOpen == true,
                        closed = lastClosedIdx + 1,
                    )
                } ?: 0,
                chunksTotal = lastClosedIdx + 1,
                syncBacklogged = backlogged,
            ),
        )
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        // Deliberately without an expiry timeout: outside an application store there is no
        // constraint, and a wake lock that expires at 4 a.m. is a silent bug.
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pendulum:rec").also { it.acquire() }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_description)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(finalizing: Boolean = false): Notification {
        // Built once before the night exists, by `promoteToForeground`: the start is not known yet.
        val elapsed = if (startElapsedMs == 0L) 0L else SystemClock.elapsedRealtime() - startElapsedMs
        val text = if (finalizing) {
            getString(R.string.notif_text_finalizing)
        } else {
            getString(
                R.string.notif_text,
                formatElapsed(elapsed),
                "%.1f".format((store?.totalBytes ?: 0) / 1_048_576.0),
                // The series only starts with the first minute.
                batterySeries.lastOrNull()
                    ?: getSystemService(BatteryManager::class.java)
                        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    ?: 0,
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pendulum)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            // No setSilent: the channel is created with IMPORTANCE_LOW, so already without sound
            // or vibration. Calling it here would be redundant, and the overload does not exist
            // on the platform's Notification.Builder (only on NotificationCompat).
            .setLocalOnly(true)
            .build()
    }

    private fun updateNotification(finalizing: Boolean = false) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(finalizing))
    }

    private fun promoteToForeground(): Boolean = try {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        } else {
            // The `health` type does not exist before API 34; on a Wear OS 4 the service starts
            // with no declared type, which is the historical behaviour.
            startForeground(NOTIF_ID, buildNotification())
        }
        prefs().edit().putBoolean(Preflight.PREF_FGS_REFUSED, false).apply()
        true
    } catch (e: Exception) {
        // SecurityException if the qualification by HIGH_SAMPLING_RATE_SENSORS is not honoured by
        // the device, ForegroundServiceStartNotAllowedException if the start comes from the
        // background. In both cases the fact must reach the bedtime screen, not just logcat: that
        // is the only moment when someone can do something about it.
        Log.e(TAG, "foreground service start refused", e)
        prefs().edit().putBoolean(Preflight.PREF_FGS_REFUSED, true).apply()
        RecordingState.update { it.copy(phase = RecordPhase.IDLE) }
        stopSelf()
        false
    }

    private fun prefs() = getSharedPreferences(Preflight.PREFS, Context.MODE_PRIVATE)


    private fun formatElapsed(ms: Long): String {
        val minutes = ms / 60_000
        return getString(R.string.elapsed_hm, minutes / 60, minutes % 60)
    }
}
