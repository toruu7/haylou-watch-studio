package com.yingsheng.hayloufun.hr;

/**
 * Checks heart rate data arriving from outside the app before it is stored.
 *
 * Android lets any installed app send the broadcast that patched Haylou Fun uses, and Haylou Fun may be signed
 * with a different key on every computer that patches it, so a signature check would lock real users out.
 * Instead, anything that can't be a real workout is refused here, and HrSessionStore never lets a broadcast
 * replace a stored workout with one that has less data.
 */
final class HrExportGuard {

    /** The patched app never sends more than this many samples. */
    static final int MAX_SAMPLES = 25_000;
    static final int MAX_CHARS = 200_000;
    private static final long HOUR_MS = 3_600_000L;
    /** Haylou Fun's timestamps can be shifted by a whole time zone, so "slightly in the future" is normal. */
    static final long MAX_FUTURE_MS = 26 * HOUR_MS;
    /** Haylou Fun resends the last 30 days. */
    static final long MAX_AGE_MS = 90 * 24 * HOUR_MS;
    static final long MAX_WORKOUT_MS = 48 * HOUR_MS;

    private HrExportGuard() {}

    /** Returns the workout, or throws IllegalArgumentException saying why it was refused. */
    static HrAligner.HrSession accept(
            long startMs, long endMs, int durationSec, int sportType, int intervalSec, String rawHr, long nowMs) {
        if (startMs < nowMs - MAX_AGE_MS || startMs > nowMs + MAX_FUTURE_MS) {
            throw new IllegalArgumentException("start time out of range");
        }
        if (endMs != 0L && (endMs < startMs || endMs - startMs > MAX_WORKOUT_MS)) {
            throw new IllegalArgumentException("end time out of range");
        }
        if (durationSec < 0 || durationSec > MAX_WORKOUT_MS / 1000L) {
            throw new IllegalArgumentException("duration out of range");
        }
        if (sportType < 0 || sportType > 10_000 || intervalSec < 0 || intervalSec > 3_600) {
            throw new IllegalArgumentException("sport type or interval out of range");
        }
        if (rawHr == null || rawHr.isEmpty() || rawHr.length() > MAX_CHARS) {
            throw new IllegalArgumentException("heart rate list missing or too long");
        }
        int[] hr = HrAligner.parseIntListString(rawHr);
        if (hr.length == 0 || hr.length > MAX_SAMPLES) {
            throw new IllegalArgumentException("sample count out of range: " + hr.length);
        }
        for (int i = 0; i < hr.length; i++) {
            if (hr[i] < 0 || hr[i] > 255) hr[i] = 0; // 0 already means "no reading"
        }
        HrAligner.HrSession s = new HrAligner.HrSession(
                startMs, endMs, durationSec, sportType, intervalSec, hr, nowMs);
        if (s.validSampleCount() == 0) {
            throw new IllegalArgumentException("no usable heart rate readings");
        }
        return s;
    }

    /** True when a broadcast may replace what is stored for the same workout: only if it adds readings. */
    static boolean mayReplace(HrAligner.HrSession stored, HrAligner.HrSession incoming) {
        return stored == null || incoming.validSampleCount() > stored.validSampleCount();
    }
}
