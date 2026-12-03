package com.yingsheng.hayloufun.hr;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Lossless binary Garmin/ANT+ FIT 1.0/2.0 parser and heart-rate injector.
 *
 * Preserves file_id, device_info, barometric altitude / enhanced_altitude, GPS track,
 * speed, cadence, developer data fields, events, laps, and sessions byte-for-byte while:
 *   - Injecting or updating record (msg 20) field 3 (heart_rate, uint8, 0xFF invalid sentinel)
 *   - Updating or injecting session (msg 18) fields 16/17 (avg_heart_rate, max_heart_rate)
 *   - Updating or injecting lap (msg 19) fields 15/16 (avg_heart_rate, max_heart_rate)
 *   - Recomputing exact 14-byte FIT header data_size, header CRC-16, and trailing file CRC-16.
 *
 * Zero android.* dependencies for standalone JVM verification.
 */
public final class FitHrInjector {

    /** Seconds between Unix epoch (1970-01-01T00:00:00Z) and FIT epoch (1989-12-31T00:00:00Z). */
    public static final long FIT_EPOCH_OFFSET_SEC = 631065600L;

    public static final int MSG_FILE_ID = 0;
    public static final int MSG_SESSION = 18;
    public static final int MSG_LAP = 19;
    public static final int MSG_RECORD = 20;
    public static final int MSG_DEVICE_INFO = 23;

    public static final int BASE_TYPE_UINT8 = 0x02;

    private static final int[] CRC_TABLE = {
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400
    };

    public static int computeCrc16(byte[] data, int offset, int length) {
        int crc = 0;
        for (int i = offset; i < offset + length; i++) {
            int b = data[i] & 0xFF;
            int tmp = CRC_TABLE[crc & 0x0F];
            crc = (crc >>> 4) & 0x0FFF;
            crc = crc ^ tmp ^ CRC_TABLE[b & 0x0F];

            tmp = CRC_TABLE[crc & 0x0F];
            crc = (crc >>> 4) & 0x0FFF;
            crc = crc ^ tmp ^ CRC_TABLE[(b >>> 4) & 0x0F];
        }
        return crc & 0xFFFF;
    }

    public static final int DEFAULT_MAX_HR = 190;
    public static final int DEFAULT_RESTING_HR = 60;

    /**
     * Ride HR Zones (Z1–Z5) and Banister TRIMP training-load summary computed from
     * per-record timestamps and heart rate samples.
     */
    public static final class RideAnalytics {
        public final int maxHrUsed;
        public final int restingHrUsed;
        public final int[] zoneSec;    // length 5: Z1..Z5 seconds
        public final float[] zonePct;  // length 5: Z1..Z5 percentage (0..100)
        public final int totalHrSec;
        public final double trimp;

        public RideAnalytics(int maxHrUsed, int restingHrUsed, int[] zoneSec, float[] zonePct,
                int totalHrSec, double trimp) {
            this.maxHrUsed = maxHrUsed;
            this.restingHrUsed = restingHrUsed;
            this.zoneSec = zoneSec;
            this.zonePct = zonePct;
            this.totalHrSec = totalHrSec;
            this.trimp = trimp;
        }

        public static RideAnalytics empty(int maxHr, int restingHr) {
            return new RideAnalytics(maxHr, restingHr, new int[5], new float[5], 0, 0.0);
        }

        public String loadLabel() {
            if (totalHrSec <= 0) return "No HR";
            if (trimp < 35.0) return "Recovery";
            if (trimp < 75.0) return "Moderate";
            if (trimp < 125.0) return "Solid";
            if (trimp < 190.0) return "Hard";
            return "Peak";
        }
    }

    public static final class FitSummary {
        public int protocolVersion;
        public int profileVersion;
        public int manufacturerId = -1;
        public int productId = -1;
        public long serialNumber = -1;
        public String productName = "";
        public int deviceInfoManufacturer = -1;
        public int deviceInfoProduct = -1;
        public String deviceInfoName = "";
        public int recordCount;
        public int existingHrCount;
        public int altitudeRecordCount;
        public int gpsRecordCount;
        public long firstTimestampUnixSec;
        public long lastTimestampUnixSec;
        public double sessionElapsedSec;
        public double sessionTimerSec;
        public double sessionDistanceM;
        public int sessionAscentM;
        public boolean headerCrcValid;
        public boolean fileCrcValid;

        // Extended ride telemetry extracted from FIT record stream
        public double computedElapsedSec;
        public double computedMovingSec;
        public double avgSpeedKmh;
        public double maxSpeedKmh;
        public float[] elevationSparklineM = new float[0];
        public float minElevationM = Float.NaN;
        public float maxElevationM = Float.NaN;
        public int computedAscentM;
        public int[] nativeHrSparklineBpm = new int[0];
        public int nativeAvgBpm;
        public int nativeMaxBpm;
        public int nativeMinBpm;
        public RideAnalytics nativeAnalytics = RideAnalytics.empty(DEFAULT_MAX_HR, DEFAULT_RESTING_HR);

        public double effectiveElapsedSec() {
            if (sessionElapsedSec > 0.0) return sessionElapsedSec;
            if (computedElapsedSec > 0.0) return computedElapsedSec;
            return Math.max(0.0, lastTimestampUnixSec - firstTimestampUnixSec);
        }

        public double effectiveMovingSec() {
            if (computedMovingSec > 0.0) return computedMovingSec;
            if (sessionTimerSec > 0.0) return sessionTimerSec;
            return effectiveElapsedSec();
        }

        public int effectiveAscentM() {
            return sessionAscentM > 0 ? sessionAscentM : computedAscentM;
        }

        public String describeDevice() {
            StringBuilder sb = new StringBuilder();
            if (productName != null && !productName.isEmpty()) {
                sb.append(productName);
            } else if (deviceInfoName != null && !deviceInfoName.isEmpty()) {
                sb.append(deviceInfoName);
            }
            if (manufacturerId >= 0 || productId >= 0) {
                if (sb.length() > 0) sb.append(" ");
                sb.append("(mfg=").append(manufacturerId).append(", prod=").append(productId).append(")");
            }
            return sb.length() > 0 ? sb.toString() : "Unknown FIT device";
        }
    }

    public static final class MergeResult {
        public final byte[] mergedFit;
        public final FitSummary originalSummary;
        public final HrAligner.AlignmentResult alignment;
        public final int totalRecords;
        public final int matchedRecords;
        public final int avgBpm;
        public final int maxBpm;
        public final int minBpm;
        public final int[] sparklineBpm;
        public final RideAnalytics analytics;

        public MergeResult(
                byte[] mergedFit,
                FitSummary originalSummary,
                HrAligner.AlignmentResult alignment,
                int totalRecords,
                int matchedRecords,
                int avgBpm,
                int maxBpm,
                int minBpm,
                int[] sparklineBpm,
                RideAnalytics analytics) {
            this.mergedFit = mergedFit;
            this.originalSummary = originalSummary;
            this.alignment = alignment;
            this.totalRecords = totalRecords;
            this.matchedRecords = matchedRecords;
            this.avgBpm = avgBpm;
            this.maxBpm = maxBpm;
            this.minBpm = minBpm;
            this.sparklineBpm = sparklineBpm;
            this.analytics = analytics != null ? analytics : RideAnalytics.empty(DEFAULT_MAX_HR, DEFAULT_RESTING_HR);
        }

        public double coveragePct() {
            return totalRecords > 0 ? (matchedRecords * 100.0) / totalRecords : 0.0;
        }
    }

    private static final class FieldDef {
        final int fieldNum;
        final int size;
        final int baseType;
        final int offset;

        FieldDef(int fieldNum, int size, int baseType, int offset) {
            this.fieldNum = fieldNum;
            this.size = size;
            this.baseType = baseType;
            this.offset = offset;
        }
    }

    private static final class LocalDef {
        final int localType;
        final int arch; // 0 = LE, 1 = BE
        final int globalMsgNum;
        final boolean hasDevFields;
        final List<FieldDef> fields;
        final byte[] rawDevDefBytes; // includes numDevFields + 3*numDevFields bytes (empty if !hasDevFields)
        final int stdDataSize;
        final int devDataSize;

        // Rewrite flags set during Pass 2
        boolean appendRecordHr;
        boolean appendSessionAvgHr;
        boolean appendSessionMaxHr;
        boolean appendLapAvgHr;
        boolean appendLapMaxHr;

        LocalDef(
                int localType,
                int arch,
                int globalMsgNum,
                boolean hasDevFields,
                List<FieldDef> fields,
                byte[] rawDevDefBytes,
                int stdDataSize,
                int devDataSize) {
            this.localType = localType;
            this.arch = arch;
            this.globalMsgNum = globalMsgNum;
            this.hasDevFields = hasDevFields;
            this.fields = fields;
            this.rawDevDefBytes = rawDevDefBytes;
            this.stdDataSize = stdDataSize;
            this.devDataSize = devDataSize;
        }

        FieldDef findField(int fieldNum) {
            for (FieldDef f : fields) {
                if (f.fieldNum == fieldNum) return f;
            }
            return null;
        }
    }

    private static final class HeaderInfo {
        final int headerSize;
        final int protocolVersion;
        final int profileVersion;
        final int dataSize;
        final boolean headerCrcValid;
        final boolean fileCrcValid;

        HeaderInfo(int headerSize, int protocolVersion, int profileVersion, int dataSize,
                boolean headerCrcValid, boolean fileCrcValid) {
            this.headerSize = headerSize;
            this.protocolVersion = protocolVersion;
            this.profileVersion = profileVersion;
            this.dataSize = dataSize;
            this.headerCrcValid = headerCrcValid;
            this.fileCrcValid = fileCrcValid;
        }
    }

    private static HeaderInfo parseHeader(byte[] fit) {
        if (fit == null || fit.length < 14) {
            throw new IllegalArgumentException("File too short to be a valid FIT file.");
        }
        int headerSize = fit[0] & 0xFF;
        if (headerSize != 12 && headerSize != 14) {
            throw new IllegalArgumentException("Unsupported FIT header size: " + headerSize);
        }
        if (fit[8] != '.' || fit[9] != 'F' || fit[10] != 'I' || fit[11] != 'T') {
            throw new IllegalArgumentException("Missing .FIT header signature.");
        }
        int protocolVersion = fit[1] & 0xFF;
        int profileVersion = readUInt16LE(fit, 2);
        long dataSizeL = readUInt32LE(fit, 4);
        if (dataSizeL <= 0 || headerSize + dataSizeL + 2 > fit.length) {
            throw new IllegalArgumentException("FIT data size out of bounds: " + dataSizeL + " (len=" + fit.length + ")");
        }
        int dataSize = (int) dataSizeL;

        boolean headerCrcOk = true;
        if (headerSize == 14) {
            int storedHdrCrc = readUInt16LE(fit, 12);
            if (storedHdrCrc != 0) {
                headerCrcOk = (storedHdrCrc == computeCrc16(fit, 0, 12));
            }
        }
        int storedFileCrc = readUInt16LE(fit, headerSize + dataSize);
        int calcFullCrc = computeCrc16(fit, 0, headerSize + dataSize);
        int calcDataCrc = computeCrc16(fit, headerSize, dataSize);
        boolean fileCrcOk = (storedFileCrc == calcFullCrc) || (storedFileCrc == calcDataCrc);

        return new HeaderInfo(headerSize, protocolVersion, profileVersion, dataSize, headerCrcOk, fileCrcOk);
    }

    /**
     * Inspects a FIT file without modifying it, returning device metadata, timestamp bounds,
     * altitude/GPS/elevation profile, moving vs. elapsed time, and native HR analytics.
     */
    public static FitSummary inspect(byte[] fit) {
        return inspect(fit, DEFAULT_MAX_HR, DEFAULT_RESTING_HR);
    }

    public static FitSummary inspect(byte[] fit, int maxHr, int restingHr) {
        HeaderInfo hdr = parseHeader(fit);
        FitSummary sum = new FitSummary();
        sum.protocolVersion = hdr.protocolVersion;
        sum.profileVersion = hdr.profileVersion;
        sum.headerCrcValid = hdr.headerCrcValid;
        sum.fileCrcValid = hdr.fileCrcValid;

        LocalDef[] defs = new LocalDef[16];
        int pos = hdr.headerSize;
        int end = hdr.headerSize + hdr.dataSize;
        long lastFitTs = 0L;

        List<Long> recTs = new ArrayList<>();
        List<Integer> recNativeHr = new ArrayList<>();
        List<Float> recElevM = new ArrayList<>();

        long prevRecUnixSec = 0L;
        double prevDistM = -1.0;
        double movingSec = 0.0;
        double maxSpeedMps = 0.0;
        long nativeHrSum = 0L;
        int nativeHrMin = Integer.MAX_VALUE;
        int nativeHrMax = 0;

        float minAlt = Float.POSITIVE_INFINITY;
        float maxAlt = Float.NEGATIVE_INFINITY;
        float ascentRefAlt = Float.NaN;
        double smoothedAscentM = 0.0;

        while (pos < end) {
            int rh = fit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(fit, pos, rh);
                defs[def.localType] = def;
                pos += defByteLength(def);
            } else {
                int localType;
                long compTs = -1L;
                if ((rh & 0x80) != 0) {
                    localType = (rh >>> 5) & 0x03;
                    compTs = applyCompressedTs(lastFitTs, rh & 0x1F);
                    lastFitTs = compTs;
                } else {
                    localType = rh & 0x0F;
                }
                LocalDef def = defs[localType];
                if (def == null) {
                    throw new IllegalArgumentException("FIT data message references undefined localType " + localType + " at offset " + (pos - 1));
                }
                int payloadLen = def.stdDataSize + def.devDataSize;
                if (pos + payloadLen > end) {
                    throw new IllegalArgumentException("Truncated FIT data message at offset " + pos);
                }

                // Track rolling 32-bit timestamp from field 253 whenever present
                FieldDef tsField = def.findField(253);
                long msgFitTs = compTs;
                if (tsField != null && tsField.size == 4) {
                    long rawTs = readUInt32(fit, pos + tsField.offset, def.arch);
                    if (rawTs != 0xFFFFFFFFL) {
                        lastFitTs = rawTs;
                        msgFitTs = rawTs;
                    }
                }

                if (def.globalMsgNum == MSG_FILE_ID) {
                    int mfg = readUIntField(fit, pos, def, 1, 2);
                    int prod = readUIntField(fit, pos, def, 2, 2);
                    long ser = readUInt32Field(fit, pos, def, 3);
                    String pname = readStringField(fit, pos, def, 8);
                    if (mfg >= 0 && mfg != 0xFFFF) sum.manufacturerId = mfg;
                    if (prod >= 0 && prod != 0xFFFF) sum.productId = prod;
                    if (ser >= 0 && ser != 0xFFFFFFFFL) sum.serialNumber = ser;
                    if (!pname.isEmpty()) sum.productName = pname;
                } else if (def.globalMsgNum == MSG_DEVICE_INFO) {
                    int mfg = readUIntField(fit, pos, def, 2, 2);
                    int prod = readUIntField(fit, pos, def, 4, 2);
                    String dname = readStringField(fit, pos, def, 27);
                    if (sum.deviceInfoManufacturer < 0 && mfg >= 0 && mfg != 0xFFFF) sum.deviceInfoManufacturer = mfg;
                    if (sum.deviceInfoProduct < 0 && prod >= 0 && prod != 0xFFFF) sum.deviceInfoProduct = prod;
                    if (sum.deviceInfoName.isEmpty() && !dname.isEmpty()) sum.deviceInfoName = dname;
                } else if (def.globalMsgNum == MSG_RECORD) {
                    sum.recordCount++;
                    long unixSec = 0L;
                    if (msgFitTs > 0L) {
                        unixSec = msgFitTs + FIT_EPOCH_OFFSET_SEC;
                        if (sum.firstTimestampUnixSec == 0L || unixSec < sum.firstTimestampUnixSec) {
                            sum.firstTimestampUnixSec = unixSec;
                        }
                        if (unixSec > sum.lastTimestampUnixSec) {
                            sum.lastTimestampUnixSec = unixSec;
                        }
                    }
                    recTs.add(unixSec);

                    int hrVal = HrAligner.HR_INVALID;
                    FieldDef fHr = def.findField(3);
                    if (fHr != null && fHr.size == 1) {
                        int hr = fit[pos + fHr.offset] & 0xFF;
                        if (hr != 0xFF && hr > 0) {
                            sum.existingHrCount++;
                            hrVal = hr;
                            nativeHrSum += hr;
                            if (hr < nativeHrMin) nativeHrMin = hr;
                            if (hr > nativeHrMax) nativeHrMax = hr;
                        }
                    }
                    recNativeHr.add(hrVal);

                    FieldDef fLat = def.findField(0);
                    if (fLat != null && fLat.size == 4) {
                        int lat = (int) readUInt32(fit, pos + fLat.offset, def.arch);
                        if (lat != 0x7FFFFFFF) sum.gpsRecordCount++;
                    }

                    // Decode altitude (prefer enhanced_altitude field 78 over altitude field 2)
                    float altM = Float.NaN;
                    FieldDef fEnhAlt = def.findField(78);
                    if (fEnhAlt != null && fEnhAlt.size == 4) {
                        long rawEnh = readUInt32(fit, pos + fEnhAlt.offset, def.arch);
                        if (rawEnh != 0xFFFFFFFFL) {
                            altM = (rawEnh / 5.0f) - 500.0f;
                        }
                    }
                    if (Float.isNaN(altM)) {
                        FieldDef fAlt = def.findField(2);
                        if (fAlt != null && fAlt.size == 2) {
                            int rawAlt = readUInt16(fit, pos + fAlt.offset, def.arch);
                            if (rawAlt != 0xFFFF) {
                                altM = (rawAlt / 5.0f) - 500.0f;
                            }
                        }
                    }
                    if (!Float.isNaN(altM) && altM > -450.0f && altM < 9000.0f) {
                        sum.altitudeRecordCount++;
                        recElevM.add(altM);
                        if (altM < minAlt) minAlt = altM;
                        if (altM > maxAlt) maxAlt = altM;
                        if (Float.isNaN(ascentRefAlt)) {
                            ascentRefAlt = altM;
                        } else if (altM - ascentRefAlt >= 1.5f) {
                            smoothedAscentM += (altM - ascentRefAlt);
                            ascentRefAlt = altM;
                        } else if (ascentRefAlt - altM >= 1.5f) {
                            ascentRefAlt = altM;
                        }
                    } else {
                        recElevM.add(Float.NaN);
                    }

                    // Decode speed (enhanced_speed field 73 or speed field 6) & distance (field 5) for moving time
                    double speedMps = -1.0;
                    FieldDef fEnhSpd = def.findField(73);
                    if (fEnhSpd != null && fEnhSpd.size == 4) {
                        long rawSpd = readUInt32(fit, pos + fEnhSpd.offset, def.arch);
                        if (rawSpd != 0xFFFFFFFFL) speedMps = rawSpd / 1000.0;
                    }
                    if (speedMps < 0.0) {
                        FieldDef fSpd = def.findField(6);
                        if (fSpd != null && fSpd.size == 2) {
                            int rawSpd = readUInt16(fit, pos + fSpd.offset, def.arch);
                            if (rawSpd != 0xFFFF) speedMps = rawSpd / 1000.0;
                        }
                    }
                    if (speedMps > maxSpeedMps && speedMps < 45.0) {
                        maxSpeedMps = speedMps;
                    }

                    double curDistM = -1.0;
                    FieldDef fDist = def.findField(5);
                    if (fDist != null && fDist.size == 4) {
                        long rawDist = readUInt32(fit, pos + fDist.offset, def.arch);
                        if (rawDist != 0xFFFFFFFFL) curDistM = rawDist / 100.0;
                    }

                    if (unixSec > 0L && prevRecUnixSec > 0L) {
                        long dt = unixSec - prevRecUnixSec;
                        if (dt > 0L && dt <= 30L) {
                            boolean isMoving;
                            if (speedMps >= 0.0) {
                                isMoving = speedMps >= 0.85;
                            } else if (curDistM >= 0.0 && prevDistM >= 0.0) {
                                isMoving = ((curDistM - prevDistM) / dt) >= 0.85;
                            } else {
                                isMoving = dt <= 5L;
                            }
                            if (isMoving) {
                                movingSec += dt;
                            }
                        }
                    }
                    if (unixSec > 0L) prevRecUnixSec = unixSec;
                    if (curDistM >= 0.0) prevDistM = curDistM;
                } else if (def.globalMsgNum == MSG_SESSION) {
                    long el = readUInt32Field(fit, pos, def, 7);
                    long tm = readUInt32Field(fit, pos, def, 8);
                    long dist = readUInt32Field(fit, pos, def, 9);
                    int asc = readUIntField(fit, pos, def, 22, 2);
                    if (el > 0 && el != 0xFFFFFFFFL) sum.sessionElapsedSec = el / 1000.0;
                    if (tm > 0 && tm != 0xFFFFFFFFL) sum.sessionTimerSec = tm / 1000.0;
                    if (dist > 0 && dist != 0xFFFFFFFFL) sum.sessionDistanceM = dist / 100.0;
                    if (asc >= 0 && asc != 0xFFFF) sum.sessionAscentM = asc;
                }

                pos += payloadLen;
            }
        }

        sum.computedElapsedSec = (sum.firstTimestampUnixSec > 0L && sum.lastTimestampUnixSec >= sum.firstTimestampUnixSec)
                ? (sum.lastTimestampUnixSec - sum.firstTimestampUnixSec)
                : 0.0;
        sum.computedMovingSec = movingSec;
        double effDist = sum.sessionDistanceM > 0.0 ? sum.sessionDistanceM : Math.max(0.0, prevDistM);
        if (sum.sessionDistanceM <= 0.0 && effDist > 0.0) {
            sum.sessionDistanceM = effDist;
        }
        double effMov = sum.effectiveMovingSec();
        if (effDist > 0.0 && effMov > 0.0) {
            sum.avgSpeedKmh = (effDist / effMov) * 3.6;
        }
        sum.maxSpeedKmh = maxSpeedMps * 3.6;

        if (sum.altitudeRecordCount > 0) {
            sum.minElevationM = minAlt;
            sum.maxElevationM = maxAlt;
            sum.computedAscentM = (int) Math.round(smoothedAscentM);
            sum.elevationSparklineM = buildElevationSparkline(recElevM, 120);
        }
        if (sum.existingHrCount > 0) {
            sum.nativeAvgBpm = (int) Math.round((double) nativeHrSum / sum.existingHrCount);
            sum.nativeMaxBpm = nativeHrMax;
            sum.nativeMinBpm = nativeHrMin == Integer.MAX_VALUE ? 0 : nativeHrMin;
            sum.nativeHrSparklineBpm = buildSparkline(recNativeHr, 120);
            sum.nativeAnalytics = computeRideAnalytics(recTs, recNativeHr, maxHr, restingHr);
        } else {
            sum.nativeAnalytics = RideAnalytics.empty(maxHr, restingHr);
        }
        return sum;
    }

    /**
     * Losslessly injects Watch 4S heart rate into the XOSS binary FIT file while preserving
     * file_id, device_info, barometric elevation, GPS, developer fields, and valid FIT CRCs.
     */
    public static MergeResult injectHeartRate(
            byte[] rawFit,
            HrAligner.HrSession hrSession,
            long manualOffsetSec) {
        return injectHeartRate(rawFit, hrSession, manualOffsetSec, DEFAULT_MAX_HR, DEFAULT_RESTING_HR);
    }

    public static MergeResult injectHeartRate(
            byte[] rawFit,
            HrAligner.HrSession hrSession,
            long manualOffsetSec,
            int maxHr,
            int restingHr) {
        FitSummary summary = inspect(rawFit, maxHr, restingHr);
        HrAligner.AlignmentResult alignment = HrAligner.align(
                hrSession, summary.firstTimestampUnixSec, summary.lastTimestampUnixSec, manualOffsetSec);

        // Pass 1: compute matched BPM per record + session/lap summary HR stats
        HeaderInfo hdr = parseHeader(rawFit);
        LocalDef[] defs = new LocalDef[16];
        int pos = hdr.headerSize;
        int end = hdr.headerSize + hdr.dataSize;
        long lastFitTs = 0L;

        List<Long> recUnixSecList = new ArrayList<>(Math.max(16, summary.recordCount));
        List<Integer> recBpmList = new ArrayList<>(Math.max(16, summary.recordCount));

        long hrSum = 0L;
        int matched = 0;
        int maxBpm = 0;
        int minBpm = Integer.MAX_VALUE;

        while (pos < end) {
            int rh = rawFit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(rawFit, pos, rh);
                defs[def.localType] = def;
                pos += defByteLength(def);
            } else {
                int localType;
                long compTs = -1L;
                if ((rh & 0x80) != 0) {
                    localType = (rh >>> 5) & 0x03;
                    compTs = applyCompressedTs(lastFitTs, rh & 0x1F);
                    lastFitTs = compTs;
                } else {
                    localType = rh & 0x0F;
                }
                LocalDef def = defs[localType];
                FieldDef tsField = def.findField(253);
                long msgFitTs = compTs;
                if (tsField != null && tsField.size == 4) {
                    long rawTs = readUInt32(rawFit, pos + tsField.offset, def.arch);
                    if (rawTs != 0xFFFFFFFFL) {
                        lastFitTs = rawTs;
                        msgFitTs = rawTs;
                    }
                }
                if (def.globalMsgNum == MSG_RECORD) {
                    long unixSec = msgFitTs > 0L ? (msgFitTs + FIT_EPOCH_OFFSET_SEC) : 0L;
                    int bpm = unixSec > 0L ? alignment.lookupBpm(unixSec) : HrAligner.HR_INVALID;
                    recUnixSecList.add(unixSec);
                    recBpmList.add(bpm);
                    if (bpm != HrAligner.HR_INVALID) {
                        matched++;
                        hrSum += bpm;
                        if (bpm > maxBpm) maxBpm = bpm;
                        if (bpm < minBpm) minBpm = bpm;
                    }
                }
                pos += def.stdDataSize + def.devDataSize;
            }
        }

        int avgBpm = matched > 0 ? (int) Math.round((double) hrSum / matched) : HrAligner.HR_INVALID;
        int sessionMaxBpm = matched > 0 ? maxBpm : HrAligner.HR_INVALID;
        int displayAvg = matched > 0 ? avgBpm : 0;
        int displayMax = matched > 0 ? maxBpm : 0;
        int displayMin = matched > 0 ? minBpm : 0;

        // Build compact 120-point sparkline for UI preview
        int[] sparkline = buildSparkline(recBpmList, 120);

        // Pass 2: stream-rewrite binary FIT preserving all non-HR bytes verbatim
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(rawFit.length + recBpmList.size() + 64);
        Arrays.fill(defs, null);
        pos = hdr.headerSize;
        lastFitTs = 0L;
        int recIdx = 0;

        while (pos < end) {
            int rh = rawFit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(rawFit, pos, rh);
                pos += defByteLength(def);
                defs[def.localType] = def;

                List<FieldDef> outFields = new ArrayList<>(def.fields);
                if (def.globalMsgNum == MSG_RECORD) {
                    if (def.findField(3) == null) {
                        def.appendRecordHr = true;
                        outFields.add(new FieldDef(3, 1, BASE_TYPE_UINT8, def.stdDataSize));
                    }
                } else if (def.globalMsgNum == MSG_SESSION && matched > 0) {
                    int nextOff = def.stdDataSize;
                    if (def.findField(16) == null) {
                        def.appendSessionAvgHr = true;
                        outFields.add(new FieldDef(16, 1, BASE_TYPE_UINT8, nextOff));
                        nextOff += 1;
                    }
                    if (def.findField(17) == null) {
                        def.appendSessionMaxHr = true;
                        outFields.add(new FieldDef(17, 1, BASE_TYPE_UINT8, nextOff));
                    }
                } else if (def.globalMsgNum == MSG_LAP && matched > 0) {
                    int nextOff = def.stdDataSize;
                    if (def.findField(15) == null) {
                        def.appendLapAvgHr = true;
                        outFields.add(new FieldDef(15, 1, BASE_TYPE_UINT8, nextOff));
                        nextOff += 1;
                    }
                    if (def.findField(16) == null) {
                        def.appendLapMaxHr = true;
                        outFields.add(new FieldDef(16, 1, BASE_TYPE_UINT8, nextOff));
                    }
                }

                // Emit definition message (keeping exact arch, globalMsgNum, and developer fields)
                bodyOut.write(rh);
                bodyOut.write(0); // reserved
                bodyOut.write(def.arch);
                if (def.arch == 0) {
                    bodyOut.write(def.globalMsgNum & 0xFF);
                    bodyOut.write((def.globalMsgNum >>> 8) & 0xFF);
                } else {
                    bodyOut.write((def.globalMsgNum >>> 8) & 0xFF);
                    bodyOut.write(def.globalMsgNum & 0xFF);
                }
                bodyOut.write(outFields.size() & 0xFF);
                for (FieldDef f : outFields) {
                    bodyOut.write(f.fieldNum & 0xFF);
                    bodyOut.write(f.size & 0xFF);
                    bodyOut.write(f.baseType & 0xFF);
                }
                if (def.hasDevFields && def.rawDevDefBytes.length > 0) {
                    bodyOut.write(def.rawDevDefBytes, 0, def.rawDevDefBytes.length);
                }
            } else {
                int localType;
                long compTs = -1L;
                if ((rh & 0x80) != 0) {
                    localType = (rh >>> 5) & 0x03;
                    compTs = applyCompressedTs(lastFitTs, rh & 0x1F);
                    lastFitTs = compTs;
                } else {
                    localType = rh & 0x0F;
                }
                LocalDef def = defs[localType];
                byte[] stdBytes = Arrays.copyOfRange(rawFit, pos, pos + def.stdDataSize);
                byte[] devBytes = def.devDataSize > 0
                        ? Arrays.copyOfRange(rawFit, pos + def.stdDataSize, pos + def.stdDataSize + def.devDataSize)
                        : new byte[0];

                FieldDef tsField = def.findField(253);
                long msgFitTs = compTs;
                if (tsField != null && tsField.size == 4) {
                    long rawTs = readUInt32(stdBytes, tsField.offset, def.arch);
                    if (rawTs != 0xFFFFFFFFL) {
                        lastFitTs = rawTs;
                        msgFitTs = rawTs;
                    }
                }

                bodyOut.write(rh);

                if (def.globalMsgNum == MSG_RECORD) {
                    int bpm = (recIdx < recBpmList.size()) ? recBpmList.get(recIdx++) : HrAligner.HR_INVALID;
                    FieldDef fHr = def.findField(3);
                    if (fHr != null && fHr.size == 1) {
                        stdBytes[fHr.offset] = (byte) (bpm & 0xFF);
                        bodyOut.write(stdBytes, 0, stdBytes.length);
                    } else {
                        bodyOut.write(stdBytes, 0, stdBytes.length);
                        if (def.appendRecordHr) {
                            bodyOut.write(bpm & 0xFF);
                        }
                    }
                } else if (def.globalMsgNum == MSG_SESSION && matched > 0) {
                    FieldDef fAvg = def.findField(16);
                    FieldDef fMax = def.findField(17);
                    if (fAvg != null && fAvg.size == 1) stdBytes[fAvg.offset] = (byte) (avgBpm & 0xFF);
                    if (fMax != null && fMax.size == 1) stdBytes[fMax.offset] = (byte) (sessionMaxBpm & 0xFF);
                    bodyOut.write(stdBytes, 0, stdBytes.length);
                    if (def.appendSessionAvgHr) bodyOut.write(avgBpm & 0xFF);
                    if (def.appendSessionMaxHr) bodyOut.write(sessionMaxBpm & 0xFF);
                } else if (def.globalMsgNum == MSG_LAP && matched > 0) {
                    int[] lapStats = computeLapHrStats(rawFit, pos, def, msgFitTs, recUnixSecList, recBpmList, avgBpm, sessionMaxBpm);
                    int lapAvg = lapStats[0];
                    int lapMax = lapStats[1];
                    FieldDef fAvg = def.findField(15);
                    FieldDef fMax = def.findField(16);
                    if (fAvg != null && fAvg.size == 1) stdBytes[fAvg.offset] = (byte) (lapAvg & 0xFF);
                    if (fMax != null && fMax.size == 1) stdBytes[fMax.offset] = (byte) (lapMax & 0xFF);
                    bodyOut.write(stdBytes, 0, stdBytes.length);
                    if (def.appendLapAvgHr) bodyOut.write(lapAvg & 0xFF);
                    if (def.appendLapMaxHr) bodyOut.write(lapMax & 0xFF);
                } else {
                    bodyOut.write(stdBytes, 0, stdBytes.length);
                }

                if (devBytes.length > 0) {
                    bodyOut.write(devBytes, 0, devBytes.length);
                }

                pos += def.stdDataSize + def.devDataSize;
            }
        }

        byte[] newBody = bodyOut.toByteArray();
        byte[] out = new byte[14 + newBody.length + 2];

        // 14-byte FIT header
        out[0] = 14;
        out[1] = (byte) hdr.protocolVersion;
        writeUInt16LE(out, 2, hdr.profileVersion);
        writeUInt32LE(out, 4, newBody.length);
        out[8] = '.';
        out[9] = 'F';
        out[10] = 'I';
        out[11] = 'T';
        int hdrCrc = computeCrc16(out, 0, 12);
        writeUInt16LE(out, 12, hdrCrc);

        System.arraycopy(newBody, 0, out, 14, newBody.length);
        int fileCrc = computeCrc16(out, 0, 14 + newBody.length);
        writeUInt16LE(out, 14 + newBody.length, fileCrc);

        RideAnalytics analytics = computeRideAnalytics(recUnixSecList, recBpmList, maxHr, restingHr);
        return new MergeResult(
                out, summary, alignment,
                recBpmList.size(), matched, displayAvg, displayMax, displayMin, sparkline, analytics);
    }

    /**
     * Computes 5-zone HR time distribution (Z1 <60%, Z2 60-70%, Z3 70-80%, Z4 80-90%, Z5 >=90% of Max HR)
     * and Banister TRIMP load score while capping stop gaps at 15s so red-light pauses don't inflate zones.
     */
    public static RideAnalytics computeRideAnalytics(
            List<Long> recUnixSec, List<Integer> recBpm, int maxHr, int restingHr) {
        int safeMax = Math.max(130, Math.min(225, maxHr));
        int safeRest = Math.max(35, Math.min(safeMax - 30, restingHr));
        int n = Math.min(recUnixSec == null ? 0 : recUnixSec.size(), recBpm == null ? 0 : recBpm.size());
        if (n == 0) {
            return RideAnalytics.empty(safeMax, safeRest);
        }
        int[] zSec = new int[5];
        int totalSec = 0;
        double trimp = 0.0;
        double hrReserveSpan = safeMax - safeRest;

        for (int i = 0; i < n; i++) {
            int bpm = recBpm.get(i);
            if (bpm == HrAligner.HR_INVALID || bpm < 25 || bpm > 240) {
                continue;
            }
            int dtSec = 1;
            if (i > 0) {
                long t0 = recUnixSec.get(i - 1);
                long t1 = recUnixSec.get(i);
                if (t0 > 0L && t1 > t0) {
                    dtSec = (int) Math.min(15L, t1 - t0);
                }
            }
            double pctMax = (bpm * 100.0) / safeMax;
            int z;
            if (pctMax < 60.0) z = 0;
            else if (pctMax < 70.0) z = 1;
            else if (pctMax < 80.0) z = 2;
            else if (pctMax < 90.0) z = 3;
            else z = 4;

            zSec[z] += dtSec;
            totalSec += dtSec;

            double hrr = (bpm - safeRest) / hrReserveSpan;
            if (hrr < 0.0) hrr = 0.0;
            else if (hrr > 1.15) hrr = 1.15;
            trimp += (dtSec / 60.0) * hrr * 0.64 * Math.exp(1.92 * hrr);
        }

        float[] zPct = new float[5];
        if (totalSec > 0) {
            for (int i = 0; i < 5; i++) {
                zPct[i] = (zSec[i] * 100.0f) / totalSec;
            }
        }
        return new RideAnalytics(safeMax, safeRest, zSec, zPct, totalSec, trimp);
    }

    private static float[] buildElevationSparkline(List<Float> recElevM, int maxBuckets) {
        int n = recElevM.size();
        if (n == 0) return new float[0];
        int buckets = Math.min(maxBuckets, n);
        float[] out = new float[buckets];
        for (int b = 0; b < buckets; b++) {
            int i0 = (int) ((long) b * n / buckets);
            int i1 = Math.max(i0 + 1, (int) ((long) (b + 1) * n / buckets));
            double sum = 0.0;
            int cnt = 0;
            for (int i = i0; i < i1 && i < n; i++) {
                float v = recElevM.get(i);
                if (!Float.isNaN(v)) {
                    sum += v;
                    cnt++;
                }
            }
            out[b] = cnt > 0 ? (float) (sum / cnt) : Float.NaN;
        }
        return out;
    }

    private static int[] computeLapHrStats(
            byte[] rawFit, int payloadPos, LocalDef def, long lapEndFitTs,
            List<Long> recUnixSec, List<Integer> recBpm, int fallbackAvg, int fallbackMax) {
        long lapStartFitTs = readUInt32Field(rawFit, payloadPos, def, 2);
        if (lapStartFitTs <= 0L || lapStartFitTs == 0xFFFFFFFFL || lapEndFitTs <= 0L) {
            return new int[]{fallbackAvg, fallbackMax};
        }
        long s0 = lapStartFitTs + FIT_EPOCH_OFFSET_SEC;
        long s1 = lapEndFitTs + FIT_EPOCH_OFFSET_SEC;
        long sum = 0L;
        int cnt = 0;
        int max = 0;
        for (int i = 0; i < recUnixSec.size(); i++) {
            long t = recUnixSec.get(i);
            int bpm = recBpm.get(i);
            if (t >= s0 && t <= s1 && bpm != HrAligner.HR_INVALID) {
                sum += bpm;
                cnt++;
                if (bpm > max) max = bpm;
            }
        }
        if (cnt == 0) return new int[]{HrAligner.HR_INVALID, HrAligner.HR_INVALID};
        return new int[]{(int) Math.round((double) sum / cnt), max};
    }

    private static int[] buildSparkline(List<Integer> recBpm, int maxBuckets) {
        int n = recBpm.size();
        if (n == 0) return new int[0];
        int buckets = Math.min(maxBuckets, n);
        int[] out = new int[buckets];
        for (int b = 0; b < buckets; b++) {
            int i0 = (int) ((long) b * n / buckets);
            int i1 = Math.max(i0 + 1, (int) ((long) (b + 1) * n / buckets));
            long sum = 0;
            int cnt = 0;
            for (int i = i0; i < i1 && i < n; i++) {
                int v = recBpm.get(i);
                if (v != HrAligner.HR_INVALID) {
                    sum += v;
                    cnt++;
                }
            }
            out[b] = cnt > 0 ? (int) Math.round((double) sum / cnt) : 0;
        }
        return out;
    }

    private static LocalDef readDefinition(byte[] fit, int pos, int rh) {
        int localType = rh & 0x0F;
        boolean hasDev = (rh & 0x20) != 0;
        int arch = fit[pos + 1] & 0xFF;
        int globalMsgNum = readUInt16(fit, pos + 2, arch);
        int numFields = fit[pos + 4] & 0xFF;

        int p = pos + 5;
        List<FieldDef> fields = new ArrayList<>(numFields);
        int stdSize = 0;
        for (int i = 0; i < numFields; i++) {
            int fnum = fit[p] & 0xFF;
            int fsz = fit[p + 1] & 0xFF;
            int ftype = fit[p + 2] & 0xFF;
            fields.add(new FieldDef(fnum, fsz, ftype, stdSize));
            stdSize += fsz;
            p += 3;
        }

        int devSize = 0;
        byte[] rawDev = new byte[0];
        if (hasDev) {
            int numDev = fit[p] & 0xFF;
            int devDefLen = 1 + numDev * 3;
            rawDev = Arrays.copyOfRange(fit, p, p + devDefLen);
            for (int i = 0; i < numDev; i++) {
                devSize += fit[p + 1 + i * 3 + 1] & 0xFF;
            }
        }
        return new LocalDef(localType, arch, globalMsgNum, hasDev, fields, rawDev, stdSize, devSize);
    }

    private static int defByteLength(LocalDef def) {
        return 5 + def.fields.size() * 3 + def.rawDevDefBytes.length;
    }

    private static long applyCompressedTs(long lastTs, int offset5) {
        long base = lastTs & ~0x1FL;
        if (offset5 >= (int) (lastTs & 0x1FL)) {
            return base + offset5;
        }
        return base + offset5 + 0x20L;
    }

    private static int readUIntField(byte[] data, int basePos, LocalDef def, int fieldNum, int expectedSize) {
        FieldDef f = def.findField(fieldNum);
        if (f == null || f.size != expectedSize) return -1;
        if (expectedSize == 1) return data[basePos + f.offset] & 0xFF;
        if (expectedSize == 2) return readUInt16(data, basePos + f.offset, def.arch);
        return -1;
    }

    private static long readUInt32Field(byte[] data, int basePos, LocalDef def, int fieldNum) {
        FieldDef f = def.findField(fieldNum);
        if (f == null || f.size != 4) return -1L;
        return readUInt32(data, basePos + f.offset, def.arch);
    }

    private static String readStringField(byte[] data, int basePos, LocalDef def, int fieldNum) {
        FieldDef f = def.findField(fieldNum);
        if (f == null || f.size <= 0) return "";
        int len = 0;
        while (len < f.size && data[basePos + f.offset + len] != 0) len++;
        if (len == 0) return "";
        return new String(data, basePos + f.offset, len, StandardCharsets.UTF_8).trim();
    }

    private static int readUInt16LE(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int readUInt16(byte[] b, int off, int arch) {
        if (arch == 0) return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long readUInt32LE(byte[] b, int off) {
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static long readUInt32(byte[] b, int off, int arch) {
        if (arch == 0) return readUInt32LE(b, off);
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }

    private static void writeUInt16LE(byte[] b, int off, int val) {
        b[off] = (byte) (val & 0xFF);
        b[off + 1] = (byte) ((val >>> 8) & 0xFF);
    }

    private static void writeUInt32LE(byte[] b, int off, int val) {
        b[off] = (byte) (val & 0xFF);
        b[off + 1] = (byte) ((val >>> 8) & 0xFF);
        b[off + 2] = (byte) ((val >>> 16) & 0xFF);
        b[off + 3] = (byte) ((val >>> 24) & 0xFF);
    }
}
