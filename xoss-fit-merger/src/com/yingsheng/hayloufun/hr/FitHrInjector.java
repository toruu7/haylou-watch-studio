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
        public float[] speedSparklineKmh = new float[0];
        public float[] distSparklineKm = new float[0];
        public int[] elapsedSparklineSec = new int[0];
        public float minElevationM = Float.NaN;
        public float maxElevationM = Float.NaN;
        public int computedAscentM;
        public int[] nativeHrSparklineBpm = new int[0];
        public int nativeAvgBpm;
        public int nativeMaxBpm;
        public int nativeMinBpm;
        public RideAnalytics nativeAnalytics = RideAnalytics.empty(DEFAULT_MAX_HR, DEFAULT_RESTING_HR);

        // Downsampled GPS route trace (up to 240 valid points) for offline vector route map
        public float[] routeLatDeg = new float[0];
        public float[] routeLonDeg = new float[0];
        public float[] routeSpeedKmh = new float[0];
        public int[] routeNativeHr = new int[0];
        public double startLatDeg = Double.NaN;
        public double startLonDeg = Double.NaN;
        public double midLatDeg = Double.NaN;
        public double midLonDeg = Double.NaN;
        public double endLatDeg = Double.NaN;
        public double endLonDeg = Double.NaN;
        public double rideBearingDeg = Double.NaN;

        // Per-record telemetry series for Best Efforts, Auto Climbs, Decoupling & Visual Trim
        public long[] seriesTimeSec = new long[0];
        public double[] seriesDistM = new double[0];
        public float[] seriesElevM = new float[0];
        public float[] seriesSpeedMps = new float[0];
        public int[] seriesNativeHr = new int[0];
        public RideInsights.InsightsReport nativeInsights;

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
        public final int[] routeMergedHr;
        public final RideAnalytics analytics;
        public final RideInsights.InsightsReport insights;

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
            this(mergedFit, originalSummary, alignment, totalRecords, matchedRecords,
                    avgBpm, maxBpm, minBpm, sparklineBpm, new int[0], analytics, null);
        }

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
                int[] routeMergedHr,
                RideAnalytics analytics,
                RideInsights.InsightsReport insights) {
            this.mergedFit = mergedFit;
            this.originalSummary = originalSummary;
            this.alignment = alignment;
            this.totalRecords = totalRecords;
            this.matchedRecords = matchedRecords;
            this.avgBpm = avgBpm;
            this.maxBpm = maxBpm;
            this.minBpm = minBpm;
            this.sparklineBpm = sparklineBpm;
            this.routeMergedHr = routeMergedHr != null ? routeMergedHr : new int[0];
            this.analytics = analytics != null ? analytics : RideAnalytics.empty(DEFAULT_MAX_HR, DEFAULT_RESTING_HR);
            this.insights = insights;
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
        List<Float> recSpeedKmh = new ArrayList<>();
        List<Float> recDistKm = new ArrayList<>();
        List<Float> gpsLatDeg = new ArrayList<>();
        List<Float> gpsLonDeg = new ArrayList<>();
        List<Float> gpsSpeedKmh = new ArrayList<>();
        List<Integer> gpsNativeHr = new ArrayList<>();

        long prevRecUnixSec = 0L;
        double prevDistM = -1.0;
        double haversineAccumM = 0.0;
        double prevGpsLat = Double.NaN;
        double prevGpsLon = Double.NaN;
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
                    FieldDef fLon = def.findField(1);
                    float curLatDeg = Float.NaN;
                    float curLonDeg = Float.NaN;
                    if (fLat != null && fLat.size == 4) {
                        int lat = (int) readUInt32(fit, pos + fLat.offset, def.arch);
                        if (lat != 0x7FFFFFFF) {
                            sum.gpsRecordCount++;
                            if (fLon != null && fLon.size == 4) {
                                int lon = (int) readUInt32(fit, pos + fLon.offset, def.arch);
                                if (lon != 0x7FFFFFFF) {
                                    double dLat = lat * SEMICIRCLE_TO_DEG;
                                    double dLon = lon * SEMICIRCLE_TO_DEG;
                                    if (Math.abs(dLat) <= 90.0 && Math.abs(dLon) <= 180.0
                                            && (Math.abs(dLat) > 0.0001 || Math.abs(dLon) > 0.0001)) {
                                        curLatDeg = (float) dLat;
                                        curLonDeg = (float) dLon;
                                        if (Double.isNaN(sum.startLatDeg)) {
                                            sum.startLatDeg = dLat;
                                            sum.startLonDeg = dLon;
                                        }
                                    }
                                }
                            }
                        }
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
                    if (!Float.isNaN(curLatDeg) && !Float.isNaN(curLonDeg)) {
                        if (!Double.isNaN(prevGpsLat) && !Double.isNaN(prevGpsLon)) {
                            double stepM = haversineMeters(prevGpsLat, prevGpsLon, curLatDeg, curLonDeg);
                            if (stepM > 0.0 && stepM < 500.0) {
                                haversineAccumM += stepM;
                            }
                        }
                        prevGpsLat = curLatDeg;
                        prevGpsLon = curLonDeg;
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
                    double effectiveDistM = prevDistM >= 0.0 ? prevDistM : (haversineAccumM > 0.0 ? haversineAccumM : -1.0);
                    float spdKmhF = (speedMps >= 0.0 && speedMps < 45.0) ? (float) (speedMps * 3.6) : Float.NaN;
                    recSpeedKmh.add(spdKmhF);
                    recDistKm.add(effectiveDistM >= 0.0 ? (float) (effectiveDistM / 1000.0) : Float.NaN);
                    if (!Float.isNaN(curLatDeg) && !Float.isNaN(curLonDeg)) {
                        gpsLatDeg.add(curLatDeg);
                        gpsLonDeg.add(curLonDeg);
                        gpsSpeedKmh.add(Float.isNaN(spdKmhF) ? 0f : spdKmhF);
                        gpsNativeHr.add(hrVal == HrAligner.HR_INVALID ? 0 : hrVal);
                    }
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
            sum.elevationSparklineM = buildFloatSparkline(recElevM, 120);
        }
        sum.speedSparklineKmh = buildFloatSparkline(recSpeedKmh, 120);
        sum.distSparklineKm = buildFloatSparkline(recDistKm, 120);
        sum.elapsedSparklineSec = buildElapsedSparkline(recTs, sum.firstTimestampUnixSec, 120);
        if (gpsLatDeg.size() >= 2) {
            downsampleRoute(gpsLatDeg, gpsLonDeg, gpsSpeedKmh, gpsNativeHr, 240, sum);
            int gn = gpsLatDeg.size();
            sum.midLatDeg = gpsLatDeg.get(gn / 2);
            sum.midLonDeg = gpsLonDeg.get(gn / 2);
            sum.endLatDeg = gpsLatDeg.get(gn - 1);
            sum.endLonDeg = gpsLonDeg.get(gn - 1);
            // Outbound bearing from start -> midpoint (or start -> end if linear) for wind vector
            double distMid = haversineMeters(sum.startLatDeg, sum.startLonDeg, sum.midLatDeg, sum.midLonDeg);
            double distEnd = haversineMeters(sum.startLatDeg, sum.startLonDeg, sum.endLatDeg, sum.endLonDeg);
            if (distEnd >= 300.0 && distEnd >= distMid * 0.8) {
                sum.rideBearingDeg = WeatherProtocol.computeBearingDeg(
                        sum.startLatDeg, sum.startLonDeg, sum.endLatDeg, sum.endLonDeg);
            } else if (distMid >= 150.0) {
                sum.rideBearingDeg = WeatherProtocol.computeBearingDeg(
                        sum.startLatDeg, sum.startLonDeg, sum.midLatDeg, sum.midLonDeg);
            }
        }

        // Populate full-resolution telemetry series for RideInsights & Trim slider
        int rn = recTs.size();
        sum.seriesTimeSec = new long[rn];
        sum.seriesDistM = new double[rn];
        sum.seriesElevM = new float[rn];
        sum.seriesSpeedMps = new float[rn];
        sum.seriesNativeHr = new int[rn];
        double runningDist = 0.0;
        for (int i = 0; i < rn; i++) {
            sum.seriesTimeSec[i] = recTs.get(i);
            float dKm = recDistKm.get(i);
            if (!Float.isNaN(dKm)) {
                runningDist = dKm * 1000.0;
            }
            sum.seriesDistM[i] = runningDist;
            sum.seriesElevM[i] = recElevM.get(i);
            float sKmh = recSpeedKmh.get(i);
            sum.seriesSpeedMps[i] = Float.isNaN(sKmh) ? Float.NaN : (sKmh / 3.6f);
            sum.seriesNativeHr[i] = recNativeHr.get(i);
        }
        sum.nativeInsights = RideInsights.analyze(
                sum.seriesTimeSec, sum.seriesDistM, sum.seriesElevM, sum.seriesSpeedMps, sum.seriesNativeHr);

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
        List<Integer> gpsMergedHr = new ArrayList<>(Math.max(16, summary.gpsRecordCount));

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
                    // Track GPS-aligned merged HR for the offline HR-colored route map
                    FieldDef fLat = def.findField(0);
                    FieldDef fLon = def.findField(1);
                    if (fLat != null && fLat.size == 4 && fLon != null && fLon.size == 4) {
                        int lat = (int) readUInt32(rawFit, pos + fLat.offset, def.arch);
                        int lon = (int) readUInt32(rawFit, pos + fLon.offset, def.arch);
                        if (lat != 0x7FFFFFFF && lon != 0x7FFFFFFF) {
                            double dLat = lat * SEMICIRCLE_TO_DEG;
                            double dLon = lon * SEMICIRCLE_TO_DEG;
                            if (Math.abs(dLat) <= 90.0 && Math.abs(dLon) <= 180.0
                                    && (Math.abs(dLat) > 0.0001 || Math.abs(dLon) > 0.0001)) {
                                gpsMergedHr.add(bpm == HrAligner.HR_INVALID ? 0 : bpm);
                            }
                        }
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
        int[] routeHrArr = downsampleIntList(gpsMergedHr, summary.routeLatDeg.length);
        int[] mergedHrSeries = new int[recBpmList.size()];
        for (int i = 0; i < recBpmList.size(); i++) {
            mergedHrSeries[i] = recBpmList.get(i);
        }
        RideInsights.InsightsReport mergedInsights = RideInsights.analyze(
                summary.seriesTimeSec, summary.seriesDistM, summary.seriesElevM,
                summary.seriesSpeedMps, mergedHrSeries);
        return new MergeResult(
                out, summary, alignment,
                recBpmList.size(), matched, displayAvg, displayMax, displayMin,
                sparkline, routeHrArr, analytics, mergedInsights);
    }

    public static final double SEMICIRCLE_TO_DEG = 180.0 / 2147483648.0;

    public static final class AutoAlignResult {
        public final long bestOffsetSec;
        public final double correlation;
        public final double coveragePct;

        public AutoAlignResult(long bestOffsetSec, double correlation, double coveragePct) {
            this.bestOffsetSec = bestOffsetSec;
            this.correlation = correlation;
            this.coveragePct = coveragePct;
        }
    }

    public static final class PrivacyCropResult {
        public final byte[] croppedFit;
        public final int trimmedStartRecords;
        public final int trimmedEndRecords;
        public final int keptRecords;

        public PrivacyCropResult(byte[] croppedFit, int trimmedStartRecords, int trimmedEndRecords, int keptRecords) {
            this.croppedFit = croppedFit;
            this.trimmedStartRecords = trimmedStartRecords;
            this.trimmedEndRecords = trimmedEndRecords;
            this.keptRecords = keptRecords;
        }

        public boolean wasModified() {
            return trimmedStartRecords > 0 || trimmedEndRecords > 0;
        }
    }

    /**
     * Cross-correlates XOSS mechanical effort (speed + positive climb surges) against Watch 4S
     * heart-rate derivatives over [-15s, +15s] (accounting for ~5s cardiac lag) to automatically
     * snap small clock drift between the bike computer and watch.
     */
    public static AutoAlignResult estimateBestOffsetSec(byte[] rawFit, HrAligner.HrSession hrSession) {
        if (rawFit == null || hrSession == null || hrSession.heartrate == null || hrSession.heartrate.length < 15) {
            return new AutoAlignResult(0L, 0.0, 0.0);
        }
        HeaderInfo hdr = parseHeader(rawFit);
        LocalDef[] defs = new LocalDef[16];
        int pos = hdr.headerSize;
        int end = hdr.headerSize + hdr.dataSize;
        long lastFitTs = 0L;

        List<Long> tsList = new ArrayList<>();
        List<Double> effortList = new ArrayList<>();
        double prevAlt = Double.NaN;
        long firstUnix = 0L;
        long lastUnix = 0L;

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
                if (def.globalMsgNum == MSG_RECORD && msgFitTs > 0L) {
                    long unixSec = msgFitTs + FIT_EPOCH_OFFSET_SEC;
                    if (firstUnix == 0L || unixSec < firstUnix) firstUnix = unixSec;
                    if (unixSec > lastUnix) lastUnix = unixSec;

                    double spd = 0.0;
                    FieldDef fEnhSpd = def.findField(73);
                    if (fEnhSpd != null && fEnhSpd.size == 4) {
                        long v = readUInt32(rawFit, pos + fEnhSpd.offset, def.arch);
                        if (v != 0xFFFFFFFFL) spd = v / 1000.0;
                    } else {
                        FieldDef fSpd = def.findField(6);
                        if (fSpd != null && fSpd.size == 2) {
                            int v = readUInt16(rawFit, pos + fSpd.offset, def.arch);
                            if (v != 0xFFFF) spd = v / 1000.0;
                        }
                    }

                    double alt = Double.NaN;
                    FieldDef fEnhAlt = def.findField(78);
                    if (fEnhAlt != null && fEnhAlt.size == 4) {
                        long v = readUInt32(rawFit, pos + fEnhAlt.offset, def.arch);
                        if (v != 0xFFFFFFFFL) alt = (v / 5.0) - 500.0;
                    } else {
                        FieldDef fAlt = def.findField(2);
                        if (fAlt != null && fAlt.size == 2) {
                            int v = readUInt16(rawFit, pos + fAlt.offset, def.arch);
                            if (v != 0xFFFF) alt = (v / 5.0) - 500.0;
                        }
                    }
                    double climb = 0.0;
                    if (!Double.isNaN(alt) && !Double.isNaN(prevAlt)) {
                        double d = alt - prevAlt;
                        if (d > 0.0 && d < 5.0) climb = d * 6.0;
                    }
                    if (!Double.isNaN(alt)) prevAlt = alt;

                    tsList.add(unixSec);
                    effortList.add(spd + climb);
                }
                pos += def.stdDataSize + def.devDataSize;
            }
        }

        int n = tsList.size();
        if (n < 20 || firstUnix == 0L) {
            return new AutoAlignResult(0L, 0.0, 0.0);
        }

        // Smooth effort over +/-2 samples for clean derivative comparison
        double[] smoothEff = new double[n];
        for (int i = 0; i < n; i++) {
            double s = 0.0;
            int c = 0;
            for (int k = Math.max(0, i - 2); k <= Math.min(n - 1, i + 2); k++) {
                s += effortList.get(k);
                c++;
            }
            smoothEff[i] = s / Math.max(1, c);
        }

        long bestOffset = 0L;
        double bestScore = -2.0;
        double bestCov = 0.0;

        for (long off = -15L; off <= 15L; off++) {
            HrAligner.AlignmentResult al = HrAligner.align(hrSession, firstUnix, lastUnix, off);
            // Sample stride keeps correlation fast (< 2ms on 5000-record rides)
            int stride = Math.max(1, n / 400);
            int matched = 0;
            int sampled = 0;
            double sumX = 0.0, sumY = 0.0, sumXX = 0.0, sumYY = 0.0, sumXY = 0.0;
            int pairs = 0;

            for (int i = 0; i < n; i += stride) {
                sampled++;
                long t = tsList.get(i);
                int bpm = al.lookupBpm(t);
                if (bpm != HrAligner.HR_INVALID) {
                    matched++;
                    // Compare effort at t with HR at t+5s (physiological response delay)
                    int bpmLag = al.lookupBpm(t + 5L);
                    int yVal = bpmLag != HrAligner.HR_INVALID ? bpmLag : bpm;
                    double xVal = smoothEff[i];
                    sumX += xVal;
                    sumY += yVal;
                    sumXX += xVal * xVal;
                    sumYY += yVal * yVal;
                    sumXY += xVal * yVal;
                    pairs++;
                }
            }
            double cov = sampled > 0 ? (matched * 100.0 / sampled) : 0.0;
            double r = 0.0;
            if (pairs >= 12) {
                double num = pairs * sumXY - sumX * sumY;
                double den = Math.sqrt(Math.max(0.0, (pairs * sumXX - sumX * sumX) * (pairs * sumYY - sumY * sumY)));
                if (den > 1e-6) {
                    r = num / den;
                }
            }
            // Combined score: correlation + small coverage tie-breaker + mild zero-offset preference
            double score = r + (cov * 0.002) - (Math.abs(off) * 0.0008);
            if (score > bestScore) {
                bestScore = score;
                bestOffset = off;
                bestCov = cov;
            }
        }
        return new AutoAlignResult(bestOffset, Math.max(-1.0, Math.min(1.0, bestScore)), bestCov);
    }

    /**
     * Trims contiguous starting and ending GPS records inside a configured Home privacy circle
     * and/or start/end time buffers, returning a valid CRC-recalculated binary FIT file while
     * leaving mid-ride records untouched.
     */
    public static PrivacyCropResult applyPrivacyCrop(
            byte[] fit, double homeLatDeg, double homeLonDeg, double radiusMeters,
            int trimStartSec, int trimEndSec) {
        HeaderInfo hdr = parseHeader(fit);
        boolean useGeo = !Double.isNaN(homeLatDeg) && !Double.isNaN(homeLonDeg) && radiusMeters > 10.0;
        int safeStartTrim = Math.max(0, trimStartSec);
        int safeEndTrim = Math.max(0, trimEndSec);
        if (!useGeo && safeStartTrim == 0 && safeEndTrim == 0) {
            return new PrivacyCropResult(fit, 0, 0, 0);
        }

        // Pass 1: collect record timestamps & GPS coordinates
        LocalDef[] defs = new LocalDef[16];
        int pos = hdr.headerSize;
        int end = hdr.headerSize + hdr.dataSize;
        long lastFitTs = 0L;

        List<Long> recTs = new ArrayList<>();
        List<Boolean> recInHome = new ArrayList<>();
        List<Boolean> recIsCompressed = new ArrayList<>();

        while (pos < end) {
            int rh = fit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(fit, pos, rh);
                defs[def.localType] = def;
                pos += defByteLength(def);
            } else {
                boolean comp = (rh & 0x80) != 0;
                int localType;
                long compTs = -1L;
                if (comp) {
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
                    long rawTs = readUInt32(fit, pos + tsField.offset, def.arch);
                    if (rawTs != 0xFFFFFFFFL) {
                        lastFitTs = rawTs;
                        msgFitTs = rawTs;
                    }
                }
                if (def.globalMsgNum == MSG_RECORD) {
                    recTs.add(msgFitTs > 0L ? (msgFitTs + FIT_EPOCH_OFFSET_SEC) : 0L);
                    recIsCompressed.add(comp);
                    boolean inside = false;
                    if (useGeo) {
                        FieldDef fLat = def.findField(0);
                        FieldDef fLon = def.findField(1);
                        if (fLat != null && fLat.size == 4 && fLon != null && fLon.size == 4) {
                            int lat = (int) readUInt32(fit, pos + fLat.offset, def.arch);
                            int lon = (int) readUInt32(fit, pos + fLon.offset, def.arch);
                            if (lat != 0x7FFFFFFF && lon != 0x7FFFFFFF) {
                                double dLat = lat * SEMICIRCLE_TO_DEG;
                                double dLon = lon * SEMICIRCLE_TO_DEG;
                                inside = haversineMeters(homeLatDeg, homeLonDeg, dLat, dLon) <= radiusMeters;
                            }
                        }
                    }
                    recInHome.add(inside);
                }
                pos += def.stdDataSize + def.devDataSize;
            }
        }

        int total = recTs.size();
        if (total < 15) {
            return new PrivacyCropResult(fit, 0, 0, total);
        }
        long firstTs = recTs.get(0);
        long lastTs = recTs.get(total - 1);

        int keepStart = 0;
        while (keepStart < total - 10) {
            boolean timeTrim = safeStartTrim > 0 && firstTs > 0L && recTs.get(keepStart) > 0L
                    && (recTs.get(keepStart) - firstTs) < safeStartTrim;
            boolean geoTrim = recInHome.get(keepStart);
            if (!timeTrim && !geoTrim) break;
            keepStart++;
        }
        // Ensure first kept record is not a compressed-timestamp message (guarantees clean 32-bit anchor)
        while (keepStart > 0 && recIsCompressed.get(keepStart)) {
            keepStart--;
        }

        int keepEnd = total - 1;
        while (keepEnd > keepStart + 9) {
            boolean timeTrim = safeEndTrim > 0 && lastTs > 0L && recTs.get(keepEnd) > 0L
                    && (lastTs - recTs.get(keepEnd)) < safeEndTrim;
            boolean geoTrim = recInHome.get(keepEnd);
            if (!timeTrim && !geoTrim) break;
            keepEnd--;
        }

        int trimStartCnt = keepStart;
        int trimEndCnt = (total - 1) - keepEnd;
        if (trimStartCnt == 0 && trimEndCnt == 0) {
            return new PrivacyCropResult(fit, 0, 0, total);
        }

        // Pass 2: stream-rewrite binary FIT omitting trimmed start/end MSG_RECORD entries
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(fit.length);
        Arrays.fill(defs, null);
        pos = hdr.headerSize;
        int recIdx = 0;

        while (pos < end) {
            int msgStart = pos;
            int rh = fit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(fit, pos, rh);
                int len = defByteLength(def);
                defs[def.localType] = def;
                pos += len;
                bodyOut.write(fit, msgStart, pos - msgStart);
            } else {
                int localType = (rh & 0x80) != 0 ? ((rh >>> 5) & 0x03) : (rh & 0x0F);
                LocalDef def = defs[localType];
                int payloadLen = def.stdDataSize + def.devDataSize;
                pos += payloadLen;

                boolean keep = true;
                if (def.globalMsgNum == MSG_RECORD) {
                    keep = (recIdx >= keepStart && recIdx <= keepEnd);
                    recIdx++;
                }
                if (keep) {
                    bodyOut.write(fit, msgStart, pos - msgStart);
                }
            }
        }

        byte[] newBody = bodyOut.toByteArray();
        byte[] out = new byte[14 + newBody.length + 2];
        out[0] = 14;
        out[1] = (byte) hdr.protocolVersion;
        writeUInt16LE(out, 2, hdr.profileVersion);
        writeUInt32LE(out, 4, newBody.length);
        out[8] = '.';
        out[9] = 'F';
        out[10] = 'I';
        out[11] = 'T';
        writeUInt16LE(out, 12, computeCrc16(out, 0, 12));
        System.arraycopy(newBody, 0, out, 14, newBody.length);
        writeUInt16LE(out, 14 + newBody.length, computeCrc16(out, 0, 14 + newBody.length));

        return new PrivacyCropResult(out, trimStartCnt, trimEndCnt, (keepEnd - keepStart + 1));
    }

    /**
     * Detects a forgotten-to-stop car-drive tail (sustained speed > 55 km/h near the end of a ride)
     * and returns the recommended last bike-ride record index, or -1 if no car tail is detected.
     */
    public static int suggestCarTrimEndIndex(float[] speedMps) {
        if (speedMps == null || speedMps.length < 30) return -1;
        int n = speedMps.length;
        // Scan backwards in the final 35% of the ride for sustained >= 15.3 m/s (~55 km/h)
        int minSearch = (int) (n * 0.65);
        int run = 0;
        int firstCarIdx = -1;
        for (int i = n - 1; i >= minSearch; i--) {
            float s = speedMps[i];
            if (!Float.isNaN(s) && s >= 15.3f) {
                run++;
                if (run >= 8) {
                    firstCarIdx = i;
                }
            } else if (firstCarIdx >= 0 && !Float.isNaN(s) && s < 2.0f) {
                // Found the stop/load-into-car pause just before driving away
                return Math.max(10, i);
            } else if (firstCarIdx < 0) {
                run = 0;
            }
        }
        return firstCarIdx > 15 ? (firstCarIdx - 1) : -1;
    }

    /**
     * Trims a binary FIT file to records [keepStartIdx .. keepEndIdx] inclusive, cleanly updates
     * MSG_SESSION totals (start_time, timestamp, total_elapsed_time, total_timer_time,
     * total_distance, total_ascent), and recalculates valid FIT header + file CRC-16.
     */
    public static PrivacyCropResult trimByIndexRange(byte[] fit, int keepStartIdx, int keepEndIdx) {
        HeaderInfo hdr = parseHeader(fit);
        LocalDef[] defs = new LocalDef[16];
        int pos = hdr.headerSize;
        int end = hdr.headerSize + hdr.dataSize;
        long lastFitTs = 0L;

        List<Long> recFitTs = new ArrayList<>();
        List<Double> recDistM = new ArrayList<>();
        List<Float> recAltM = new ArrayList<>();
        List<Boolean> recCompressed = new ArrayList<>();
        List<Integer> recHr = new ArrayList<>();

        while (pos < end) {
            int rh = fit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(fit, pos, rh);
                defs[def.localType] = def;
                pos += defByteLength(def);
            } else {
                boolean comp = (rh & 0x80) != 0;
                int localType = comp ? ((rh >>> 5) & 0x03) : (rh & 0x0F);
                long compTs = -1L;
                if (comp) {
                    compTs = applyCompressedTs(lastFitTs, rh & 0x1F);
                    lastFitTs = compTs;
                }
                LocalDef def = defs[localType];
                FieldDef tsField = def.findField(253);
                long msgFitTs = compTs;
                if (tsField != null && tsField.size == 4) {
                    long rawTs = readUInt32(fit, pos + tsField.offset, def.arch);
                    if (rawTs != 0xFFFFFFFFL) {
                        lastFitTs = rawTs;
                        msgFitTs = rawTs;
                    }
                }
                if (def.globalMsgNum == MSG_RECORD) {
                    recFitTs.add(msgFitTs);
                    recCompressed.add(comp);
                    double dM = Double.NaN;
                    FieldDef fDist = def.findField(5);
                    if (fDist != null && fDist.size == 4) {
                        long v = readUInt32(fit, pos + fDist.offset, def.arch);
                        if (v != 0xFFFFFFFFL) dM = v / 100.0;
                    }
                    recDistM.add(dM);

                    float alt = Float.NaN;
                    FieldDef fEnhAlt = def.findField(78);
                    if (fEnhAlt != null && fEnhAlt.size == 4) {
                        long v = readUInt32(fit, pos + fEnhAlt.offset, def.arch);
                        if (v != 0xFFFFFFFFL) alt = (v / 5.0f) - 500.0f;
                    } else {
                        FieldDef fAlt = def.findField(2);
                        if (fAlt != null && fAlt.size == 2) {
                            int v = readUInt16(fit, pos + fAlt.offset, def.arch);
                            if (v != 0xFFFF) alt = (v / 5.0f) - 500.0f;
                        }
                    }
                    recAltM.add(alt);

                    int hr = HrAligner.HR_INVALID;
                    FieldDef fHr = def.findField(3);
                    if (fHr != null && fHr.size == 1) {
                        int v = fit[pos + fHr.offset] & 0xFF;
                        if (v != 0xFF && v > 0) hr = v;
                    }
                    recHr.add(hr);
                }
                pos += def.stdDataSize + def.devDataSize;
            }
        }

        int total = recFitTs.size();
        if (total < 10) return new PrivacyCropResult(fit, 0, 0, total);
        int start = Math.max(0, Math.min(keepStartIdx, total - 5));
        int stop = Math.max(start + 4, Math.min(keepEndIdx, total - 1));
        while (start > 0 && recCompressed.get(start)) start--;
        if (start == 0 && stop == total - 1) {
            return new PrivacyCropResult(fit, 0, 0, total);
        }

        // Compute new session metrics for the kept slice
        long newStartFitTs = recFitTs.get(start);
        long newEndFitTs = recFitTs.get(stop);
        long newElapsedMs = (newStartFitTs > 0 && newEndFitTs >= newStartFitTs)
                ? (newEndFitTs - newStartFitTs) * 1000L : 0L;
        double startDistM = 0.0;
        for (int i = start; i <= stop; i++) {
            if (!Double.isNaN(recDistM.get(i))) { startDistM = recDistM.get(i); break; }
        }
        double endDistM = startDistM;
        for (int i = stop; i >= start; i--) {
            if (!Double.isNaN(recDistM.get(i))) { endDistM = recDistM.get(i); break; }
        }
        double newDistM = Math.max(0.0, endDistM - startDistM);
        double ascentM = 0.0;
        float refAlt = Float.NaN;
        long hrSum = 0L;
        int hrCnt = 0, hrMax = 0;
        for (int i = start; i <= stop; i++) {
            float a = recAltM.get(i);
            if (!Float.isNaN(a)) {
                if (Float.isNaN(refAlt)) refAlt = a;
                else if (a - refAlt >= 1.5f) { ascentM += (a - refAlt); refAlt = a; }
                else if (refAlt - a >= 1.5f) { refAlt = a; }
            }
            int h = recHr.get(i);
            if (h != HrAligner.HR_INVALID) {
                hrSum += h; hrCnt++;
                if (h > hrMax) hrMax = h;
            }
        }

        // Pass 2: stream-rewrite keeping [start..stop], rebasing distance & updating session totals
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(fit.length);
        Arrays.fill(defs, null);
        pos = hdr.headerSize;
        int recIdx = 0;

        while (pos < end) {
            int msgStart = pos;
            int rh = fit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(fit, pos, rh);
                defs[def.localType] = def;
                pos += defByteLength(def);
                bodyOut.write(fit, msgStart, pos - msgStart);
            } else {
                int localType = (rh & 0x80) != 0 ? ((rh >>> 5) & 0x03) : (rh & 0x0F);
                LocalDef def = defs[localType];
                int payloadLen = def.stdDataSize + def.devDataSize;
                byte[] copy = Arrays.copyOfRange(fit, pos, pos + payloadLen);
                pos += payloadLen;

                if (def.globalMsgNum == MSG_RECORD) {
                    boolean keep = (recIdx >= start && recIdx <= stop);
                    recIdx++;
                    if (!keep) continue;
                    // Rebase cumulative record distance so trimmed ride starts at 0.00 km
                    if (startDistM > 0.1) {
                        FieldDef fDist = def.findField(5);
                        if (fDist != null && fDist.size == 4) {
                            long rawD = readUInt32(copy, fDist.offset, def.arch);
                            if (rawD != 0xFFFFFFFFL) {
                                long rebasedCm = Math.max(0L, rawD - Math.round(startDistM * 100.0));
                                writeUInt32(copy, fDist.offset, rebasedCm, def.arch);
                            }
                        }
                    }
                    bodyOut.write(rh);
                    bodyOut.write(copy, 0, copy.length);
                } else if (def.globalMsgNum == MSG_SESSION) {
                    if (newEndFitTs > 0L) patchUInt32Field(copy, def, 253, newEndFitTs);
                    if (newStartFitTs > 0L) patchUInt32Field(copy, def, 2, newStartFitTs);
                    if (newElapsedMs > 0L) {
                        patchUInt32Field(copy, def, 7, newElapsedMs);
                        patchUInt32Field(copy, def, 8, newElapsedMs);
                    }
                    patchUInt32Field(copy, def, 9, Math.round(newDistM * 100.0));
                    patchUInt16Field(copy, def, 22, (int) Math.round(ascentM));
                    if (hrCnt > 0) {
                        patchUInt8Field(copy, def, 16, (int) Math.round((double) hrSum / hrCnt));
                        patchUInt8Field(copy, def, 17, hrMax);
                    }
                    bodyOut.write(rh);
                    bodyOut.write(copy, 0, copy.length);
                } else {
                    bodyOut.write(fit, msgStart, pos - msgStart);
                }
            }
        }

        byte[] out = finalizeFitEnvelope(hdr.protocolVersion, hdr.profileVersion, bodyOut.toByteArray());
        return new PrivacyCropResult(out, start, (total - 1) - stop, (stop - start + 1));
    }

    /**
     * Stitches two binary FIT rides chronologically into a single continuous FIT file:
     *   - Orders the earlier ride first automatically
     *   - Shifts cumulative distance on the second ride's records so distance continues smoothly
     *   - Merges MSG_SESSION summary totals (elapsed, timer, distance, ascent, avg/max HR)
     *   - Preserves valid FIT 14-byte header CRC-16 and trailing file CRC-16.
     */
    public static byte[] stitchFits(byte[] fitA, byte[] fitB) {
        FitSummary sumA = inspect(fitA);
        FitSummary sumB = inspect(fitB);
        byte[] first = fitA;
        byte[] second = fitB;
        FitSummary s1 = sumA;
        FitSummary s2 = sumB;
        if (sumB.firstTimestampUnixSec > 0L && (sumA.firstTimestampUnixSec == 0L
                || sumB.firstTimestampUnixSec < sumA.firstTimestampUnixSec)) {
            first = fitB;
            second = fitA;
            s1 = sumB;
            s2 = sumA;
        }

        HeaderInfo hdr1 = parseHeader(first);
        HeaderInfo hdr2 = parseHeader(second);

        // Find end distance of first ride and start distance of second ride for smooth stitching
        double firstEndDistM = s1.sessionDistanceM;
        if (s1.seriesDistM.length > 0 && s1.seriesDistM[s1.seriesDistM.length - 1] > firstEndDistM) {
            firstEndDistM = s1.seriesDistM[s1.seriesDistM.length - 1];
        }
        double secondStartDistM = (s2.seriesDistM.length > 0 && !Double.isNaN(s2.seriesDistM[0]))
                ? s2.seriesDistM[0] : 0.0;
        double secondEndDistM = s2.sessionDistanceM;
        if (s2.seriesDistM.length > 0 && s2.seriesDistM[s2.seriesDistM.length - 1] > secondEndDistM) {
            secondEndDistM = s2.seriesDistM[s2.seriesDistM.length - 1];
        }
        double combinedDistM = firstEndDistM + Math.max(0.0, secondEndDistM - secondStartDistM);
        long combinedElapsedMs = (s1.firstTimestampUnixSec > 0L && s2.lastTimestampUnixSec >= s1.firstTimestampUnixSec)
                ? (s2.lastTimestampUnixSec - s1.firstTimestampUnixSec) * 1000L
                : Math.round((s1.effectiveElapsedSec() + s2.effectiveElapsedSec()) * 1000.0);
        long combinedTimerMs = Math.round((s1.effectiveMovingSec() + s2.effectiveMovingSec()) * 1000.0);
        int combinedAscentM = s1.effectiveAscentM() + s2.effectiveAscentM();
        long startFitTs = s1.firstTimestampUnixSec > FIT_EPOCH_OFFSET_SEC
                ? (s1.firstTimestampUnixSec - FIT_EPOCH_OFFSET_SEC) : 0L;
        long endFitTs = s2.lastTimestampUnixSec > FIT_EPOCH_OFFSET_SEC
                ? (s2.lastTimestampUnixSec - FIT_EPOCH_OFFSET_SEC) : startFitTs;

        // Combine native HR averages if present
        int hrTotalCnt = s1.existingHrCount + s2.existingHrCount;
        int combinedAvgHr = hrTotalCnt > 0
                ? (int) Math.round(((double) s1.nativeAvgBpm * s1.existingHrCount
                + (double) s2.nativeAvgBpm * s2.existingHrCount) / hrTotalCnt) : 0;
        int combinedMaxHr = Math.max(s1.nativeMaxBpm, s2.nativeMaxBpm);

        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(first.length + second.length);
        ByteArrayOutputStream deferredSession = new ByteArrayOutputStream(256);

        // Stream Part 1 (deferring MSG_SESSION until the end, keeping file_id, device_info, records, laps)
        LocalDef[] defs1 = new LocalDef[16];
        int pos = hdr1.headerSize;
        int end = hdr1.headerSize + hdr1.dataSize;
        byte[] sessionDefBytes = null;
        LocalDef sessionDef = null;

        while (pos < end) {
            int msgStart = pos;
            int rh = first[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(first, pos, rh);
                defs1[def.localType] = def;
                pos += defByteLength(def);
                byte[] defSlice = Arrays.copyOfRange(first, msgStart, pos);
                if (def.globalMsgNum == MSG_SESSION) {
                    sessionDefBytes = defSlice;
                    sessionDef = def;
                } else {
                    bodyOut.write(defSlice, 0, defSlice.length);
                }
            } else {
                int localType = (rh & 0x80) != 0 ? ((rh >>> 5) & 0x03) : (rh & 0x0F);
                LocalDef def = defs1[localType];
                int payloadLen = def.stdDataSize + def.devDataSize;
                byte[] copy = Arrays.copyOfRange(first, pos, pos + payloadLen);
                pos += payloadLen;

                if (def.globalMsgNum == MSG_SESSION && deferredSession.size() == 0 && sessionDefBytes != null) {
                    if (endFitTs > 0L) patchUInt32Field(copy, def, 253, endFitTs);
                    if (startFitTs > 0L) patchUInt32Field(copy, def, 2, startFitTs);
                    if (combinedElapsedMs > 0L) patchUInt32Field(copy, def, 7, combinedElapsedMs);
                    if (combinedTimerMs > 0L) patchUInt32Field(copy, def, 8, combinedTimerMs);
                    patchUInt32Field(copy, def, 9, Math.round(combinedDistM * 100.0));
                    patchUInt16Field(copy, def, 22, combinedAscentM);
                    if (hrTotalCnt > 0) {
                        patchUInt8Field(copy, def, 16, combinedAvgHr);
                        patchUInt8Field(copy, def, 17, combinedMaxHr);
                    }
                    deferredSession.write(sessionDefBytes, 0, sessionDefBytes.length);
                    deferredSession.write(rh);
                    deferredSession.write(copy, 0, copy.length);
                } else if (def.globalMsgNum != MSG_SESSION) {
                    bodyOut.write(first, msgStart, pos - msgStart);
                }
            }
        }

        // Stream Part 2 (re-emitting definitions, skipping file_id/device_info/session, shifting record distance)
        LocalDef[] defs2 = new LocalDef[16];
        pos = hdr2.headerSize;
        end = hdr2.headerSize + hdr2.dataSize;
        long distOffsetCm = Math.round((firstEndDistM - secondStartDistM) * 100.0);

        while (pos < end) {
            int msgStart = pos;
            int rh = second[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                LocalDef def = readDefinition(second, pos, rh);
                defs2[def.localType] = def;
                pos += defByteLength(def);
                if (def.globalMsgNum != MSG_FILE_ID && def.globalMsgNum != MSG_DEVICE_INFO
                        && def.globalMsgNum != MSG_SESSION) {
                    bodyOut.write(second, msgStart, pos - msgStart);
                }
            } else {
                int localType = (rh & 0x80) != 0 ? ((rh >>> 5) & 0x03) : (rh & 0x0F);
                LocalDef def = defs2[localType];
                int payloadLen = def.stdDataSize + def.devDataSize;
                byte[] copy = Arrays.copyOfRange(second, pos, pos + payloadLen);
                pos += payloadLen;

                if (def.globalMsgNum == MSG_FILE_ID || def.globalMsgNum == MSG_DEVICE_INFO
                        || def.globalMsgNum == MSG_SESSION) {
                    continue;
                }
                if (def.globalMsgNum == MSG_RECORD && distOffsetCm != 0L) {
                    FieldDef fDist = def.findField(5);
                    if (fDist != null && fDist.size == 4) {
                        long rawD = readUInt32(copy, fDist.offset, def.arch);
                        if (rawD != 0xFFFFFFFFL) {
                            writeUInt32(copy, fDist.offset, Math.max(0L, rawD + distOffsetCm), def.arch);
                        }
                    }
                }
                bodyOut.write(rh);
                bodyOut.write(copy, 0, copy.length);
            }
        }

        // Append unified MSG_SESSION at the end
        if (deferredSession.size() > 0) {
            byte[] sessBytes = deferredSession.toByteArray();
            bodyOut.write(sessBytes, 0, sessBytes.length);
        }

        return finalizeFitEnvelope(hdr1.protocolVersion, hdr1.profileVersion, bodyOut.toByteArray());
    }

    private static byte[] finalizeFitEnvelope(int protocolVersion, int profileVersion, byte[] body) {
        byte[] out = new byte[14 + body.length + 2];
        out[0] = 14;
        out[1] = (byte) protocolVersion;
        writeUInt16LE(out, 2, profileVersion);
        writeUInt32LE(out, 4, body.length);
        out[8] = '.';
        out[9] = 'F';
        out[10] = 'I';
        out[11] = 'T';
        writeUInt16LE(out, 12, computeCrc16(out, 0, 12));
        System.arraycopy(body, 0, out, 14, body.length);
        writeUInt16LE(out, 14 + body.length, computeCrc16(out, 0, 14 + body.length));
        return out;
    }

    private static void patchUInt8Field(byte[] payload, LocalDef def, int fieldNum, int val) {
        FieldDef f = def.findField(fieldNum);
        if (f != null && f.size == 1 && f.offset < payload.length) {
            payload[f.offset] = (byte) (val & 0xFF);
        }
    }

    private static void patchUInt16Field(byte[] payload, LocalDef def, int fieldNum, int val) {
        FieldDef f = def.findField(fieldNum);
        if (f != null && f.size == 2 && f.offset + 2 <= payload.length) {
            if (def.arch == 0) writeUInt16LE(payload, f.offset, val);
            else {
                payload[f.offset] = (byte) ((val >>> 8) & 0xFF);
                payload[f.offset + 1] = (byte) (val & 0xFF);
            }
        }
    }

    private static void patchUInt32Field(byte[] payload, LocalDef def, int fieldNum, long val) {
        FieldDef f = def.findField(fieldNum);
        if (f != null && f.size == 4 && f.offset + 4 <= payload.length) {
            writeUInt32(payload, f.offset, val, def.arch);
        }
    }

    private static void writeUInt32(byte[] b, int off, long val, int arch) {
        if (arch == 0) {
            writeUInt32LE(b, off, (int) val);
        } else {
            b[off] = (byte) ((val >>> 24) & 0xFF);
            b[off + 1] = (byte) ((val >>> 16) & 0xFF);
            b[off + 2] = (byte) ((val >>> 8) & 0xFF);
            b[off + 3] = (byte) (val & 0xFF);
        }
    }

    /** Haversine great-circle distance in meters between two WGS-84 coordinates. */
    public static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat * 0.5) * Math.sin(dLat * 0.5)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon * 0.5) * Math.sin(dLon * 0.5);
        return 2.0 * r * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
    }

    /**
     * Generates a clean, natural ride title from local start hour, distance, elevation, and effort.
     */
    public static String suggestRideTitle(FitSummary summary, RideAnalytics analytics, int localHour) {
        String tod;
        if (localHour >= 5 && localHour < 11) tod = "Morning";
        else if (localHour >= 11 && localHour < 14) tod = "Midday";
        else if (localHour >= 14 && localHour < 17) tod = "Afternoon";
        else if (localHour >= 17 && localHour < 21) tod = "Evening";
        else tod = "Night";

        if (summary == null) return tod + " Ride";
        double distKm = summary.sessionDistanceM / 1000.0;
        double movMin = summary.effectiveMovingSec() / 60.0;
        int ascent = summary.effectiveAscentM();
        double climbRatio = distKm > 2.0 ? (ascent / distKm) : 0.0;
        float hardPct = (analytics != null && analytics.zonePct != null && analytics.zonePct.length >= 5)
                ? (analytics.zonePct[3] + analytics.zonePct[4]) : 0f;
        double trimp = analytics != null ? analytics.trimp : 0.0;

        if (climbRatio >= 18.0 && ascent >= 180) return tod + " Climb";
        if (hardPct >= 30.0 || trimp >= 120.0) return tod + " Tempo Ride";
        if (distKm >= 35.0 || movMin >= 90.0) return tod + " Endurance Ride";
        if (analytics != null && analytics.totalHrSec > 300 && trimp < 32.0) return tod + " Recovery Spin";
        return tod + " Ride";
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

    private static float[] buildFloatSparkline(List<Float> vals, int maxBuckets) {
        int n = vals.size();
        if (n == 0) return new float[0];
        int buckets = Math.min(maxBuckets, n);
        float[] out = new float[buckets];
        for (int b = 0; b < buckets; b++) {
            int i0 = (int) ((long) b * n / buckets);
            int i1 = Math.max(i0 + 1, (int) ((long) (b + 1) * n / buckets));
            double sum = 0.0;
            int cnt = 0;
            for (int i = i0; i < i1 && i < n; i++) {
                float v = vals.get(i);
                if (!Float.isNaN(v)) {
                    sum += v;
                    cnt++;
                }
            }
            out[b] = cnt > 0 ? (float) (sum / cnt) : Float.NaN;
        }
        return out;
    }

    private static int[] buildElapsedSparkline(List<Long> recTs, long firstUnixSec, int maxBuckets) {
        int n = recTs.size();
        if (n == 0) return new int[0];
        int buckets = Math.min(maxBuckets, n);
        int[] out = new int[buckets];
        for (int b = 0; b < buckets; b++) {
            int idx = Math.min(n - 1, (int) ((long) b * n / buckets));
            long t = recTs.get(idx);
            out[b] = (t > 0L && firstUnixSec > 0L && t >= firstUnixSec) ? (int) (t - firstUnixSec) : idx;
        }
        return out;
    }

    private static void downsampleRoute(
            List<Float> lats, List<Float> lons, List<Float> spds, List<Integer> hrs,
            int maxPts, FitSummary outSum) {
        int n = lats.size();
        int cnt = Math.min(maxPts, n);
        outSum.routeLatDeg = new float[cnt];
        outSum.routeLonDeg = new float[cnt];
        outSum.routeSpeedKmh = new float[cnt];
        outSum.routeNativeHr = new int[cnt];
        for (int i = 0; i < cnt; i++) {
            int src = (cnt == 1) ? 0 : (int) Math.round((double) i * (n - 1) / (cnt - 1));
            outSum.routeLatDeg[i] = lats.get(src);
            outSum.routeLonDeg[i] = lons.get(src);
            outSum.routeSpeedKmh[i] = spds.get(src);
            outSum.routeNativeHr[i] = hrs.get(src);
        }
    }

    private static int[] downsampleIntList(List<Integer> vals, int targetLen) {
        if (vals == null || vals.isEmpty() || targetLen <= 0) return new int[0];
        int n = vals.size();
        int[] out = new int[targetLen];
        for (int i = 0; i < targetLen; i++) {
            int src = (targetLen == 1) ? 0 : (int) Math.round((double) i * (n - 1) / (targetLen - 1));
            out[i] = vals.get(src);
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
