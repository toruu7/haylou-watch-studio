package com.yingsheng.hayloufun.hr;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure-Java binary FIT -> GPX 1.1 XML exporter (with Garmin TrackPointExtension v1 for HR).
 * Zero Android dependencies so it is directly JVM unit-tested.
 */
public final class FitGpxExporter {

    private FitGpxExporter() {}

    /**
     * Converts a binary FIT file into a clean, standards-compliant GPX 1.1 XML string
     * preserving GPS coordinates, barometric altitude (<ele>), ISO-8601 UTC <time>, and <gpxtpx:hr>.
     */
    public static String toGpxXml(byte[] fit, String rideName) {
        if (fit == null || fit.length < 16) {
            throw new IllegalArgumentException("Invalid FIT file.");
        }
        int headerSize = fit[0] & 0xFF;
        if ((headerSize != 12 && headerSize != 14)
                || fit[8] != '.' || fit[9] != 'F' || fit[10] != 'I' || fit[11] != 'T') {
            throw new IllegalArgumentException("Missing .FIT signature.");
        }
        long dataSizeL = (fit[4] & 0xFFL) | ((fit[5] & 0xFFL) << 8)
                | ((fit[6] & 0xFFL) << 16) | ((fit[7] & 0xFFL) << 24);
        int end = headerSize + (int) Math.min(dataSizeL, fit.length - headerSize - 2);

        String safeName = xmlEscape(rideName == null || rideName.trim().isEmpty() ? "XOSS Ride" : rideName.trim());
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));

        StringBuilder sb = new StringBuilder(Math.max(4096, fit.length * 2));
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<gpx version=\"1.1\" creator=\"XOSS FIT Merger\" ")
                .append("xmlns=\"http://www.topografix.com/GPX/1/1\" ")
                .append("xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\">\n");
        sb.append("  <trk>\n");
        sb.append("    <name>").append(safeName).append("</name>\n");
        sb.append("    <type>cycling</type>\n");
        sb.append("    <trkseg>\n");

        // Lightweight local definition table
        int[] defGlobal = new int[16];
        int[] defArch = new int[16];
        int[] defTotalLen = new int[16];
        int[][] defFieldNum = new int[16][];
        int[][] defFieldOff = new int[16][];
        int[][] defFieldSize = new int[16][];

        int pos = headerSize;
        long lastFitTs = 0L;
        int pts = 0;

        while (pos < end) {
            int rh = fit[pos++] & 0xFF;
            if ((rh & 0x80) == 0 && (rh & 0x40) != 0) {
                int lt = rh & 0x0F;
                boolean hasDev = (rh & 0x20) != 0;
                int arch = fit[pos + 1] & 0xFF;
                int gmsg = arch == 0
                        ? ((fit[pos + 2] & 0xFF) | ((fit[pos + 3] & 0xFF) << 8))
                        : (((fit[pos + 2] & 0xFF) << 8) | (fit[pos + 3] & 0xFF));
                int nf = fit[pos + 4] & 0xFF;
                int p = pos + 5;
                int[] fn = new int[nf];
                int[] fo = new int[nf];
                int[] fs = new int[nf];
                int off = 0;
                for (int i = 0; i < nf; i++) {
                    fn[i] = fit[p] & 0xFF;
                    fs[i] = fit[p + 1] & 0xFF;
                    fo[i] = off;
                    off += fs[i];
                    p += 3;
                }
                int devSize = 0;
                if (hasDev) {
                    int nd = fit[p++] & 0xFF;
                    for (int i = 0; i < nd; i++) {
                        devSize += fit[p + 1] & 0xFF;
                        p += 3;
                    }
                }
                defGlobal[lt] = gmsg;
                defArch[lt] = arch;
                defTotalLen[lt] = off + devSize;
                defFieldNum[lt] = fn;
                defFieldOff[lt] = fo;
                defFieldSize[lt] = fs;
                pos = p;
            } else {
                boolean comp = (rh & 0x80) != 0;
                int lt = comp ? ((rh >>> 5) & 0x03) : (rh & 0x0F);
                int len = defTotalLen[lt];
                if (len <= 0 || pos + len > end) break;
                int arch = defArch[lt];
                long msgFitTs = -1L;
                if (comp) {
                    int off5 = rh & 0x1F;
                    long base = lastFitTs & ~0x1FL;
                    msgFitTs = off5 >= (int) (lastFitTs & 0x1FL) ? (base + off5) : (base + off5 + 0x20L);
                    lastFitTs = msgFitTs;
                }

                int[] fn = defFieldNum[lt];
                int[] fo = defFieldOff[lt];
                int[] fs = defFieldSize[lt];

                int latRaw = 0x7FFFFFFF;
                int lonRaw = 0x7FFFFFFF;
                float altM = Float.NaN;
                int hr = 0xFF;

                for (int i = 0; i < fn.length; i++) {
                    int num = fn[i];
                    int o = pos + fo[i];
                    int sz = fs[i];
                    if (num == 253 && sz == 4) {
                        long ts = readU32(fit, o, arch);
                        if (ts != 0xFFFFFFFFL) {
                            lastFitTs = ts;
                            msgFitTs = ts;
                        }
                    } else if (defGlobal[lt] == FitHrInjector.MSG_RECORD) {
                        if (num == 0 && sz == 4) latRaw = (int) readU32(fit, o, arch);
                        else if (num == 1 && sz == 4) lonRaw = (int) readU32(fit, o, arch);
                        else if (num == 78 && sz == 4) {
                            long v = readU32(fit, o, arch);
                            if (v != 0xFFFFFFFFL) altM = (v / 5.0f) - 500.0f;
                        } else if (num == 2 && sz == 2 && Float.isNaN(altM)) {
                            int v = readU16(fit, o, arch);
                            if (v != 0xFFFF) altM = (v / 5.0f) - 500.0f;
                        } else if (num == 3 && sz == 1) {
                            hr = fit[o] & 0xFF;
                        }
                    }
                }

                if (defGlobal[lt] == FitHrInjector.MSG_RECORD && latRaw != 0x7FFFFFFF && lonRaw != 0x7FFFFFFF) {
                    double lat = latRaw * FitHrInjector.SEMICIRCLE_TO_DEG;
                    double lon = lonRaw * FitHrInjector.SEMICIRCLE_TO_DEG;
                    if (Math.abs(lat) <= 90.0 && Math.abs(lon) <= 180.0
                            && (Math.abs(lat) > 0.0001 || Math.abs(lon) > 0.0001)) {
                        sb.append(String.format(Locale.US, "      <trkpt lat=\"%.6f\" lon=\"%.6f\">", lat, lon));
                        if (!Float.isNaN(altM) && altM > -450f && altM < 9000f) {
                            sb.append(String.format(Locale.US, "<ele>%.1f</ele>", altM));
                        }
                        if (msgFitTs > 0L) {
                            long unixMs = (msgFitTs + FitHrInjector.FIT_EPOCH_OFFSET_SEC) * 1000L;
                            sb.append("<time>").append(iso.format(new Date(unixMs))).append("</time>");
                        }
                        if (hr != 0xFF && hr > 0) {
                            sb.append("<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>")
                                    .append(hr)
                                    .append("</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>");
                        }
                        sb.append("</trkpt>\n");
                        pts++;
                    }
                }
                pos += len;
            }
        }

        if (pts == 0) {
            throw new IllegalArgumentException("Ride contains no GPS trackpoints to export as GPX.");
        }
        sb.append("    </trkseg>\n");
        sb.append("  </trk>\n");
        sb.append("</gpx>\n");
        return sb.toString();
    }

    private static int readU16(byte[] b, int o, int arch) {
        return arch == 0
                ? ((b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8))
                : (((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF));
    }

    private static long readU32(byte[] b, int o, int arch) {
        if (arch == 0) {
            return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8)
                    | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
        }
        return ((b[o] & 0xFFL) << 24) | ((b[o + 1] & 0xFFL) << 16)
                | ((b[o + 2] & 0xFFL) << 8) | (b[o + 3] & 0xFFL);
    }

    private static String xmlEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
