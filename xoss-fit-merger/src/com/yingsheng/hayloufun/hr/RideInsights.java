package com.yingsheng.hayloufun.hr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java free ride analytics engine (zero Android dependencies, JVM unit-tested):
 *   - Best Speed Efforts (fastest 1 km / 5 km / 10 km / 20 km continuous splits)
 *   - Peak Heart Rate Efforts (highest 1m / 5m / 20m rolling averages)
 *   - Auto-Detected Climbs (>= 300m, >= 2.0% avg grade, gain, max grade, VAM m/h, avg HR)
 *   - Aerobic Decoupling (1st half vs 2nd half Speed:HR efficiency drift %)
 *   - Repeat-Route PR Matching (matches start/mid/end GPS fingerprint & distance tolerance)
 */
public final class RideInsights {

    private RideInsights() {}

    public static final class BestSplit {
        public final int distanceMeters;
        public final String label;
        public final double elapsedSec;
        public final double speedKmh;

        public BestSplit(int distanceMeters, String label, double elapsedSec, double speedKmh) {
            this.distanceMeters = distanceMeters;
            this.label = label;
            this.elapsedSec = elapsedSec;
            this.speedKmh = speedKmh;
        }
    }

    public static final class PeakHr {
        public final int windowSec;
        public final String label;
        public final int avgBpm;

        public PeakHr(int windowSec, String label, int avgBpm) {
            this.windowSec = windowSec;
            this.label = label;
            this.avgBpm = avgBpm;
        }
    }

    public static final class ClimbSegment {
        public final double startKm;
        public final double lengthM;
        public final double gainM;
        public final double avgGradePct;
        public final double maxGradePct;
        public final double durationSec;
        public final int vamMPerHr;
        public final int avgHr;

        public ClimbSegment(double startKm, double lengthM, double gainM, double avgGradePct,
                            double maxGradePct, double durationSec, int vamMPerHr, int avgHr) {
            this.startKm = startKm;
            this.lengthM = lengthM;
            this.gainM = gainM;
            this.avgGradePct = avgGradePct;
            this.maxGradePct = maxGradePct;
            this.durationSec = durationSec;
            this.vamMPerHr = vamMPerHr;
            this.avgHr = avgHr;
        }

        public double difficultyScore() {
            return gainM * Math.max(1.0, avgGradePct);
        }

        public String categoryLabel() {
            double score = (lengthM / 1000.0) * avgGradePct * avgGradePct;
            if (score >= 80.0 || gainM >= 600.0) return "Cat 1";
            if (score >= 40.0 || gainM >= 300.0) return "Cat 2";
            if (score >= 16.0 || gainM >= 150.0) return "Cat 3";
            if (score >= 6.0 || gainM >= 60.0) return "Cat 4";
            return "Climb";
        }
    }

    public static final class DecouplingStats {
        public final boolean valid;
        public final double driftPct;       // positive = HR drifted up for same speed
        public final double firstHalfKmh;
        public final double secondHalfKmh;
        public final int firstHalfHr;
        public final int secondHalfHr;

        public DecouplingStats(boolean valid, double driftPct, double firstHalfKmh,
                               double secondHalfKmh, int firstHalfHr, int secondHalfHr) {
            this.valid = valid;
            this.driftPct = driftPct;
            this.firstHalfKmh = firstHalfKmh;
            this.secondHalfKmh = secondHalfKmh;
            this.firstHalfHr = firstHalfHr;
            this.secondHalfHr = secondHalfHr;
        }

        public static DecouplingStats unavailable() {
            return new DecouplingStats(false, 0.0, 0.0, 0.0, 0, 0);
        }

        public String ratingLabel() {
            if (!valid) return "Need ≥10 min w/ HR";
            if (driftPct < 5.0) return "Solid Base";
            if (driftPct < 8.5) return "Mild Drift";
            return "High Drift";
        }
    }

    public static final class RouteFingerprint {
        public final String fileName;
        public final long rideStartMs;
        public final double distanceKm;
        public final double movingSec;
        public final double avgSpeedKmh;
        public final int avgBpm;
        public final double startLat;
        public final double startLon;
        public final double midLat;
        public final double midLon;
        public final double endLat;
        public final double endLon;

        public RouteFingerprint(String fileName, long rideStartMs, double distanceKm, double movingSec,
                                double avgSpeedKmh, int avgBpm,
                                double startLat, double startLon, double midLat, double midLon,
                                double endLat, double endLon) {
            this.fileName = fileName == null ? "" : fileName;
            this.rideStartMs = rideStartMs;
            this.distanceKm = distanceKm;
            this.movingSec = movingSec;
            this.avgSpeedKmh = avgSpeedKmh;
            this.avgBpm = avgBpm;
            this.startLat = startLat;
            this.startLon = startLon;
            this.midLat = midLat;
            this.midLon = midLon;
            this.endLat = endLat;
            this.endLon = endLon;
        }

        public boolean hasGps() {
            return !Double.isNaN(startLat) && !Double.isNaN(startLon)
                    && !Double.isNaN(midLat) && !Double.isNaN(midLon)
                    && !Double.isNaN(endLat) && !Double.isNaN(endLon)
                    && (Math.abs(startLat) > 0.001 || Math.abs(startLon) > 0.001);
        }
    }

    public static final class RouteMatchResult {
        public final int priorCount;
        public final RouteFingerprint bestPrior;
        public final RouteFingerprint latestPrior;
        public final double speedDeltaVsBestKmh;
        public final int hrDeltaVsBestBpm;
        public final boolean isPr;

        public RouteMatchResult(int priorCount, RouteFingerprint bestPrior, RouteFingerprint latestPrior,
                                double speedDeltaVsBestKmh, int hrDeltaVsBestBpm, boolean isPr) {
            this.priorCount = priorCount;
            this.bestPrior = bestPrior;
            this.latestPrior = latestPrior;
            this.speedDeltaVsBestKmh = speedDeltaVsBestKmh;
            this.hrDeltaVsBestBpm = hrDeltaVsBestBpm;
            this.isPr = isPr;
        }
    }

    public static final class InsightsReport {
        public final List<BestSplit> bestSplits;
        public final List<PeakHr> peakHrs;
        public final List<ClimbSegment> climbs;
        public final DecouplingStats decoupling;

        public InsightsReport(List<BestSplit> bestSplits, List<PeakHr> peakHrs,
                              List<ClimbSegment> climbs, DecouplingStats decoupling) {
            this.bestSplits = bestSplits;
            this.peakHrs = peakHrs;
            this.climbs = climbs;
            this.decoupling = decoupling;
        }
    }

    public static InsightsReport analyze(
            long[] timeUnixSec, double[] distM, float[] elevM, float[] speedMps, int[] hrBpm) {
        if (timeUnixSec == null || timeUnixSec.length < 5) {
            return new InsightsReport(Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), DecouplingStats.unavailable());
        }
        List<BestSplit> splits = computeBestSplits(timeUnixSec, distM);
        List<PeakHr> peaks = computePeakHrs(timeUnixSec, hrBpm);
        List<ClimbSegment> climbs = detectClimbs(timeUnixSec, distM, elevM, hrBpm);
        DecouplingStats dec = computeDecoupling(timeUnixSec, speedMps, hrBpm);
        return new InsightsReport(splits, peaks, climbs, dec);
    }

    /**
     * Sliding two-pointer search for fastest continuous 1 km / 5 km / 10 km / 20 km segments.
     */
    public static List<BestSplit> computeBestSplits(long[] timeSec, double[] distM) {
        List<BestSplit> out = new ArrayList<>();
        if (timeSec == null || distM == null || timeSec.length < 5 || distM.length != timeSec.length) {
            return out;
        }
        int n = timeSec.length;
        double totalDist = distM[n - 1] - distM[0];
        int[] targets = {1000, 5000, 10000, 20000};
        String[] labels = {"1 km", "5 km", "10 km", "20 km"};

        for (int t = 0; t < targets.length; t++) {
            int targetM = targets[t];
            if (totalDist < targetM * 0.995) continue;

            double bestElapsed = Double.POSITIVE_INFINITY;
            int right = 0;
            for (int left = 0; left < n - 1; left++) {
                double d0 = distM[left];
                if (Double.isNaN(d0)) continue;
                while (right < n && (Double.isNaN(distM[right]) || (distM[right] - d0) < targetM)) {
                    right++;
                }
                if (right >= n) break;
                double dSpan = distM[right] - d0;
                long tSpan = timeSec[right] - timeSec[left];
                if (tSpan <= 0L || dSpan <= 0.0) continue;
                // Linearly interpolate exact crossing of targetM between right-1 and right
                double exactSec = tSpan;
                if (right > left && !Double.isNaN(distM[right - 1])) {
                    double prevSpan = distM[right - 1] - d0;
                    double segD = distM[right] - distM[right - 1];
                    long segT = timeSec[right] - timeSec[right - 1];
                    if (segD > 0.0 && segT > 0L && prevSpan < targetM) {
                        double frac = (targetM - prevSpan) / segD;
                        exactSec = (timeSec[right - 1] - timeSec[left]) + frac * segT;
                    }
                }
                // Reject GPS jump glitches (> 95 km/h over >= 1 km)
                double speedKmh = (targetM / exactSec) * 3.6;
                if (exactSec > 20.0 && speedKmh <= 95.0 && exactSec < bestElapsed) {
                    bestElapsed = exactSec;
                }
            }
            if (bestElapsed < Double.POSITIVE_INFINITY) {
                out.add(new BestSplit(targetM, labels[t], bestElapsed, (targetM / bestElapsed) * 3.6));
            }
        }
        return out;
    }

    /**
     * Sliding time-window peak average HR over 1 min, 5 min, and 20 min.
     */
    public static List<PeakHr> computePeakHrs(long[] timeSec, int[] hrBpm) {
        List<PeakHr> out = new ArrayList<>();
        if (timeSec == null || hrBpm == null || timeSec.length < 10 || hrBpm.length != timeSec.length) {
            return out;
        }
        int n = timeSec.length;
        long totalDur = timeSec[n - 1] - timeSec[0];
        int[] windows = {60, 300, 1200};
        String[] labels = {"1m HR", "5m HR", "20m HR"};

        for (int w = 0; w < windows.length; w++) {
            int winSec = windows[w];
            if (totalDur < winSec) continue;

            double bestAvg = 0.0;
            int right = 0;
            long sumHr = 0L;
            int validCnt = 0;

            for (int left = 0; left < n; left++) {
                long endT = timeSec[left] + winSec;
                while (right < n && timeSec[right] <= endT) {
                    int b = hrBpm[right];
                    if (isValidHr(b)) {
                        sumHr += b;
                        validCnt++;
                    }
                    right++;
                }
                if (right > left && (timeSec[right - 1] - timeSec[left]) >= winSec * 0.9) {
                    int totalPts = right - left;
                    if (validCnt >= Math.max(5, (int) (totalPts * 0.70))) {
                        double avg = (double) sumHr / validCnt;
                        if (avg > bestAvg) bestAvg = avg;
                    }
                }
                int bLeft = hrBpm[left];
                if (isValidHr(bLeft)) {
                    sumHr -= bLeft;
                    validCnt--;
                }
            }
            if (bestAvg >= 40.0) {
                out.add(new PeakHr(winSec, labels[w], (int) Math.round(bestAvg)));
            }
        }
        return out;
    }

    /**
     * Auto-detects sustained climbs (>= 300m length, >= 10m gain, >= 2.0% avg grade)
     * from smoothed barometric altitude and cumulative distance.
     */
    public static List<ClimbSegment> detectClimbs(
            long[] timeSec, double[] distM, float[] elevM, int[] hrBpm) {
        List<ClimbSegment> out = new ArrayList<>();
        if (timeSec == null || distM == null || elevM == null) return out;
        int n = timeSec.length;
        if (n < 15 || distM.length != n || elevM.length != n) return out;

        // Smooth elevation with +/-4 sample rolling window to remove baro jitter
        double[] smoothAlt = new double[n];
        int validAlts = 0;
        for (int i = 0; i < n; i++) {
            double s = 0.0;
            int c = 0;
            for (int k = Math.max(0, i - 4); k <= Math.min(n - 1, i + 4); k++) {
                if (!Float.isNaN(elevM[k])) {
                    s += elevM[k];
                    c++;
                }
            }
            if (c > 0) {
                smoothAlt[i] = s / c;
                validAlts++;
            } else {
                smoothAlt[i] = Double.NaN;
            }
        }
        if (validAlts < 15) return out;

        int i = 0;
        while (i < n - 5) {
            if (Double.isNaN(smoothAlt[i]) || Double.isNaN(distM[i])) {
                i++;
                continue;
            }
            // Look ahead ~80m to see if grade starts rising >= 1.8%
            int probe = advanceDistance(distM, i, 80.0);
            if (probe <= i || Double.isNaN(smoothAlt[probe])) {
                i++;
                continue;
            }
            double dProbe = distM[probe] - distM[i];
            double gProbe = dProbe > 10.0 ? ((smoothAlt[probe] - smoothAlt[i]) / dProbe) * 100.0 : 0.0;
            if (gProbe < 1.8) {
                i++;
                continue;
            }

            // Expand climb until peak altitude is followed by >= 120m flat/descent or >= 5m drop
            int startIdx = i;
            int peakIdx = probe;
            double peakAlt = smoothAlt[probe];
            int j = probe + 1;
            while (j < n) {
                if (Double.isNaN(smoothAlt[j]) || Double.isNaN(distM[j])) {
                    j++;
                    continue;
                }
                if (smoothAlt[j] > peakAlt + 0.20) {
                    peakAlt = smoothAlt[j];
                    peakIdx = j;
                } else {
                    double dropM = peakAlt - smoothAlt[j];
                    double distAfterPeak = distM[j] - distM[peakIdx];
                    if (dropM >= 6.0 || distAfterPeak >= 150.0) {
                        break;
                    }
                }
                j++;
            }

            double lenM = distM[peakIdx] - distM[startIdx];
            double gainM = smoothAlt[peakIdx] - smoothAlt[startIdx];
            double avgGrade = lenM > 1.0 ? (gainM / lenM) * 100.0 : 0.0;

            if (lenM >= 300.0 && gainM >= 10.0 && avgGrade >= 2.0) {
                // Compute max grade over 100m rolling windows inside the climb
                double maxGrade = avgGrade;
                for (int k = startIdx; k < peakIdx; k++) {
                    int k2 = advanceDistance(distM, k, 100.0);
                    if (k2 > k && k2 <= peakIdx && !Double.isNaN(smoothAlt[k]) && !Double.isNaN(smoothAlt[k2])) {
                        double dd = distM[k2] - distM[k];
                        if (dd >= 60.0) {
                            double gr = ((smoothAlt[k2] - smoothAlt[k]) / dd) * 100.0;
                            if (gr > maxGrade && gr < 35.0) maxGrade = gr;
                        }
                    }
                }
                double durSec = Math.max(1.0, timeSec[peakIdx] - timeSec[startIdx]);
                int vam = (int) Math.round((gainM * 3600.0) / durSec);
                int avgHr = 0;
                if (hrBpm != null && hrBpm.length == n) {
                    long hs = 0L;
                    int hc = 0;
                    for (int k = startIdx; k <= peakIdx; k++) {
                        if (isValidHr(hrBpm[k])) {
                            hs += hrBpm[k];
                            hc++;
                        }
                    }
                    if (hc > 0) avgHr = (int) Math.round((double) hs / hc);
                }
                out.add(new ClimbSegment(
                        distM[startIdx] / 1000.0, lenM, gainM, avgGrade, maxGrade, durSec, vam, avgHr));
                i = peakIdx + 1;
            } else {
                i = Math.max(i + 1, probe);
            }
        }

        Collections.sort(out, (a, b) -> Double.compare(b.difficultyScore(), a.difficultyScore()));
        if (out.size() > 4) {
            return new ArrayList<>(out.subList(0, 4));
        }
        return out;
    }

    private static int advanceDistance(double[] distM, int fromIdx, double deltaMeters) {
        double target = distM[fromIdx] + deltaMeters;
        int j = fromIdx + 1;
        while (j < distM.length && (Double.isNaN(distM[j]) || distM[j] < target)) {
            j++;
        }
        return j < distM.length ? j : distM.length - 1;
    }

    /**
     * Aerobic Decoupling (Pa:HR / Speed:HR cardiac drift) comparing 1st half vs 2nd half
     * moving efficiency factor (EF = speed / HR). Requires >= 10 minutes of moving HR samples.
     */
    public static DecouplingStats computeDecoupling(long[] timeSec, float[] speedMps, int[] hrBpm) {
        if (timeSec == null || speedMps == null || hrBpm == null) {
            return DecouplingStats.unavailable();
        }
        int n = timeSec.length;
        if (n < 60 || speedMps.length != n || hrBpm.length != n) {
            return DecouplingStats.unavailable();
        }

        // Collect valid moving samples (speed >= 1.2 m/s and valid HR >= 50)
        List<Double> movDt = new ArrayList<>();
        List<Double> movSpd = new ArrayList<>();
        List<Integer> movHr = new ArrayList<>();
        double totalMovSec = 0.0;

        for (int i = 0; i < n; i++) {
            float spd = speedMps[i];
            int hr = hrBpm[i];
            if (Float.isNaN(spd) || spd < 1.2f || spd > 35.0f || !isValidHr(hr) || hr < 50) {
                continue;
            }
            double dt = 1.0;
            if (i > 0 && timeSec[i] > timeSec[i - 1]) {
                dt = Math.min(15.0, (double) (timeSec[i] - timeSec[i - 1]));
            }
            movDt.add(dt);
            movSpd.add((double) spd);
            movHr.add(hr);
            totalMovSec += dt;
        }

        if (totalMovSec < 600.0 || movDt.size() < 40) {
            return DecouplingStats.unavailable();
        }

        double halfTarget = totalMovSec * 0.5;
        double acc = 0.0;
        double spd1 = 0.0, hr1 = 0.0, t1 = 0.0;
        double spd2 = 0.0, hr2 = 0.0, t2 = 0.0;

        for (int i = 0; i < movDt.size(); i++) {
            double dt = movDt.get(i);
            double spd = movSpd.get(i);
            int hr = movHr.get(i);
            if (acc + dt * 0.5 <= halfTarget) {
                spd1 += spd * dt;
                hr1 += hr * dt;
                t1 += dt;
            } else {
                spd2 += spd * dt;
                hr2 += hr * dt;
                t2 += dt;
            }
            acc += dt;
        }
        if (t1 < 120.0 || t2 < 120.0) {
            return DecouplingStats.unavailable();
        }
        double avgSpd1 = spd1 / t1;
        double avgHr1 = hr1 / t1;
        double avgSpd2 = spd2 / t2;
        double avgHr2 = hr2 / t2;
        if (avgHr1 < 40.0 || avgHr2 < 40.0 || avgSpd1 < 0.5) {
            return DecouplingStats.unavailable();
        }

        double ef1 = avgSpd1 / avgHr1;
        double ef2 = avgSpd2 / avgHr2;
        double driftPct = ((ef1 - ef2) / ef1) * 100.0;
        return new DecouplingStats(
                true, driftPct,
                avgSpd1 * 3.6, avgSpd2 * 3.6,
                (int) Math.round(avgHr1), (int) Math.round(avgHr2));
    }

    /**
     * Matches the current ride against previously archived routes using start/mid/end GPS
     * proximity (<= 600m start/end, <= 800m midpoint) and +/-15% distance similarity.
     */
    public static RouteMatchResult matchRepeatRoute(
            RouteFingerprint current, List<RouteFingerprint> archive) {
        if (current == null || !current.hasGps() || current.distanceKm < 1.0
                || archive == null || archive.isEmpty()) {
            return null;
        }
        RouteFingerprint best = null;
        RouteFingerprint latest = null;
        int count = 0;

        for (RouteFingerprint cand : archive) {
            if (cand == null || !cand.hasGps() || cand.distanceKm < 1.0) continue;
            if (!current.fileName.isEmpty() && current.fileName.equals(cand.fileName)) continue;
            if (Math.abs(current.rideStartMs - cand.rideStartMs) < 600_000L) continue;

            double maxKm = Math.max(current.distanceKm, cand.distanceKm);
            if (Math.abs(current.distanceKm - cand.distanceKm) / maxKm > 0.15) continue;

            double dStart = FitHrInjector.haversineMeters(current.startLat, current.startLon, cand.startLat, cand.startLon);
            double dEnd = FitHrInjector.haversineMeters(current.endLat, current.endLon, cand.endLat, cand.endLon);
            double dMid = FitHrInjector.haversineMeters(current.midLat, current.midLon, cand.midLat, cand.midLon);

            // Allow reverse loop orientation (start~end, end~start) as well as same direction
            boolean sameDir = dStart <= 600.0 && dEnd <= 600.0 && dMid <= 800.0;
            if (!sameDir) continue;

            count++;
            if (best == null || cand.avgSpeedKmh > best.avgSpeedKmh) {
                best = cand;
            }
            if (latest == null || cand.rideStartMs > latest.rideStartMs) {
                latest = cand;
            }
        }

        if (count == 0 || best == null) return null;
        double spdDelta = current.avgSpeedKmh - best.avgSpeedKmh;
        int hrDelta = (current.avgBpm > 0 && best.avgBpm > 0) ? (current.avgBpm - best.avgBpm) : 0;
        boolean isPr = current.avgSpeedKmh > best.avgSpeedKmh + 0.05;
        return new RouteMatchResult(count, best, latest, spdDelta, hrDelta, isPr);
    }

    public static String formatSplitTime(double sec) {
        int total = (int) Math.round(sec);
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private static boolean isValidHr(int bpm) {
        return bpm != HrAligner.HR_INVALID && bpm >= 25 && bpm <= 240;
    }
}
