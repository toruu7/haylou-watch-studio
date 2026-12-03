package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Generates high-resolution 1080x1350 Luma / Liquid Glass ride summary cards (PNG)
 * in either Dark Liquid Glass mode or Transparent Overlay Sticker mode for sharing
 * directly to Instagram Stories, WhatsApp, or Messenger via Android Share Sheet.
 */
public final class RideCardExporter {

    private RideCardExporter() {}

    public static File getShareCardsDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "share_cards");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static Uri exportRideCard(
            Context ctx,
            String rideTitle,
            FitHrInjector.FitSummary summary,
            int avgBpm,
            int maxBpm,
            int[] hrSparkline,
            int[] routeHr,
            FitHrInjector.RideAnalytics analytics,
            boolean transparentSticker) throws Exception {
        return exportRideCard(ctx, rideTitle, summary, avgBpm, maxBpm, hrSparkline, routeHr,
                analytics, null, transparentSticker);
    }

    public static Uri exportRideCard(
            Context ctx,
            String rideTitle,
            FitHrInjector.FitSummary summary,
            int avgBpm,
            int maxBpm,
            int[] hrSparkline,
            int[] routeHr,
            FitHrInjector.RideAnalytics analytics,
            WeatherProtocol.RideWeather weather,
            boolean transparentSticker) throws Exception {
        final int W = 1080;
        final int H = 1350;
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        if (!transparentSticker) {
            drawDarkLiquidGlassBackdrop(c, W, H);
        } else {
            c.drawColor(Color.TRANSPARENT);
        }

        // Frosted inner editorial card frame (subtle frosted backing even in sticker mode for readability over photos)
        Paint cardFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint cardRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF outer = new RectF(56f, 64f, W - 56f, H - 64f);
        cardFill.setShader(new LinearGradient(
                0f, outer.top, 0f, outer.bottom,
                transparentSticker ? Color.parseColor("#880C1018") : Color.parseColor("#BA161B28"),
                transparentSticker ? Color.parseColor("#66080A10") : Color.parseColor("#9C0C0F17"),
                Shader.TileMode.CLAMP));
        cardRim.setStyle(Paint.Style.STROKE);
        cardRim.setStrokeWidth(2.4f);
        cardRim.setShader(new LinearGradient(
                outer.left, outer.top, outer.right * 0.4f, outer.bottom,
                new int[]{Color.parseColor("#66FFFFFF"), Color.parseColor("#18FFFFFF"), Color.parseColor("#30FFFFFF")},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(outer, 52f, 52f, cardFill);
        c.drawRoundRect(outer, 52f, 52f, cardRim);

        // Header: Ride Title + Date
        Paint pTitle = new Paint(Paint.ANTI_ALIAS_FLAG);
        pTitle.setColor(Color.WHITE);
        pTitle.setTextSize(56f);
        pTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        pTitle.setLetterSpacing(-0.025f);
        String title = (rideTitle != null && !rideTitle.trim().isEmpty()) ? rideTitle.trim() : "Cycling Ride";
        if (title.length() > 26) title = title.substring(0, 25) + "…";
        c.drawText(title, 110f, 166f, pTitle);

        Paint pSub = new Paint(Paint.ANTI_ALIAS_FLAG);
        pSub.setColor(Color.parseColor("#B6C0D2"));
        pSub.setTextSize(28f);
        pSub.setFontFeatureSettings("tnum");
        long tsMs = (summary != null && summary.firstTimestampUnixSec > 0L)
                ? summary.firstTimestampUnixSec * 1000L : System.currentTimeMillis();
        String dateStr = new SimpleDateFormat("EEEE, MMM d · HH:mm", Locale.getDefault()).format(new Date(tsMs));
        if (weather != null) {
            dateStr = dateStr + "  ·  " + weather.compactBadge();
        }
        c.drawText(dateStr, 110f, 214f, pSub);

        // Hero Visual Region: GPS Route Map (if available) or Dual HR + Elevation Ribbon
        RectF heroBox = new RectF(108f, 260f, W - 108f, 740f);
        Paint wellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        wellPaint.setColor(Color.parseColor("#6607090F"));
        c.drawRoundRect(heroBox, 36f, 36f, wellPaint);

        if (summary != null && summary.routeLatDeg.length >= 2) {
            int[] rHr = (routeHr != null && routeHr.length == summary.routeLatDeg.length)
                    ? routeHr : summary.routeNativeHr;
            drawRouteTrace(c, heroBox, summary.routeLatDeg, summary.routeLonDeg, summary.routeSpeedKmh, rHr,
                    analytics != null ? analytics.maxHrUsed : FitHrInjector.DEFAULT_MAX_HR);
        } else {
            drawHeroTelemetryRibbon(c, heroBox, hrSparkline,
                    summary != null ? summary.elevationSparklineM : new float[0]);
        }

        // 3x2 Bold Tabular Metrics Grid
        double distKm = summary != null ? (summary.sessionDistanceM / 1000.0) : 0.0;
        double movSec = summary != null ? summary.effectiveMovingSec() : 0.0;
        int ascent = summary != null ? summary.effectiveAscentM() : 0;
        double avgSpd = summary != null ? summary.avgSpeedKmh : 0.0;

        float colW = (W - 216f) / 3f;
        float row1Y = 826f;
        float row2Y = 972f;
        drawMetricBlock(c, 110f, row1Y, "DISTANCE", String.format(Locale.US, "%.2f km", distKm), Color.WHITE);
        drawMetricBlock(c, 110f + colW, row1Y, "MOVING TIME", formatDur(movSec), Color.WHITE);
        drawMetricBlock(c, 110f + colW * 2f, row1Y, "AVG HR",
                avgBpm > 0 ? (avgBpm + " bpm") : "—", LiquidGlass.C_PINK);

        drawMetricBlock(c, 110f, row2Y, "ELEVATION",
                ascent > 0 ? ("+" + ascent + " m") : "—", LiquidGlass.C_ALPINE);
        drawMetricBlock(c, 110f + colW, row2Y, "AVG SPEED",
                avgSpd > 0.5 ? String.format(Locale.US, "%.1f km/h", avgSpd) : "—", Color.WHITE);
        drawMetricBlock(c, 110f + colW * 2f, row2Y, "LOAD",
                (analytics != null && analytics.totalHrSec > 0)
                        ? String.format(Locale.US, "%.0f %s", analytics.trimp, analytics.loadLabel()) : "—",
                LiquidGlass.C_GREEN);

        // Capsule Z1–Z5 HR Zone Distribution Strip
        if (analytics != null && analytics.totalHrSec > 0) {
            drawZoneStrip(c, 110f, 1085f, W - 220f, analytics);
        }

        // Subtle footer credit
        Paint pFoot = new Paint(Paint.ANTI_ALIAS_FLAG);
        pFoot.setColor(Color.parseColor("#8090A8"));
        pFoot.setTextSize(24f);
        pFoot.setLetterSpacing(0.02f);
        c.drawText("XOSS G+ Gen2 · Haylou Watch 4S", 110f, H - 112f, pFoot);
        if (maxBpm > 0) {
            pFoot.setTextAlign(Paint.Align.RIGHT);
            pFoot.setFontFeatureSettings("tnum");
            c.drawText("Peak " + maxBpm + " bpm", W - 110f, H - 112f, pFoot);
        }

        String fn = "ride_card_" + (transparentSticker ? "sticker_" : "glass_") + System.currentTimeMillis() + ".png";
        File outFile = new File(getShareCardsDir(ctx), fn);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 96, fos);
        } finally {
            bmp.recycle();
        }
        pruneOldCards(getShareCardsDir(ctx), 6);
        return MergedFitProvider.uriForShareCard(fn);
    }

    private static void drawDarkLiquidGlassBackdrop(Canvas c, int w, int h) {
        c.drawColor(LiquidGlass.C_BG_OLED);
        Paint orb = new Paint(Paint.ANTI_ALIAS_FLAG);
        orb.setShader(new RadialGradient(w * 0.85f, h * 0.14f, w * 0.85f,
                new int[]{Color.parseColor("#58B83B18"), Color.parseColor("#24B83B18"), Color.TRANSPARENT},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, orb);

        orb.setShader(new RadialGradient(w * 0.14f, h * 0.78f, w * 0.85f,
                new int[]{Color.parseColor("#501E6AA8"), Color.parseColor("#201E6AA8"), Color.TRANSPARENT},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, orb);
    }

    private static void drawRouteTrace(
            Canvas c, RectF box, float[] lats, float[] lons, float[] spds, int[] hrs, int maxHr) {
        int n = lats.length;
        float minLat = Float.POSITIVE_INFINITY, maxLat = Float.NEGATIVE_INFINITY;
        float minLon = Float.POSITIVE_INFINITY, maxLon = Float.NEGATIVE_INFINITY;
        float maxSpd = 22f;
        boolean hasHr = false;
        for (int i = 0; i < n; i++) {
            if (lats[i] < minLat) minLat = lats[i];
            if (lats[i] > maxLat) maxLat = lats[i];
            if (lons[i] < minLon) minLon = lons[i];
            if (lons[i] > maxLon) maxLon = lons[i];
            if (i < spds.length && spds[i] > maxSpd) maxSpd = spds[i];
            if (i < hrs.length && hrs[i] > 0) hasHr = true;
        }
        float midLat = (minLat + maxLat) * 0.5f;
        float lonScale = (float) Math.max(0.2, Math.cos(Math.toRadians(midLat)));
        float spanX = Math.max(1e-5f, (maxLon - minLon) * lonScale);
        float spanY = Math.max(1e-5f, maxLat - minLat);
        float pad = 54f;
        float availW = box.width() - pad * 2f;
        float availH = box.height() - pad * 2f;
        float scale = Math.min(availW / spanX, availH / spanY);
        float offX = box.left + pad + (availW - spanX * scale) * 0.5f;
        float offY = box.top + pad + (availH - spanY * scale) * 0.5f;

        float[] px = new float[n];
        float[] py = new float[n];
        for (int i = 0; i < n; i++) {
            px[i] = offX + ((lons[i] - minLon) * lonScale) * scale;
            py[i] = offY + (maxLat - lats[i]) * scale;
        }

        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeWidth(18f);
        glow.setStrokeCap(Paint.Cap.ROUND);
        glow.setColor(Color.parseColor("#35FF5A1F"));
        for (int i = 1; i < n; i++) {
            c.drawLine(px[i - 1], py[i - 1], px[i], py[i], glow);
        }

        Paint seg = new Paint(Paint.ANTI_ALIAS_FLAG);
        seg.setStyle(Paint.Style.STROKE);
        seg.setStrokeWidth(9f);
        seg.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 1; i < n; i++) {
            int col = hasHr
                    ? RideRouteMapView.hrZoneColor(i < hrs.length ? hrs[i] : 0, maxHr)
                    : RideRouteMapView.speedColor(i < spds.length ? spds[i] : 0f, maxSpd);
            seg.setColor(col);
            c.drawLine(px[i - 1], py[i - 1], px[i], py[i], seg);
        }

        Paint pin = new Paint(Paint.ANTI_ALIAS_FLAG);
        pin.setColor(Color.WHITE);
        c.drawCircle(px[0], py[0], 14f, pin);
        c.drawCircle(px[n - 1], py[n - 1], 14f, pin);
        pin.setColor(LiquidGlass.C_GREEN);
        c.drawCircle(px[0], py[0], 9f, pin);
        pin.setColor(LiquidGlass.C_ACCENT);
        c.drawCircle(px[n - 1], py[n - 1], 9f, pin);
    }

    private static void drawHeroTelemetryRibbon(Canvas c, RectF box, int[] hr, float[] elev) {
        if (hr == null || hr.length < 2) return;
        int lo = 60, hi = 180;
        int min = Integer.MAX_VALUE, max = 0;
        for (int v : hr) {
            if (v > 0) {
                if (v < min) min = v;
                if (v > max) max = v;
            }
        }
        if (max <= 0) return;
        lo = Math.max(40, min - 10);
        hi = Math.min(220, max + 10);
        if (hi - lo < 20) hi = lo + 20;

        float pad = 44f;
        float cw = box.width() - pad * 2f;
        float ch = box.height() - pad * 2f;
        Path lp = new Path();
        Path fp = new Path();
        boolean started = false;
        float firstX = box.left + pad;
        float lastX = firstX;
        for (int i = 0; i < hr.length; i++) {
            if (hr[i] <= 0) continue;
            float x = box.left + pad + (cw * i / (hr.length - 1));
            float norm = (hr[i] - lo) / (float) (hi - lo);
            float y = box.top + pad + ch * (1f - Math.max(0f, Math.min(1f, norm)));
            if (!started) {
                lp.moveTo(x, y);
                fp.moveTo(x, y);
                firstX = x;
                started = true;
            } else {
                lp.lineTo(x, y);
                fp.lineTo(x, y);
            }
            lastX = x;
        }
        if (!started) return;
        fp.lineTo(lastX, box.bottom - pad);
        fp.lineTo(firstX, box.bottom - pad);
        fp.close();

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setShader(new LinearGradient(0f, box.top, 0f, box.bottom,
                Color.parseColor("#55FF4571"), Color.parseColor("#00FF4571"), Shader.TileMode.CLAMP));
        c.drawPath(fp, fill);

        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(7f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setColor(LiquidGlass.C_PINK);
        c.drawPath(lp, stroke);
    }

    private static void drawMetricBlock(Canvas c, float x, float y, String label, String val, int valColor) {
        Paint pLbl = new Paint(Paint.ANTI_ALIAS_FLAG);
        pLbl.setColor(Color.parseColor("#838EA3"));
        pLbl.setTextSize(22f);
        pLbl.setLetterSpacing(0.08f);
        pLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        c.drawText(label, x, y, pLbl);

        Paint pVal = new Paint(Paint.ANTI_ALIAS_FLAG);
        pVal.setColor(valColor);
        pVal.setTextSize(48f);
        pVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        pVal.setFontFeatureSettings("tnum");
        pVal.setLetterSpacing(-0.02f);
        c.drawText(val, x, y + 58f, pVal);
    }

    private static void drawZoneStrip(Canvas c, float left, float top, float width, FitHrInjector.RideAnalytics a) {
        float h = 22f;
        float gap = 8f;
        int active = 0;
        for (int z = 0; z < 5; z++) if (a.zonePct[z] >= 0.5f) active++;
        float usable = Math.max(1f, width - Math.max(0, active - 1) * gap);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF r = new RectF();
        float curX = left;
        for (int z = 0; z < 5; z++) {
            if (a.zonePct[z] < 0.5f) continue;
            float sw = Math.max(12f, usable * (a.zonePct[z] / 100f));
            r.set(curX, top, Math.min(left + width, curX + sw), top + h);
            p.setColor(HrSparklineView.ZONE_COLORS[z]);
            c.drawRoundRect(r, h * 0.5f, h * 0.5f, p);
            curX = r.right + gap;
        }

        Paint lbl = new Paint(Paint.ANTI_ALIAS_FLAG);
        lbl.setTextSize(24f);
        lbl.setTextAlign(Paint.Align.CENTER);
        lbl.setFontFeatureSettings("tnum");
        lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        float colW = width / 5f;
        for (int z = 0; z < 5; z++) {
            int pct = Math.round(a.zonePct[z]);
            lbl.setColor(pct > 0 ? HrSparklineView.ZONE_COLORS[z] : Color.parseColor("#566074"));
            c.drawText(String.format(Locale.US, "Z%d %d%%", z + 1, pct),
                    left + colW * (z + 0.5f), top + h + 40f, lbl);
        }
    }

    private static String formatDur(double sec) {
        int total = Math.max(0, (int) Math.round(sec));
        int hh = total / 3600;
        int mm = (total % 3600) / 60;
        int ss = total % 60;
        return hh > 0
                ? String.format(Locale.US, "%d:%02d:%02d", hh, mm, ss)
                : String.format(Locale.US, "%d:%02d", mm, ss);
    }

    private static void pruneOldCards(File dir, int maxKeep) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= maxKeep) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = maxKeep; i < files.length; i++) {
            files[i].delete();
        }
    }
}
