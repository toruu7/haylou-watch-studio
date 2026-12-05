import com.yingsheng.hayloufun.hr.FitGpxExporter;
import com.yingsheng.hayloufun.hr.FitHrInjector;
import com.yingsheng.hayloufun.hr.FluidPhysics;
import com.yingsheng.hayloufun.hr.HrAligner;
import com.yingsheng.hayloufun.hr.IntervalsProtocol;
import com.yingsheng.hayloufun.hr.RideInsights;
import com.yingsheng.hayloufun.hr.WeatherProtocol;
import com.yingsheng.hayloufun.hr.XossProtocol;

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

    public static void main(String[] args) throws Exception {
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

        // Test 6: XossProtocol XLinkCommand XOR framing & parsing
        byte[] getWorkoutsCmd = XossProtocol.buildGetFileCommand("workouts.json");
        check(getWorkoutsCmd.length == 15 && getWorkoutsCmd[0] == XossProtocol.CMD_GET_FILE,
                "GET_FILE frame length & opcode");
        XossProtocol.CommandFrame parsedCmd = XossProtocol.parseCommand(getWorkoutsCmd);
        check(parsedCmd != null && parsedCmd.checksumValid
                        && parsedCmd.opcode == XossProtocol.CMD_GET_FILE
                        && "workouts.json".equals(new String(parsedCmd.payload, java.nio.charset.StandardCharsets.UTF_8)),
                "GET_FILE command parse + XOR checksum valid");
        byte[] badCmd = getWorkoutsCmd.clone();
        badCmd[badCmd.length - 1] ^= 0x01;
        XossProtocol.CommandFrame parsedBad = XossProtocol.parseCommand(badCmd);
        check(parsedBad != null && !parsedBad.checksumValid, "Corrupted command checksum rejected");

        byte[] reqState = XossProtocol.buildRequestStateCommand();
        check(reqState.length == 2 && reqState[0] == (byte) 0xFF && reqState[1] == (byte) 0xFF,
                "CMD_REQUEST_DEVICE_STATE frame [0xFF, 0xFF]");

        // Test 7: XossProtocol YMODEM SOH (128B) + STX (1024B) chunked reassembly + big-endian FIT CRC-16
        byte[] blk0Payload = new byte[128];
        byte[] hdrStr = "workouts.json 512".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        System.arraycopy(hdrStr, 0, blk0Payload, 0, hdrStr.length);
        byte[] sohPkt = buildYmodemPacket(XossProtocol.YM_SOH, 0, blk0Payload);
        XossProtocol.YmodemPacketAssembler asm = new XossProtocol.YmodemPacketAssembler();
        java.util.List<XossProtocol.YmodemPacket> collected = new java.util.ArrayList<>();
        // Feed in 20-byte BLE MTU chunks!
        for (int off = 0; off < sohPkt.length; off += 20) {
            byte[] chunk = Arrays.copyOfRange(sohPkt, off, Math.min(sohPkt.length, off + 20));
            collected.addAll(asm.feed(chunk));
        }
        check(collected.size() == 1 && collected.get(0).crcValid && collected.get(0).seq == 0,
                "Fragmented 20B-MTU SOH packet reassembled with valid big-endian XOSS CRC-16");
        XossProtocol.HeaderInfo h0 = XossProtocol.parseHeaderBlock0(collected.get(0).data);
        check(h0 != null && "workouts.json".equals(h0.fileName) && h0.fileSize == 512L,
                "XOSS space-separated Block 0 header parsed");

        // Standard null-separated YMODEM Block 0 header fallback
        byte[] nullHdr = new byte[128];
        byte[] nh = "20261203.fit\u000048230\u0000".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        System.arraycopy(nh, 0, nullHdr, 0, nh.length);
        XossProtocol.HeaderInfo hNull = XossProtocol.parseHeaderBlock0(nullHdr);
        check(hNull != null && "20261203.fit".equals(hNull.fileName) && hNull.fileSize == 48230L,
                "Null-separated Block 0 header parsed");

        // STX 1024-byte packet + corrupted CRC detection + EOT detection
        byte[] data1024 = new byte[1024];
        for (int i = 0; i < data1024.length; i++) data1024[i] = (byte) ((i * 37) & 0xFF);
        byte[] stxPkt = buildYmodemPacket(XossProtocol.YM_STX, 1, data1024);
        collected.clear();
        for (int off = 0; off < stxPkt.length; off += 244) {
            collected.addAll(asm.feed(Arrays.copyOfRange(stxPkt, off, Math.min(stxPkt.length, off + 244))));
        }
        check(collected.size() == 1 && collected.get(0).crcValid && collected.get(0).seq == 1
                        && Arrays.equals(collected.get(0).data, data1024),
                "STX 1024B YMODEM packet reassembled and payload matched");

        byte[] corruptStx = stxPkt.clone();
        corruptStx[50] ^= 0x55;
        java.util.List<XossProtocol.YmodemPacket> badList = asm.feed(corruptStx);
        check(badList.size() == 1 && !badList.get(0).crcValid, "Corrupted STX CRC rejected");

        java.util.List<XossProtocol.YmodemPacket> eotList = asm.feed(new byte[]{XossProtocol.YM_EOT});
        check(eotList.size() == 1 && eotList.get(0).isEot, "Single-byte EOT detected");

        // Test 8: workouts.json & legacy filelist.txt parsers + FIT header check
        String sampleJson = "{\"device_model\":\"G+ Gen2\",\"workouts\":[[202612010759,48230,0],[\"202612030800\",12040,1],[999,0,0]]}";
        java.util.List<XossProtocol.WorkoutEntry> wList = XossProtocol.parseWorkoutsJson(sampleJson);
        check(wList.size() == 2
                        && "202612010759.fit".equals(wList.get(0).fileName) && wList.get(0).size == 48230L
                        && "202612030800.fit".equals(wList.get(1).fileName) && wList.get(1).size == 12040L,
                "workouts.json parsed (skipping zero-size broken entry)");

        String sampleTxt = "20261201_0759.fit 48230 0\n20261203_0800.fit 12040 1\nbadline\n";
        java.util.List<XossProtocol.WorkoutEntry> legacyList = XossProtocol.parseFilelistTxt(sampleTxt);
        check(legacyList.size() == 2 && "20261203_0800.fit".equals(legacyList.get(1).fileName),
                "filelist.txt legacy parser");
        check(XossProtocol.looksLikeValidFit(rawFit) && !XossProtocol.looksLikeValidFit(new byte[32]),
                "FIT magic header validation");
        long parsedXossTs = XossProtocol.parseWorkoutTimestampMs("20261110195425.fit");
        check(parsedXossTs > 1_700_000_000_000L && XossProtocol.parseWorkoutTimestampMs("workouts.json") == 0L,
                "XOSS yyyyMMddHHmmss.fit filename timestamp parsing");

        // Test 9: Intervals.icu free API protocol (Basic auth, multipart FIT, deduplication, profile parsing)
        String authHdr = IntervalsProtocol.buildBasicAuthHeader("my_secret");
        check("Basic QVBJX0tFWTpteV9zZWNyZXQ=".equals(authHdr),
                "Intervals.icu HTTP Basic API_KEY:<key> encoding");
        String extId = IntervalsProtocol.buildExternalId("20261110195425_with_hr.fit");
        check("xoss_fit_20261110195425".equals(extId),
                "Intervals.icu deterministic external_id normalization");
        String icuUrl = IntervalsProtocol.buildUploadUrl(extId, "Morning Loop");
        check(icuUrl.contains("external_id=xoss_fit_20261110195425") && icuUrl.contains("name=Morning+Loop"),
                "Intervals.icu upload URL query parameters");
        byte[] mp = IntervalsProtocol.buildFitMultipartBody("BND123", "ride.fit", rawFit);
        String mpHead = new String(mp, 0, Math.min(200, mp.length), StandardCharsets.UTF_8);
        check(mpHead.contains("--BND123\r\n") && mpHead.contains("name=\"file\"; filename=\"ride.fit\"")
                        && mp.length > rawFit.length + 100,
                "Intervals.icu multipart/form-data FIT framing");
        IntervalsProtocol.AthleteProfile prof = IntervalsProtocol.parseAthleteProfile(
                "{\"id\":\"i99812\",\"name\":\"Demo Rider\",\"max_hr\":192,\"icu_resting_hr\":54}");
        check("i99812".equals(prof.id) && "Demo Rider".equals(prof.name) && prof.maxHr == 192 && prof.restingHr == 54,
                "Intervals.icu athlete profile JSON parsing");
        check("i445566".equals(IntervalsProtocol.parseActivityId("{\"id\":\"i445566\",\"type\":\"Ride\"}")),
                "Intervals.icu upload response activity ID parsing");

        // Test 11: Richer Ride Preview analytics (elevation profile, moving vs elapsed, HR zones Z1-Z5, TRIMP)
        FitHrInjector.FitSummary richSum = FitHrInjector.inspect(rawFit, 190, 60);
        check(richSum.elevationSparklineM.length > 20 && !Float.isNaN(richSum.minElevationM)
                        && richSum.maxElevationM >= richSum.minElevationM,
                "FIT elevation sparkline & min/max meters extracted");
        // Synthetic ride has 100s active + 180s auto-pause gap + 100s active -> elapsed ~379s, moving ~198s
        check(richSum.effectiveElapsedSec() >= 370.0 && richSum.effectiveMovingSec() < 220.0
                        && richSum.effectiveMovingSec() >= 190.0,
                "Moving time excludes 180s XOSS auto-pause gap (mov=" + richSum.effectiveMovingSec()
                        + ", el=" + richSum.effectiveElapsedSec() + ")");
        FitHrInjector.MergeResult richMerge = FitHrInjector.injectHeartRate(rawFit, sess, 0L, 190, 60);
        check(richMerge.analytics != null && richMerge.analytics.totalHrSec > 180 && richMerge.analytics.totalHrSec < 240,
                "HR Zone total seconds caps stop-gap cleanly (totalHrSec=" + richMerge.analytics.totalHrSec + ")");
        float pctSum = 0f;
        for (float zp : richMerge.analytics.zonePct) pctSum += zp;
        check(Math.abs(pctSum - 100.0f) < 0.1f, "HR Zones Z1-Z5 percentages sum to 100%");
        check(richMerge.analytics.trimp > 1.0 && !"No HR".equals(richMerge.analytics.loadLabel()),
                "Banister TRIMP training load computed (" + richMerge.analytics.trimp + ")");

        // Test 12: Apple WWDC FluidPhysics (rubber-banding, momentum projection, critically/under-damped springs)
        check(FluidPhysics.rubberband(0f, 1080f, 0.55f) == 0f, "Rubberband zero overshoot returns 0");
        float rbSmall = FluidPhysics.rubberband(120f, 1080f, 0.55f);
        float rbLarge = FluidPhysics.rubberband(400f, 1080f, 0.55f);
        float rbNeg = FluidPhysics.rubberband(-120f, 1080f, 0.55f);
        check(rbSmall > 0f && rbSmall < 120f && rbLarge > rbSmall && rbLarge < 400f,
                "Rubberband is strictly compressive and monotonic");
        check(Math.abs(rbNeg + rbSmall) < 0.001f, "Rubberband preserves odd symmetry");
        check(FluidPhysics.resolveTargetPage(140f, 4500f, 1080, 3, 0) == 1,
                "Fast leftward flick advances to next page from small drag");
        check(FluidPhysics.resolveTargetPage(160f, 50f, 1080, 3, 0) == 0,
                "Slow short drag snaps back to start page");
        check(FluidPhysics.resolveTargetPage(100f, 40000f, 1080, 3, 0) == 1,
                "Single flick is clamped to +/-1 page jump");
        check(FluidPhysics.resolveTargetPage(-200f, -5000f, 1080, 3, 0) == 0
                        && FluidPhysics.resolveTargetPage(2300f, 5000f, 1080, 3, 2) == 2,
                "Boundary pages clamp within [0, pageCount - 1]");

        FluidPhysics.SpringState crit = new FluidPhysics.SpringState(0f, 0f);
        float maxCritVal = 0f;
        for (int f = 0; f < 72; f++) { // 600ms at 120Hz
            FluidPhysics.stepSpring(crit, 1080f, 1.0f, 0.28f, 1f / 120f);
            if (crit.value > maxCritVal) maxCritVal = crit.value;
        }
        check(FluidPhysics.isSettled(crit, 1080f, 1.0f, 10.0f) && maxCritVal <= 1081.0f,
                "Critically damped tab-tap spring settles within 600ms without overshoot");

        FluidPhysics.SpringState under = new FluidPhysics.SpringState(240f, 3200f);
        for (int f = 0; f < 84; f++) { // 700ms at 120Hz
            FluidPhysics.stepSpring(under, 1080f, 0.88f, 0.30f, 1f / 120f);
        }
        check(FluidPhysics.isSettled(under, 1080f, 1.5f, 12.0f),
                "Velocity-seeded swipe spring settles cleanly within 700ms");

        // Test 13: v3.3.0 GPS route polyline, scrubbing arrays, Auto-Align HR, Home Privacy Crop, Smart Titles & Intervals Wellness
        check(richSum.routeLatDeg.length >= 100 && richSum.routeLonDeg.length == richSum.routeLatDeg.length,
                "GPS route polyline extracted for offline map (" + richSum.routeLatDeg.length + " pts)");
        check(!Double.isNaN(richSum.startLatDeg) && !Double.isNaN(richSum.startLonDeg),
                "Ride start lat/lon extracted for Home Privacy Crop");
        check(richSum.elapsedSparklineSec.length == richSum.elevationSparklineM.length
                        && richMerge.routeMergedHr.length == richSum.routeLatDeg.length,
                "Scrubbing elapsed array & route-aligned merged HR arrays match lengths");

        double degMeters = FitHrInjector.haversineMeters(23.0, 90.0, 24.0, 90.0);
        check(degMeters > 110_000.0 && degMeters < 112_500.0,
                "Haversine 1-degree latitude distance accurate (" + Math.round(degMeters) + "m)");

        // Home Privacy Crop: time trim 15s start & 15s end -> valid CRC-recalculated FIT with fewer records
        FitHrInjector.PrivacyCropResult cropped = FitHrInjector.applyPrivacyCrop(
                richMerge.mergedFit, Double.NaN, Double.NaN, 0.0, 15, 15);
        check(cropped.wasModified() && cropped.trimmedStartRecords >= 14 && cropped.trimmedEndRecords >= 12,
                "Privacy crop trimmed start & end records (" + cropped.trimmedStartRecords + "/" + cropped.trimmedEndRecords + ")");
        FitHrInjector.FitSummary croppedSum = FitHrInjector.inspect(cropped.croppedFit, 190, 60);
        check(croppedSum.headerCrcValid && croppedSum.fileCrcValid && croppedSum.recordCount == cropped.keptRecords,
                "Privacy-cropped FIT passes header + file CRC-16 and record count check");

        // Geo-radius Home Privacy Crop around ride start point (12m radius trims leading start points only)
        FitHrInjector.PrivacyCropResult geoCropped = FitHrInjector.applyPrivacyCrop(
                richMerge.mergedFit, richSum.startLatDeg, richSum.startLonDeg, 12.0, 0, 0);
        check(geoCropped.wasModified() && geoCropped.trimmedStartRecords >= 10 && geoCropped.trimmedEndRecords == 0,
                "Geo-radius privacy crop trimmed home start points (" + geoCropped.trimmedStartRecords + ")");

        // Auto-Align HR offset runs cleanly within [-15s, +15s]
        FitHrInjector.AutoAlignResult alignEst = FitHrInjector.estimateBestOffsetSec(rawFit, sess);
        check(alignEst.bestOffsetSec >= -15L && alignEst.bestOffsetSec <= 15L && alignEst.coveragePct > 80.0,
                "Auto-Align HR offset returned bounded estimate (" + alignEst.bestOffsetSec + "s, cov=" + alignEst.coveragePct + "%)");

        // Smart Ride Titles
        check("Morning Ride".equals(FitHrInjector.suggestRideTitle(richSum, null, 7)),
                "Smart title detects Morning Ride");
        FitHrInjector.FitSummary climbSum = new FitHrInjector.FitSummary();
        climbSum.sessionDistanceM = 20_000.0;
        climbSum.sessionAscentM = 520;
        check("Afternoon Climb".equals(FitHrInjector.suggestRideTitle(climbSum, null, 15)),
                "Smart title detects Afternoon Climb");

        // Intervals.icu Wellness CTL / ATL / TSB parsing
        check("https://intervals.icu/api/v1/athlete/0/wellness/2026-12-03"
                        .equals(IntervalsProtocol.buildWellnessUrl("2026-12-03")),
                "Intervals.icu wellness URL builder");
        IntervalsProtocol.WellnessMetrics wm = IntervalsProtocol.parseWellnessJson(
                "{\"id\":\"2026-12-03\",\"ctl\":48.5,\"atl\":54.2,\"rampRate\":3.1}");
        check(wm.valid && Math.abs(wm.ctl - 48.5) < 0.01 && Math.abs(wm.atl - 54.2) < 0.01
                        && Math.abs(wm.tsb - (-5.7)) < 0.05,
                "Intervals.icu wellness CTL/ATL/TSB Form math");

        // Test 14: Direct XOSS Head-Unit BLE Protocol (Clock Sync, AGPS Upload YMODEM, Features, Settings)
        byte[] sendFileCmd = XossProtocol.buildSendFileCommand(XossProtocol.FILE_OFFLINE_GNSS);
        XossProtocol.CommandFrame sfParsed = XossProtocol.parseCommand(sendFileCmd);
        check(sfParsed != null && sfParsed.checksumValid && sfParsed.opcode == XossProtocol.CMD_SEND_FILE
                        && XossProtocol.FILE_OFFLINE_GNSS.equals(new String(sfParsed.payload, StandardCharsets.UTF_8)),
                "CMD_SEND_FILE (0x07) frame & XOR checksum");

        long testUtc = 1_765_000_000L;
        long testLocal = testUtc + 6 * 3600L;
        byte[] timeCmd = XossProtocol.buildSendTimeCommand(testUtc, testLocal);
        XossProtocol.CommandFrame tfParsed = XossProtocol.parseCommand(timeCmd);
        check(tfParsed != null && tfParsed.checksumValid && tfParsed.opcode == XossProtocol.CMD_SEND_TIME
                        && tfParsed.payload.length == 8
                        && XossProtocol.readUInt32LE(tfParsed.payload, 0) == testUtc
                        && XossProtocol.readUInt32LE(tfParsed.payload, 4) == testLocal,
                "CMD_SEND_TIME (0x56) dual UTC+Local LE encoding");

        XossProtocol.CommandFrame tfUtc = XossProtocol.parseCommand(XossProtocol.buildSendTimeUtcCommand(testUtc));
        check(tfUtc != null && tfUtc.checksumValid && tfUtc.opcode == XossProtocol.CMD_SEND_TIME_UTC
                        && tfUtc.payload.length == 4
                        && XossProtocol.readUInt32LE(tfUtc.payload, 0) == testUtc,
                "CMD_SEND_TIME_UTC (0x54) 4-byte LE UTC encoding for XOSS G+ Gen2 (N8)");

        XossProtocol.StorageInfo stInfo = XossProtocol.parseStorageCapacity(
                "224/8104".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        check(stInfo != null && stInfo.remainingKb == 224 && stInfo.totalKb == 8104
                        && stInfo.usedPercent() == 97 && stInfo.remainingHours() == 2,
                "Storage capacity (0x0A '224/8104') parser & remaining hours math");

        XossProtocol.CommandFrame ephCmd = XossProtocol.parseCommand(XossProtocol.buildRequestEphemerisExpiredCommand());
        check(ephCmd != null && ephCmd.checksumValid && ephCmd.opcode == XossProtocol.CMD_REQUEST_EPHEMERIS_EXPIRED_TIME,
                "CMD_REQUEST_EPHEMERIS_EXPIRED_TIME (0x77) frame");

        byte[] blk0 = XossProtocol.buildYmodemHeaderBlock0("offline.gnss", 24576L);
        check(blk0.length == 133 && blk0[0] == XossProtocol.YM_SOH, "YMODEM upload Block 0 is 133B SOH");
        XossProtocol.YmodemPacketAssembler upAsm = new XossProtocol.YmodemPacketAssembler();
        java.util.List<XossProtocol.YmodemPacket> upPkts = upAsm.feed(blk0);
        check(upPkts.size() == 1 && upPkts.get(0).crcValid, "YMODEM Block 0 round-trips with valid big-endian CRC-16");
        XossProtocol.HeaderInfo upHdr = XossProtocol.parseHeaderBlock0(upPkts.get(0).data);
        check(upHdr != null && "offline.gnss".equals(upHdr.fileName) && upHdr.fileSize == 24576L,
                "YMODEM Block 0 space-separated filename + size verified");

        byte[] sampleBin = new byte[1024];
        for (int i = 0; i < sampleBin.length; i++) sampleBin[i] = (byte) ((i * 37) & 0xFF);
        byte[] upStxPkt = XossProtocol.buildYmodemDataPacket(1, sampleBin, 0, sampleBin.length, true);
        check(upStxPkt.length == 1029 && upStxPkt[0] == XossProtocol.YM_STX, "YMODEM STX upload packet is 1029B");
        upAsm.reset();
        java.util.List<XossProtocol.YmodemPacket> stxOut = upAsm.feed(upStxPkt);
        check(stxOut.size() == 1 && stxOut.get(0).crcValid && stxOut.get(0).seq == 1
                        && java.util.Arrays.equals(sampleBin, stxOut.get(0).data),
                "YMODEM STX 1024B packet round-trips intact");

        byte[] rawFeat = new byte[28];
        rawFeat[0] = (byte) ((1 << 0) | (1 << 1) | (1 << 2)); // gnss + agps + bleOta
        rawFeat[1] = (byte) ((1 << 0) | (1 << 2)); // bit 8 airTag + bit 10 customKey
        rawFeat[8] = (byte) (1 << 2); // customSportScreen
        rawFeat[20] = (byte) ((1 << 0) | (1 << 2) | (1 << 4)); // ant + hr + power
        XossProtocol.XossFeaturesInfo feats = XossProtocol.parseFeatures(rawFeat);
        check(feats != null && feats.gnss && feats.offlineEphemeris && feats.bleOta
                        && feats.airTag && feats.customKey && feats.customSportScreen
                        && feats.antSensor && feats.hrSensor && feats.powerSensor && !feats.bleSensor,
                "28-byte XossFeatures (6e400005) bitmask decoding");

        // Verified live XOSS G+ Gen2 (N8 FW V1.09.2980) settings.json v2.0.0 schema:
        // auto_pause: 0 = On, 1 = Off; overwrite: 0 = Auto/On, 1 = Off; no gps_model or wheel_size
        String n8Cfg = "{\"version\":\"2.0.0\",\"device_model\":\"N8\",\"sn\":\"01525894\",\"update_at\":1796281216,"
                + "\"settings\":{\"language_i18n\":\"en\",\"unit\":0,\"temperature_unit\":0,\"time_formatter\":0,"
                + "\"backlight\":0,\"auto_pause\":0,\"overwrite\":0,\"keytone\":true}}";
        XossProtocol.DeviceSettings ds = XossProtocol.parseDeviceSettings(XossProtocol.FILE_SETTINGS_JSON, n8Cfg);
        check(ds != null && ds.hasAutoPause && ds.isAutoPauseOn() && ds.autoPause == 0
                        && ds.hasOverwrite && ds.isOverwriteOn() && ds.overwrite == 0
                        && ds.hasKeytone && ds.keytone && ds.hasBacklight && ds.backlight == 0
                        && ds.hasUnit && ds.unit == 0 && ds.hasTemperatureUnit && ds.temperatureUnit == 0
                        && ds.hasTimeFormatter && ds.timeFormatter == 0
                        && !ds.hasGpsModel && !ds.hasWheelSize,
                "XOSS G+ Gen2 (N8) settings.json parser & verified Auto-Pause/Overwrite polarity");
        ds.setAutoPauseOn(false);
        ds.setOverwriteOn(false);
        ds.backlight = 2;
        ds.keytone = false;
        ds.unit = 1;
        ds.temperatureUnit = 1;
        ds.timeFormatter = 1;
        String patchedCfg = XossProtocol.patchDeviceSettingsJson(ds, 1_796_300_000L);
        XossProtocol.DeviceSettings ds2 = XossProtocol.parseDeviceSettings(XossProtocol.FILE_SETTINGS_JSON, patchedCfg);
        check(ds2 != null && !ds2.isAutoPauseOn() && ds2.autoPause == 1
                        && !ds2.isOverwriteOn() && ds2.overwrite == 1
                        && ds2.backlight == 2 && !ds2.keytone && ds2.unit == 1
                        && ds2.temperatureUnit == 1 && ds2.timeFormatter == 1
                        && patchedCfg.contains("\"sn\":\"01525894\"")
                        && patchedCfg.contains("\"language_i18n\":\"en\"")
                        && patchedCfg.contains("\"update_at\":1796300000"),
                "DeviceSettings in-place JSON patcher updates polarity, timestamp & preserves firmware metadata");

        // Verified live N8 gear_profile.json (multi-bike safe active-gear selection & wheel_size patching)
        String gearJson = "{\"version\":\"1.0.0\",\"update_at\":1796281216,\"gears\":["
                + "{\"gid\":0,\"weight\":13000,\"wheel_size\":2288,\"activated\":false,\"name\":\"MTB\",\"type\":\"bike\"},"
                + "{\"gid\":1,\"weight\":11000,\"wheel_size\":2096,\"activated\":true,\"name\":\"Vi\",\"type\":\"bike\"}]}";
        XossProtocol.GearProfile gp = XossProtocol.parseGearProfile(gearJson);
        check(gp != null && "Vi".equals(gp.bikeName) && gp.wheelSizeMm == 2096 && gp.weightGrams == 11000,
                "GearProfile parser picks activated bike ('Vi', 2096 mm, 11.0 kg)");
        gp.wheelSizeMm = 2136;
        String patchedGear = XossProtocol.patchGearProfileJson(gp, 1_796_300_001L);
        XossProtocol.GearProfile gp2 = XossProtocol.parseGearProfile(patchedGear);
        check(gp2 != null && "Vi".equals(gp2.bikeName) && gp2.wheelSizeMm == 2136
                        && patchedGear.contains("\"wheel_size\":2288")
                        && patchedGear.contains("\"update_at\":1796300001"),
                "GearProfile patcher updates only activated bike wheel_size & update_at");

        // Verified live N8 user_profile.json
        String userJson = "{\"version\":\"1.0.0\",\"user_name\":\"XOSS#3E151A\",\"weight\":75000,\"height\":1720,"
                + "\"MAXHR\":180,\"LTHR\":160,\"FTP\":160,\"ALAHR\":0,\"ALASPEED\":0,\"time_zone\":21600}";
        XossProtocol.UserProfile up = XossProtocol.parseUserProfile(userJson);
        check(up != null && "XOSS#3E151A".equals(up.userName) && up.maxHr == 180 && up.lthr == 160
                        && up.ftp == 160 && up.weightGrams == 75000 && up.timeZoneSec == 21600,
                "UserProfile parser decodes MAXHR/LTHR/FTP/weight/timezone");

        // Test 15: RideInsights (Best Splits, Peak HR, Auto-Detected Climbs, Aerobic Decoupling, Repeat-Route PR)
        int insN = 1200; // 20 minutes @ 1Hz, 8 m/s (~28.8 km/h) -> 9.6 km
        long[] insT = new long[insN];
        double[] insD = new double[insN];
        float[] insE = new float[insN];
        float[] insS = new float[insN];
        int[] insHr = new int[insN];
        int[] insSteadyHr = new int[insN];
        for (int i = 0; i < insN; i++) {
            insT[i] = 1_765_000_000L + i;
            insD[i] = i * 8.0;
            insS[i] = 8.0f;
            // Sustained 600m climb from idx 200..275 (+30m -> 5.0% grade)
            if (i < 200) insE[i] = 20.0f;
            else if (i <= 275) insE[i] = 20.0f + ((i - 200) * (30.0f / 75.0f));
            else insE[i] = 50.0f;
            insHr[i] = (i < 600) ? 140 : 158; // noticeable 2nd-half cardiac drift
            insSteadyHr[i] = 145;
        }
        RideInsights.InsightsReport rep = RideInsights.analyze(insT, insD, insE, insS, insHr);
        check(rep.bestSplits.size() >= 2 && "1 km".equals(rep.bestSplits.get(0).label)
                        && Math.abs(rep.bestSplits.get(0).speedKmh - 28.8) < 0.5,
                "RideInsights best 1km & 5km splits (" + rep.bestSplits.size() + " splits)");
        check(rep.peakHrs.size() >= 2 && rep.peakHrs.get(0).avgBpm == 158,
                "RideInsights peak 1m & 5m HR (" + rep.peakHrs.get(0).avgBpm + " bpm)");
        check(!rep.climbs.isEmpty(), "RideInsights auto-detected sustained climb (count=" + rep.climbs.size() + ")");
        check(rep.climbs.get(0).gainM >= 22.0 && rep.climbs.get(0).avgGradePct >= 3.5
                        && rep.climbs.get(0).vamMPerHr > 500,
                "RideInsights climb metrics valid (gain=" + Math.round(rep.climbs.get(0).gainM) + "m, VAM=" + rep.climbs.get(0).vamMPerHr + ")");
        check(rep.decoupling.valid && rep.decoupling.driftPct > 8.0 && "High Drift".equals(rep.decoupling.ratingLabel()),
                "RideInsights aerobic decoupling flags high drift (" + String.format(java.util.Locale.US, "%.1f%%", rep.decoupling.driftPct) + ")");
        RideInsights.DecouplingStats steadyDec = RideInsights.computeDecoupling(insT, insS, insSteadyHr);
        check(steadyDec.valid && Math.abs(steadyDec.driftPct) < 1.0 && "Solid Base".equals(steadyDec.ratingLabel()),
                "RideInsights aerobic decoupling confirms Solid Base when steady");

        RideInsights.RouteFingerprint fpNow = new RideInsights.RouteFingerprint(
                "today.fit", 1_765_500_000_000L, 25.0, 3000.0, 30.0, 148,
                23.800, 90.400, 23.850, 90.420, 23.801, 90.401);
        RideInsights.RouteFingerprint fpOld = new RideInsights.RouteFingerprint(
                "last_week.fit", 1_765_000_000_000L, 24.5, 3150.0, 28.0, 152,
                23.801, 90.400, 23.851, 90.421, 23.800, 90.402);
        RideInsights.RouteFingerprint fpFar = new RideInsights.RouteFingerprint(
                "other_city.fit", 1_764_000_000_000L, 25.0, 3000.0, 32.0, 150,
                24.500, 91.200, 24.550, 91.250, 24.500, 91.200);
        RideInsights.RouteMatchResult prMatch = RideInsights.matchRepeatRoute(
                fpNow, java.util.Arrays.asList(fpOld, fpFar));
        check(prMatch != null && prMatch.priorCount == 1 && prMatch.isPr
                        && Math.abs(prMatch.speedDeltaVsBestKmh - 2.0) < 0.05 && prMatch.hrDeltaVsBestBpm == -4,
                "RideInsights repeat-route PR matching ignores distant routes & computes speed/HR delta");

        // Test 16: WeatherProtocol (Open-Meteo Archive vs Forecast URLs, JSON parsing & Wind Vector Math)
        String archUrl = WeatherProtocol.buildOpenMeteoUrl(23.81, 90.41, 1_760_000_000L, 1_765_000_000L);
        String foreUrl = WeatherProtocol.buildOpenMeteoUrl(23.81, 90.41, 1_764_995_000L, 1_765_000_000L);
        check(archUrl.startsWith("https://archive-api.open-meteo.com/v1/archive?"),
                "WeatherProtocol selects Open-Meteo Archive for >48h old rides");
        check(foreUrl.startsWith("https://api.open-meteo.com/v1/forecast?") && foreUrl.contains("past_days=3"),
                "WeatherProtocol selects Open-Meteo Forecast for recent rides");
        double bearNorth = WeatherProtocol.computeBearingDeg(23.80, 90.40, 23.90, 90.40);
        double bearEast = WeatherProtocol.computeBearingDeg(23.80, 90.40, 23.80, 90.50);
        check((bearNorth < 2.0 || bearNorth > 358.0) && Math.abs(bearEast - 90.0) < 2.0,
                "WeatherProtocol compass bearing math (N/E)");

        String omJson = "{\"hourly\":{\"time\":[\"2026-12-03T06:00\",\"2026-12-03T07:00\"],"
                + "\"temperature_2m\":[21.5,24.0],\"relative_humidity_2m\":[68,62],"
                + "\"wind_speed_10m\":[14.0,18.0],\"wind_direction_10m\":[5.0,10.0],\"weather_code\":[0,61]}}";
        long dec3_07utc = 1_796_281_200L; // 2026-12-03T07:00:00Z
        WeatherProtocol.RideWeather wHead = WeatherProtocol.parseOpenMeteoResponse(omJson, dec3_07utc, 0.0);
        WeatherProtocol.RideWeather wTail = WeatherProtocol.parseOpenMeteoResponse(omJson, dec3_07utc, 180.0);
        WeatherProtocol.RideWeather wCross = WeatherProtocol.parseOpenMeteoResponse(omJson, dec3_07utc, 90.0);
        check(wHead != null && Math.abs(wHead.tempC - 24.0) < 0.01 && "Rain".equals(wHead.conditionLabel)
                        && wHead.windRelationLabel.contains("Headwind"),
                "WeatherProtocol Headwind & WMO Rain parsing (" + (wHead != null ? wHead.compactBadge() : "null") + ")");
        check(wTail != null && wTail.windRelationLabel.contains("Tailwind") && wTail.headwindComponentKmh < -10.0,
                "WeatherProtocol Tailwind vector math");
        check(wCross != null && wCross.windRelationLabel.contains("Crosswind"),
                "WeatherProtocol Crosswind vector math");

        // Test 17: .fit Power Tools (Visual Trim, Car-Tail Auto-Detect, Chronological Stitch, GPX 1.1 Export)
        float[] carSpds = new float[100];
        for (int i = 0; i < 100; i++) carSpds[i] = i < 75 ? 7.5f : 18.0f; // 64.8 km/h car tail at idx 75
        int carIdx = FitHrInjector.suggestCarTrimEndIndex(carSpds);
        check(carIdx >= 70 && carIdx <= 76, "Car-drive tail auto-detector (>55 km/h) snapped at idx " + carIdx);
        float[] normalSpds = new float[100];
        java.util.Arrays.fill(normalSpds, 8.0f);
        check(FitHrInjector.suggestCarTrimEndIndex(normalSpds) < 0,
                "Car-drive tail detector ignores normal cycling speeds");

        FitHrInjector.PrivacyCropResult manTrim = FitHrInjector.trimByIndexRange(richMerge.mergedFit, 20, 140);
        FitHrInjector.FitSummary manTrimSum = FitHrInjector.inspect(manTrim.croppedFit, 190, 60);
        check(manTrim.wasModified() && manTrimSum.headerCrcValid && manTrimSum.fileCrcValid
                        && manTrimSum.recordCount == 121 && manTrimSum.sessionDistanceM < richSum.sessionDistanceM,
                "Visual index-range FIT trim rebases distance & updates session totals with valid CRCs");

        byte[] fitPart2 = buildSyntheticXossFit(rideStart + 3600L, false, true, true, false);
        byte[] stitched = FitHrInjector.stitchFits(fitPart2, richMerge.mergedFit); // deliberately reversed order!
        FitHrInjector.FitSummary stitchSum = FitHrInjector.inspect(stitched, 190, 60);
        FitHrInjector.FitSummary part2Sum = FitHrInjector.inspect(fitPart2, 190, 60);
        check(stitchSum.headerCrcValid && stitchSum.fileCrcValid
                        && stitchSum.recordCount == richSum.recordCount + part2Sum.recordCount
                        && stitchSum.firstTimestampUnixSec == richSum.firstTimestampUnixSec
                        && stitchSum.sessionDistanceM > richSum.sessionDistanceM + part2Sum.sessionDistanceM * 0.9,
                "Chronological FIT stitcher orders rides, shifts Part 2 distance & merges session totals");

        String gpxXml = FitGpxExporter.toGpxXml(richMerge.mergedFit, "Morning & Hill Loop");
        check(gpxXml.startsWith("<?xml") && gpxXml.contains("<gpx version=\"1.1\"")
                        && gpxXml.contains("<name>Morning &amp; Hill Loop</name>")
                        && gpxXml.contains("<trkpt lat=") && gpxXml.contains("<ele>")
                        && gpxXml.contains("<time>") && gpxXml.contains("<gpxtpx:hr>"),
                "GPX 1.1 XML exporter emits escaped title, coordinates, elevation, timestamps & HR");

        System.out.println("ALL " + passed + " FIT + INSIGHTS + WEATHER + GPX + XOSS BLE + INTERVALS + PHYSICS TESTS PASSED!");
    }

    private static byte[] buildYmodemPacket(byte header, int seq, byte[] payload) {
        byte[] pkt = new byte[3 + payload.length + 2];
        pkt[0] = header;
        pkt[1] = (byte) (seq & 0xFF);
        pkt[2] = (byte) ((~seq) & 0xFF);
        System.arraycopy(payload, 0, pkt, 3, payload.length);
        int crc = XossProtocol.crc16(payload, 0, payload.length);
        pkt[3 + payload.length] = (byte) ((crc >> 8) & 0xFF);
        pkt[4 + payload.length] = (byte) (crc & 0xFF);
        return pkt;
    }
}
