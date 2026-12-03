import com.yingsheng.hayloufun.hr.FitHrInjector;
import com.yingsheng.hayloufun.hr.HrAligner;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Standalone JVM test suite for FitHrInjector and HrAligner.
 * Exercises synthetic XOSS G+ Gen2 FIT files (without HR, with existing HR,
 * with developer fields, with compressed timestamps, with auto-pause gaps,
 * and with UTC+8 China timezone offset on Watch 4S timestamps).
 */
public final class FitHrInjectorTest {

    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    private static void writeU16LE(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >>> 8) & 0xFF);
    }

    private static void writeU32LE(ByteArrayOutputStream o, long v) {
        o.write((int) (v & 0xFF));
        o.write((int) ((v >>> 8) & 0xFF));
        o.write((int) ((v >>> 16) & 0xFF));
        o.write((int) ((v >>> 24) & 0xFF));
    }

    private static byte[] wrapFit(byte[] body, boolean header12) {
        int hdrSize = header12 ? 12 : 14;
        byte[] out = new byte[hdrSize + body.length + 2];
        out[0] = (byte) hdrSize;
        out[1] = 0x20; // FIT 2.0
        out[2] = (byte) (2140 & 0xFF);
        out[3] = (byte) ((2140 >>> 8) & 0xFF);
        out[4] = (byte) (body.length & 0xFF);
        out[5] = (byte) ((body.length >>> 8) & 0xFF);
        out[6] = (byte) ((body.length >>> 16) & 0xFF);
        out[7] = (byte) ((body.length >>> 24) & 0xFF);
        out[8] = '.';
        out[9] = 'F';
        out[10] = 'I';
        out[11] = 'T';
        if (!header12) {
            int hcrc = FitHrInjector.computeCrc16(out, 0, 12);
            out[12] = (byte) (hcrc & 0xFF);
            out[13] = (byte) ((hcrc >>> 8) & 0xFF);
        }
        System.arraycopy(body, 0, out, hdrSize, body.length);
        int fcrc = FitHrInjector.computeCrc16(out, 0, hdrSize + body.length);
        out[hdrSize + body.length] = (byte) (fcrc & 0xFF);
        out[hdrSize + body.length + 1] = (byte) ((fcrc >>> 8) & 0xFF);
        return out;
    }

    /** Builds a synthetic XOSS G+ Gen2 FIT file (no HR field by default, barometric altitude + GPS + pause gap). */
    private static byte[] buildSyntheticXossFit(
            long rideStartUnixSec,
            boolean includeExistingHr,
            boolean includeDevField,
            boolean includeCompressedTs,
            boolean header12) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        long startFitTs = rideStartUnixSec - FitHrInjector.FIT_EPOCH_OFFSET_SEC;

        // 1) file_id (local 0, global 0): mfg=299 (XOSS-like), prod=202, serial=12345678, product_name="XOSS G+ Gen2"
        b.write(0x40); b.write(0); b.write(0); writeU16LE(b, 0); b.write(4);
        b.write(1); b.write(2); b.write(0x84); // manufacturer uint16
        b.write(2); b.write(2); b.write(0x84); // product uint16
        b.write(3); b.write(4); b.write(0x8C); // serial_number uint32z
        b.write(8); b.write(16); b.write(0x07); // product_name string[16]

        b.write(0x00);
        writeU16LE(b, 299);
        writeU16LE(b, 202);
        writeU32LE(b, 12345678L);
        byte[] pname = new byte[16];
        byte[] srcName = "XOSS G+ Gen2".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(srcName, 0, pname, 0, srcName.length);
        b.write(pname, 0, 16);

        // 2) device_info (local 1, global 23)
        b.write(0x41); b.write(0); b.write(0); writeU16LE(b, 23); b.write(3);
        b.write(2); b.write(2); b.write(0x84);
        b.write(4); b.write(2); b.write(0x84);
        b.write(27); b.write(16); b.write(0x07);

        b.write(0x01);
        writeU16LE(b, 299);
        writeU16LE(b, 202);
        b.write(pname, 0, 16);

        // 3) record (local 2, global 20): timestamp(253), lat(0), lon(1), altitude(2), [hr(3)], [devField]
        int recHdr = includeDevField ? 0x62 : 0x42;
        int nFields = includeExistingHr ? 5 : 4;
        b.write(recHdr); b.write(0); b.write(0); writeU16LE(b, 20); b.write(nFields);
        b.write(253); b.write(4); b.write(0x86); // timestamp uint32
        b.write(0);   b.write(4); b.write(0x85); // position_lat sint32
        b.write(1);   b.write(4); b.write(0x85); // position_long sint32
        b.write(2);   b.write(2); b.write(0x84); // barometric altitude uint16
        if (includeExistingHr) {
            b.write(3); b.write(1); b.write(0x02); // heart_rate uint8
        }
        if (includeDevField) {
            b.write(1); // 1 dev field
            b.write(0); b.write(2); b.write(0); // dev field 0, size 2, dev_idx 0
        }

        // Emit 100 records at 1s interval, then a 180s XOSS auto-pause gap, then 100 more records!
        long[] timestamps = new long[200];
        for (int i = 0; i < 100; i++) timestamps[i] = startFitTs + i;
        for (int i = 0; i < 100; i++) timestamps[100 + i] = startFitTs + 100 + 180 + i;

        for (int i = 0; i < timestamps.length; i++) {
            b.write(0x02);
            writeU32LE(b, timestamps[i]);
            writeU32LE(b, 283450000L + i * 10); // Dhaka-ish lat semicircles
            writeU32LE(b, 1078500000L + i * 10);
            writeU16LE(b, 2600 + i); // barometric altitude
            if (includeExistingHr) {
                b.write(0xFF);
            }
            if (includeDevField) {
                writeU16LE(b, 0xCAFE);
            }
        }

        if (includeCompressedTs) {
            // Compressed-ts record using local 3 (global 20 without explicit field 253)
            b.write(0x43); b.write(0); b.write(0); writeU16LE(b, 20); b.write(1);
            b.write(2); b.write(2); b.write(0x84); // altitude only
            long lastTs = timestamps[timestamps.length - 1];
            int next5 = (int) ((lastTs + 3) & 0x1F);
            b.write(0x80 | (3 << 5) | next5);
            writeU16LE(b, 2850);
        }

        // 4) lap (local 4, global 19)
        long endFitTs = timestamps[timestamps.length - 1] + (includeCompressedTs ? 3 : 0);
        b.write(0x44); b.write(0); b.write(0); writeU16LE(b, 19); b.write(2);
        b.write(253); b.write(4); b.write(0x86);
        b.write(2);   b.write(4); b.write(0x86); // start_time

        b.write(0x04);
        writeU32LE(b, endFitTs);
        writeU32LE(b, startFitTs);

        // 5) session (local 5, global 18)
        b.write(0x45); b.write(0); b.write(0); writeU16LE(b, 18); b.write(5);
        b.write(253); b.write(4); b.write(0x86);
        b.write(7);   b.write(4); b.write(0x86); // total_elapsed_time
        b.write(8);   b.write(4); b.write(0x86); // total_timer_time
        b.write(9);   b.write(4); b.write(0x86); // total_distance
        b.write(22);  b.write(2); b.write(0x84); // total_ascent

        b.write(0x05);
        writeU32LE(b, endFitTs);
        writeU32LE(b, 380000L);
        writeU32LE(b, 200000L);
        writeU32LE(b, 185000L);
        writeU16LE(b, 42);

        return wrapFit(b.toByteArray(), header12);
    }

    public static void main(String[] args) {
        long rideStart = 1796280000L; // UTC Unix sec

        // Test 1: XOSS FIT without HR field + unpaused Indoor cycle Watch 4S HR (5s cadence across XOSS 180s pause gap)
        byte[] rawFit = buildSyntheticXossFit(rideStart, false, true, true, false);
        FitHrInjector.FitSummary pre = FitHrInjector.inspect(rawFit);
        check(pre.headerCrcValid && pre.fileCrcValid, "Original synthetic FIT CRCs must be valid");
        check("XOSS G+ Gen2".equals(pre.productName), "file_id product_name parsed");
        check(pre.manufacturerId == 299 && pre.productId == 202, "file_id mfg/prod parsed");
        check(pre.recordCount == 201, "Expected 201 records (200 normal + 1 compressed-ts), got " + pre.recordCount);
        check(pre.existingHrCount == 0, "Expected 0 existing HR samples");
        check(pre.altitudeRecordCount == 201, "All 201 barometric altitude samples present");

        // Build Watch 4S Indoor cycle unpaused wall-clock tape: 390s total at 5s interval = 78 samples
        // First 100s (0..100s) ~ 135 bpm, middle of 180s stop (105..275s) ~ 105 bpm, final 100s (280..385s) ~ 160 bpm
        int[] hr = new int[78];
        for (int i = 0; i < hr.length; i++) {
            int t = i * 5;
            if (t <= 100) hr[i] = 135;
            else if (t < 280) hr[i] = 105;
            else hr[i] = 160;
        }
        HrAligner.HrSession sess = new HrAligner.HrSession(
                rideStart * 1000L, (rideStart + 390) * 1000L, 390, 18, 5, hr, System.currentTimeMillis());

        FitHrInjector.MergeResult mr = FitHrInjector.injectHeartRate(rawFit, sess, 0L);
        check(mr.matchedRecords == 201, "Expected all 201 records matched, got " + mr.matchedRecords);
        check(mr.avgBpm >= 146 && mr.avgBpm <= 149, "Expected avg BPM ~148 (skipping 105 bpm stop gap!), got " + mr.avgBpm);
        check(mr.maxBpm == 160, "Expected max BPM 160, got " + mr.maxBpm);
        check(mr.minBpm == 135, "Expected min BPM 135 (stop-gap HR excluded!), got " + mr.minBpm);

        // Re-inspect merged FIT strictly!
        FitHrInjector.FitSummary post = FitHrInjector.inspect(mr.mergedFit);
        check(post.headerCrcValid && post.fileCrcValid, "Merged FIT header & file CRC-16 must pass");
        check("XOSS G+ Gen2".equals(post.productName), "Merged FIT must preserve file_id product_name verbatim");
        check(post.manufacturerId == 299 && post.productId == 202, "Merged FIT must preserve file_id mfg/prod");
        check("XOSS G+ Gen2".equals(post.deviceInfoName), "Merged FIT must preserve device_info verbatim");
        check(post.recordCount == 201, "Merged FIT record count unchanged");
        check(post.existingHrCount == 201, "Merged FIT must contain 201 valid HR records, got " + post.existingHrCount);
        check(post.altitudeRecordCount == 201, "Merged FIT must preserve all 201 barometric altitude records");
        check(post.gpsRecordCount == 200, "Merged FIT must preserve all 200 GPS records");
        check(post.sessionAscentM == 42, "Merged FIT must preserve session ascent");

        // Test 2: Watch 4S startTime stored shifted by +8h (China CST) -> auto-TZ detector recovers -8h shift!
        HrAligner.HrSession cstSess = new HrAligner.HrSession(
                (rideStart + 8 * 3600L) * 1000L,
                (rideStart + 8 * 3600L + 390) * 1000L,
                390, 18, 5, hr, System.currentTimeMillis());
        FitHrInjector.MergeResult mrCst = FitHrInjector.injectHeartRate(rawFit, cstSess, 0L);
        check(mrCst.alignment.autoTzShiftSec == -8 * 3600L, "Expected -8h auto TZ shift, got " + mrCst.alignment.autoTzShiftSec);
        check(mrCst.matchedRecords == 201, "CST shifted session should still match 201/201 records");

        // Test 3: 12-byte FIT header + existing field 3 (heart_rate) updated in-place + partial HR gap uses 0xFF sentinel
        byte[] raw12 = buildSyntheticXossFit(rideStart, true, false, false, true);
        int[] shortHr = new int[20]; // only covers first 100s (0..95s)
        Arrays.fill(shortHr, 142);
        HrAligner.HrSession partial = new HrAligner.HrSession(
                rideStart * 1000L, (rideStart + 100) * 1000L, 100, 18, 5, shortHr, System.currentTimeMillis());
        FitHrInjector.MergeResult mrPartial = FitHrInjector.injectHeartRate(raw12, partial, 0L);
        FitHrInjector.FitSummary postPartial = FitHrInjector.inspect(mrPartial.mergedFit);
        check(postPartial.headerCrcValid && postPartial.fileCrcValid, "12B->14B upgraded FIT CRCs must pass");
        check(mrPartial.matchedRecords == 100, "Only first 100 records should match, got " + mrPartial.matchedRecords);
        check(postPartial.existingHrCount == 100, "Unmatched records must use 0xFF invalid sentinel (not 0), got " + postPartial.existingHrCount);

        // Test 4: Floating-point interval beats Health Connect's integer-division drift bug!
        // 1800s ride with 361 samples -> integer div gives 4s (356s drift), floating-point gives 4.986s (zero drift)
        int[] longHr = new int[361];
        Arrays.fill(longHr, 150);
        HrAligner.HrSession floatSess = new HrAligner.HrSession(
                rideStart * 1000L, (rideStart + 1800) * 1000L, 1800, 18, 0, longHr, System.currentTimeMillis());
        check(Math.abs(floatSess.effectiveIntervalSec() - (1800.0 / 361.0)) < 1e-6,
                "Expected exact floating-point interval ~4.986s, got " + floatSess.effectiveIntervalSec());

        // Test 5: JSON round-trip and Arrays.toString parsing
        int[] parsed = HrAligner.parseIntListString("[132, 134, 0, 155, 255]");
        check(Arrays.equals(parsed, new int[]{132, 134, 0, 155, 255}), "Arrays.toString parse");
        HrAligner.HrSession rt = HrAligner.HrSession.fromJson(sess.toJson());
        check(rt != null && rt.startTimeMs == sess.startTimeMs && Arrays.equals(rt.heartrate, sess.heartrate),
                "HrSession JSON round-trip");

        System.out.println("ALL " + passed + " FIT + HR ALIGNER UNIT TESTS PASSED!");
    }
}
