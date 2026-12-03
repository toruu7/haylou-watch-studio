package com.yingsheng.hayloufun.hr;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * Pure-Java Watch 4S heart rate session model, JSON codec, and timestamp alignment engine.
 * Zero android.* dependencies so it runs directly under standard JVM unit tests.
 */
public final class HrAligner {

    public static final int HR_INVALID = 0xFF;
    public static final int MIN_VALID_BPM = 30;
    public static final int MAX_VALID_BPM = 220;

    public static final class HrSession {
        public final long startTimeMs;
        public final long endTimeMs;
        public final int durationSec;
        public final int sportType;
        public final int hearrateInterval;
        public final int[] heartrate;
        public final long receivedAtMs;

        public HrSession(
                long startTimeMs,
                long endTimeMs,
                int durationSec,
                int sportType,
                int hearrateInterval,
                int[] heartrate,
                long receivedAtMs) {
            this.startTimeMs = startTimeMs;
            this.endTimeMs = endTimeMs;
            this.durationSec = durationSec;
            this.sportType = sportType;
            this.hearrateInterval = hearrateInterval;
            this.heartrate = heartrate != null ? heartrate : new int[0];
            this.receivedAtMs = receivedAtMs;
        }

        public String sportTypeName() {
            if (sportType == 18) return "Indoor cycle";
            if (sportType == 2) return "Outdoor cycle";
            if (sportType == 123) return "BMX";
            return "Sport #" + sportType;
        }

        /**
         * Computes floating-point sampling interval (seconds) without Haylou Fun's integer-division
         * truncation bug (HealthConnectManager$insertSportData$1 div-long/2addr).
         */
        public double effectiveIntervalSec() {
            int n = heartrate.length;
            if (n <= 0) return 5.0;
            double elapsedSec = (endTimeMs > startTimeMs)
                    ? (endTimeMs - startTimeMs) / 1000.0
                    : Math.max(durationSec, n);
            if (hearrateInterval > 0) {
                double expected = hearrateInterval * (double) n;
                double tol = Math.max(30.0, elapsedSec * 0.12);
                if (Math.abs(expected - elapsedSec) <= tol) {
                    return hearrateInterval;
                }
            }
            if (elapsedSec > 0.0) {
                return elapsedSec / (double) n;
            }
            return durationSec > 0 ? ((double) durationSec / (double) n) : 5.0;
        }

        public int validSampleCount() {
            int c = 0;
            for (int bpm : heartrate) {
                if (isValidBpm(bpm)) c++;
            }
            return c;
        }

        public int avgValidBpm() {
            long sum = 0;
            int c = 0;
            for (int bpm : heartrate) {
                if (isValidBpm(bpm)) {
                    sum += bpm;
                    c++;
                }
            }
            return c > 0 ? (int) Math.round((double) sum / c) : 0;
        }

        public int maxValidBpm() {
            int m = 0;
            for (int bpm : heartrate) {
                if (isValidBpm(bpm) && bpm > m) m = bpm;
            }
            return m;
        }

        public int minValidBpm() {
            int m = Integer.MAX_VALUE;
            for (int bpm : heartrate) {
                if (isValidBpm(bpm) && bpm < m) m = bpm;
            }
            return m == Integer.MAX_VALUE ? 0 : m;
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder(128 + heartrate.length * 4);
            sb.append('{');
            sb.append("\"startTimeMs\":").append(startTimeMs).append(',');
            sb.append("\"endTimeMs\":").append(endTimeMs).append(',');
            sb.append("\"durationSec\":").append(durationSec).append(',');
            sb.append("\"sportType\":").append(sportType).append(',');
            sb.append("\"hearrateInterval\":").append(hearrateInterval).append(',');
            sb.append("\"receivedAtMs\":").append(receivedAtMs).append(',');
            sb.append("\"heartrate\":[");
            for (int i = 0; i < heartrate.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(heartrate[i]);
            }
            sb.append("]}");
            return sb.toString();
        }

        public static HrSession fromJson(String json) {
            if (json == null || json.isEmpty()) return null;
            long start = parseLongField(json, "startTimeMs", 0L);
            long end = parseLongField(json, "endTimeMs", 0L);
            int dur = (int) parseLongField(json, "durationSec", 0L);
            int type = (int) parseLongField(json, "sportType", 18L);
            int interval = (int) parseLongField(json, "hearrateInterval", 0L);
            long recv = parseLongField(json, "receivedAtMs", System.currentTimeMillis());
            int[] hr = parseIntArrayField(json, "heartrate");
            if (start <= 0L || hr.length == 0) return null;
            return new HrSession(start, end, dur, type, interval, hr, recv);
        }
    }

    public static final class AlignmentResult {
        public final HrSession session;
        public final long autoTzShiftSec;
        public final long manualOffsetSec;
        public final double intervalSec;
        public final double overlapSec;

        public AlignmentResult(
                HrSession session,
                long autoTzShiftSec,
                long manualOffsetSec,
                double intervalSec,
                double overlapSec) {
            this.session = session;
            this.autoTzShiftSec = autoTzShiftSec;
            this.manualOffsetSec = manualOffsetSec;
            this.intervalSec = intervalSec;
            this.overlapSec = overlapSec;
        }

        public long totalOffsetSec() {
            return autoTzShiftSec + manualOffsetSec;
        }

        /**
         * Returns aligned HR BPM (30..220) at the given FIT record UTC Unix timestamp (seconds),
         * or HR_INVALID (0xFF) when outside the session window or across an invalid sample gap.
         */
        public int lookupBpm(long fitUnixSec) {
            int[] hr = session.heartrate;
            if (hr.length == 0) return HR_INVALID;
            double alignedStartSec = (session.startTimeMs / 1000.0) + totalOffsetSec();
            double relSec = fitUnixSec - alignedStartSec;
            double dt = intervalSec > 0.0 ? intervalSec : 5.0;
            double maxGap = Math.max(25.0, dt * 2.5);

            double totalSpanSec = Math.max(0.0, (hr.length - 1) * dt);
            if (relSec < -maxGap || relSec > totalSpanSec + maxGap) {
                return HR_INVALID;
            }

            double exactIdx = relSec / dt;
            int idx0 = (int) Math.floor(exactIdx);
            int idx1 = idx0 + 1;

            if (idx0 < 0) {
                int b = hr[0];
                return isValidBpm(b) ? b : HR_INVALID;
            }
            if (idx0 >= hr.length - 1) {
                int b = hr[hr.length - 1];
                return isValidBpm(b) ? b : HR_INVALID;
            }

            int b0 = hr[idx0];
            int b1 = hr[idx1];
            boolean v0 = isValidBpm(b0);
            boolean v1 = isValidBpm(b1);
            if (v0 && v1) {
                double frac = exactIdx - idx0;
                int interp = (int) Math.round(b0 + (b1 - b0) * frac);
                return clampValidBpm(interp);
            }
            if (v0 && (exactIdx - idx0) * dt <= maxGap) return b0;
            if (v1 && (idx1 - exactIdx) * dt <= maxGap) return b1;

            // Search nearest valid neighbor within maxGap
            int maxStep = Math.max(1, (int) Math.ceil(maxGap / dt));
            int nearest = (int) Math.round(exactIdx);
            for (int d = 1; d <= maxStep; d++) {
                int lo = nearest - d;
                if (lo >= 0 && lo < hr.length && isValidBpm(hr[lo]) && Math.abs(relSec - lo * dt) <= maxGap) {
                    return hr[lo];
                }
                int hi = nearest + d;
                if (hi >= 0 && hi < hr.length && isValidBpm(hr[hi]) && Math.abs(relSec - hi * dt) <= maxGap) {
                    return hr[hi];
                }
            }
            return HR_INVALID;
        }
    }

    public static boolean isValidBpm(int bpm) {
        return bpm >= MIN_VALID_BPM && bpm <= MAX_VALID_BPM;
    }

    private static int clampValidBpm(int bpm) {
        if (bpm < MIN_VALID_BPM) return MIN_VALID_BPM;
        if (bpm > MAX_VALID_BPM) return MAX_VALID_BPM;
        return bpm;
    }

    /**
     * Parses Java's Arrays.toString(int[]) format "[132, 134, 136]" (or plain comma/space separated ints).
     */
    public static int[] parseIntListString(String raw) {
        if (raw == null || raw.isEmpty()) return new int[0];
        List<Integer> list = new ArrayList<>();
        int n = raw.length();
        int i = 0;
        while (i < n) {
            char c = raw.charAt(i);
            if ((c >= '0' && c <= '9') || c == '-') {
                int start = i++;
                while (i < n) {
                    char d = raw.charAt(i);
                    if (d >= '0' && d <= '9') i++;
                    else break;
                }
                try {
                    list.add(Integer.parseInt(raw.substring(start, i)));
                } catch (NumberFormatException ignored) {
                }
            } else {
                i++;
            }
        }
        int[] out = new int[list.size()];
        for (int k = 0; k < out.length; k++) {
            out[k] = list.get(k);
        }
        return out;
    }

    /**
     * Automatically determines the optimal integer-hour timezone shift (e.g., 0h, -8h China CST,
     * local TZ shift) that maximizes overlap between Watch 4S HR and XOSS FIT UTC timestamps.
     */
    public static AlignmentResult align(
            HrSession session,
            long fitFirstUnixSec,
            long fitLastUnixSec,
            long manualOffsetSec) {
        double dt = session.effectiveIntervalSec();
        double rawStartSec = session.startTimeMs / 1000.0;
        double spanSec = session.heartrate.length > 1
                ? (session.heartrate.length - 1) * dt
                : Math.max(1.0, session.durationSec);
        double rawEndSec = rawStartSec + spanSec;

        if (fitFirstUnixSec <= 0L || fitLastUnixSec < fitFirstUnixSec) {
            return new AlignmentResult(session, 0L, manualOffsetSec, dt, 0.0);
        }

        // Priority candidate hour shifts: 0h (UTC exact), local TZ, China CST (-8h/+8h), then all -12..+14h
        int localOffsetHours = TimeZone.getDefault().getOffset(fitFirstUnixSec * 1000L) / 3600000;
        List<Integer> candidates = new ArrayList<>();
        candidates.add(0);
        if (!candidates.contains(-localOffsetHours)) candidates.add(-localOffsetHours);
        if (!candidates.contains(localOffsetHours)) candidates.add(localOffsetHours);
        if (!candidates.contains(-8)) candidates.add(-8);
        if (!candidates.contains(8)) candidates.add(8);
        for (int h = -12; h <= 14; h++) {
            if (!candidates.contains(h)) candidates.add(h);
        }

        long bestShiftSec = 0L;
        double bestOverlap = -1.0;
        double bestCenterDist = Double.MAX_VALUE;
        double fitMid = (fitFirstUnixSec + fitLastUnixSec) * 0.5;

        for (int h : candidates) {
            long shiftSec = h * 3600L;
            double s0 = rawStartSec + shiftSec;
            double s1 = rawEndSec + shiftSec;
            double ov = Math.max(0.0, Math.min(s1, (double) fitLastUnixSec) - Math.max(s0, (double) fitFirstUnixSec));
            double centerDist = Math.abs(((s0 + s1) * 0.5) - fitMid);

            // Prefer strict overlap; tie-break by smaller |shift| (0h wins ties) then closer center
            if (ov > bestOverlap + 1.0) {
                bestOverlap = ov;
                bestShiftSec = shiftSec;
                bestCenterDist = centerDist;
            } else if (Math.abs(ov - bestOverlap) <= 1.0 && ov > 0.0) {
                if (Math.abs(shiftSec) < Math.abs(bestShiftSec)
                        || (Math.abs(shiftSec) == Math.abs(bestShiftSec) && centerDist < bestCenterDist)) {
                    bestShiftSec = shiftSec;
                    bestCenterDist = centerDist;
                }
            }
        }

        // If no shift produced overlap (e.g. completely different day), keep 0h shift
        if (bestOverlap <= 0.0) {
            bestShiftSec = 0L;
            bestOverlap = 0.0;
        }
        return new AlignmentResult(session, bestShiftSec, manualOffsetSec, dt, bestOverlap);
    }

    /**
     * Picks the best matching HR session from a list for the given XOSS FIT timestamp window.
     */
    public static HrSession pickBestSession(List<HrSession> sessions, long fitFirstUnixSec, long fitLastUnixSec) {
        if (sessions == null || sessions.isEmpty()) return null;
        HrSession best = sessions.get(0);
        double bestScore = -1.0;
        for (HrSession s : sessions) {
            AlignmentResult ar = align(s, fitFirstUnixSec, fitLastUnixSec, 0L);
            // Prefer exact-UTC overlap slightly over TZ-shifted overlap, and Indoor cycle (18) on close ties
            double score = ar.overlapSec - (ar.autoTzShiftSec != 0L ? 0.5 : 0.0) + (s.sportType == 18 ? 0.25 : 0.0);
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private static long parseLongField(String json, String key, long defVal) {
        String needle = "\"" + key + "\":";
        int idx = json.indexOf(needle);
        if (idx < 0) return defVal;
        int p = idx + needle.length();
        while (p < json.length() && (json.charAt(p) == ' ' || json.charAt(p) == '\t')) p++;
        int start = p;
        if (p < json.length() && json.charAt(p) == '-') p++;
        while (p < json.length() && json.charAt(p) >= '0' && json.charAt(p) <= '9') p++;
        if (p == start) return defVal;
        try {
            return Long.parseLong(json.substring(start, p));
        } catch (NumberFormatException e) {
            return defVal;
        }
    }

    private static int[] parseIntArrayField(String json, String key) {
        String needle = "\"" + key + "\":[";
        int idx = json.indexOf(needle);
        if (idx < 0) return new int[0];
        int start = idx + needle.length();
        int end = json.indexOf(']', start);
        if (end < 0) return new int[0];
        return parseIntListString(json.substring(start, end));
    }
}
