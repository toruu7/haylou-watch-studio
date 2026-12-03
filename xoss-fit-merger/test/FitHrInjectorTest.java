import com.yingsheng.hayloufun.hr.FitHrInjector;
import com.yingsheng.hayloufun.hr.FluidPhysics;
import com.yingsheng.hayloufun.hr.HrAligner;
import com.yingsheng.hayloufun.hr.IntervalsProtocol;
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

        System.out.println("ALL " + passed + " FIT + HR ALIGNER + INTERVALS.ICU + XOSS + FLUID PHYSICS TESTS PASSED!");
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
