package com.yingsheng.hayloufun.hr;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Local Bike Maintenance & Component Odometer tracker:
 *   - Seeds common wear components (Chain Wax 300 km, Brake Pads 2,000 km, Chain Wear 3,000 km, Tires 4,000 km)
 *   - Automatically accumulates unique ride distance once per merged/saved ride filename
 *   - Fires a one-time service-due notification when a component crosses >= 100% of its interval
 *   - Supports 1-tap Reset, interval/odometer editing, adding custom parts, and deleting parts.
 */
public final class MaintenanceStore {

    private static final String PREFS = "bike_maintenance_v1";
    private static final String K_ITEMS = "components_json";
    private static final String K_SEEN_RIDES = "seen_ride_names";
    private static final String K_ALERTED_IDS = "alerted_component_ids";
    private static final int NOTIF_ID_MAINT_BASE = 4700;

    public static final class ComponentItem {
        public final String id;
        public final String name;
        public double currentKm;
        public double intervalKm;
        public long lastResetMs;

        public ComponentItem(String id, String name, double currentKm, double intervalKm, long lastResetMs) {
            this.id = id;
            this.name = name;
            this.currentKm = Math.max(0.0, currentKm);
            this.intervalKm = Math.max(10.0, intervalKm);
            this.lastResetMs = lastResetMs;
        }

        public double progressRatio() {
            return intervalKm > 0.0 ? (currentKm / intervalKm) : 0.0;
        }

        public int percentUsed() {
            return (int) Math.round(progressRatio() * 100.0);
        }

        public double remainingKm() {
            return intervalKm - currentKm;
        }

        public boolean isDue() {
            return currentKm >= intervalKm;
        }

        public boolean isWarning() {
            return !isDue() && progressRatio() >= 0.80;
        }
    }

    private MaintenanceStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized List<ComponentItem> loadAll(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String raw = p.getString(K_ITEMS, "");
        List<ComponentItem> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            out = buildDefaults();
            saveAll(ctx, out);
            return out;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                if (id.isEmpty() || name.isEmpty()) continue;
                out.add(new ComponentItem(
                        id,
                        name,
                        o.optDouble("cur", 0.0),
                        o.optDouble("int", 1000.0),
                        o.optLong("rst", 0L)));
            }
        } catch (Throwable ignored) {}
        if (out.isEmpty()) {
            out = buildDefaults();
            saveAll(ctx, out);
        }
        return out;
    }

    private static List<ComponentItem> buildDefaults() {
        long now = System.currentTimeMillis();
        List<ComponentItem> list = new ArrayList<>();
        list.add(new ComponentItem("chain_wax", "Chain Wax", 0.0, 300.0, now));
        list.add(new ComponentItem("brake_pads", "Brake Pads", 0.0, 2000.0, now));
        list.add(new ComponentItem("chain_wear", "Chain Wear", 0.0, 3000.0, now));
        list.add(new ComponentItem("tires", "Tires", 0.0, 4000.0, now));
        return list;
    }

    /**
     * Adds ride distance to all tracked components at most once per unique ride filename.
     * Fires a one-time notification if any component crosses its service interval.
     */
    public static synchronized void recordRideKmOnce(Context ctx, String rideFileName, double distKm) {
        if (rideFileName == null || rideFileName.trim().isEmpty() || distKm <= 0.05 || distKm > 2000.0) {
            return;
        }
        String key = XossSyncStore.sanitizeFileName(rideFileName);
        SharedPreferences p = prefs(ctx);
        Set<String> seen = new HashSet<>(p.getStringSet(K_SEEN_RIDES, new HashSet<>()));
        if (seen.contains(key)) {
            return;
        }
        seen.add(key);

        List<ComponentItem> items = loadAll(ctx);
        Set<String> alerted = new HashSet<>(p.getStringSet(K_ALERTED_IDS, new HashSet<>()));
        List<ComponentItem> newlyDue = new ArrayList<>();

        for (ComponentItem item : items) {
            item.currentKm += distKm;
            if (item.isDue() && !alerted.contains(item.id)) {
                alerted.add(item.id);
                newlyDue.add(item);
            }
        }

        saveAll(ctx, items);
        p.edit()
                .putStringSet(K_SEEN_RIDES, seen)
                .putStringSet(K_ALERTED_IDS, alerted)
                .apply();

        for (ComponentItem due : newlyDue) {
            postServiceDueNotification(ctx, due);
        }
    }

    public static synchronized void resetComponent(Context ctx, String id) {
        List<ComponentItem> items = loadAll(ctx);
        long now = System.currentTimeMillis();
        for (ComponentItem item : items) {
            if (item.id.equals(id)) {
                item.currentKm = 0.0;
                item.lastResetMs = now;
                break;
            }
        }
        saveAll(ctx, items);
        clearAlertFlag(ctx, id);
    }

    public static synchronized void updateComponent(
            Context ctx, String id, String newName, double newCurrentKm, double newIntervalKm) {
        List<ComponentItem> items = loadAll(ctx);
        boolean clearedAlert = false;
        for (int i = 0; i < items.size(); i++) {
            ComponentItem item = items.get(i);
            if (item.id.equals(id)) {
                String cleanName = (newName != null && !newName.trim().isEmpty()) ? newName.trim() : item.name;
                double cKm = Math.max(0.0, newCurrentKm);
                double iKm = Math.max(10.0, newIntervalKm);
                items.set(i, new ComponentItem(item.id, cleanName, cKm, iKm, item.lastResetMs));
                if (cKm < iKm) clearedAlert = true;
                break;
            }
        }
        saveAll(ctx, items);
        if (clearedAlert) clearAlertFlag(ctx, id);
    }

    public static synchronized void addComponent(Context ctx, String name, double intervalKm) {
        if (name == null || name.trim().isEmpty()) return;
        List<ComponentItem> items = loadAll(ctx);
        String id = "part_" + System.currentTimeMillis();
        items.add(new ComponentItem(id, name.trim(), 0.0, Math.max(10.0, intervalKm), System.currentTimeMillis()));
        saveAll(ctx, items);
    }

    public static synchronized void deleteComponent(Context ctx, String id) {
        List<ComponentItem> items = loadAll(ctx);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).id.equals(id)) {
                items.remove(i);
                break;
            }
        }
        saveAll(ctx, items);
        clearAlertFlag(ctx, id);
    }

    public static int countDue(Context ctx) {
        int due = 0;
        for (ComponentItem item : loadAll(ctx)) {
            if (item.isDue()) due++;
        }
        return due;
    }

    private static void clearAlertFlag(Context ctx, String id) {
        SharedPreferences p = prefs(ctx);
        Set<String> alerted = new HashSet<>(p.getStringSet(K_ALERTED_IDS, new HashSet<>()));
        if (alerted.remove(id)) {
            p.edit().putStringSet(K_ALERTED_IDS, alerted).apply();
        }
    }

    private static void saveAll(Context ctx, List<ComponentItem> items) {
        try {
            JSONArray arr = new JSONArray();
            for (ComponentItem it : items) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("name", it.name);
                o.put("cur", it.currentKm);
                o.put("int", it.intervalKm);
                o.put("rst", it.lastResetMs);
                arr.put(o);
            }
            prefs(ctx).edit().putString(K_ITEMS, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static void postServiceDueNotification(Context ctx, ComponentItem item) {
        try {
            XossSyncStore.ensureNotificationChannels(ctx);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent open = new Intent(ctx, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int notifId = NOTIF_ID_MAINT_BASE + (Math.abs(item.id.hashCode()) % 200);
            PendingIntent pi = PendingIntent.getActivity(
                    ctx, notifId, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, XossSyncStore.CHANNEL_READY)
                    : new Notification.Builder(ctx);
            String body = String.format(Locale.US,
                    "%.0f / %.0f km reached — open Cloud → Maintenance to reset after servicing.",
                    item.currentKm, item.intervalKm);
            b.setSmallIcon(android.R.drawable.ic_menu_manage)
                    .setContentTitle("Bike Service Due: " + item.name)
                    .setContentText(body)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(notifId, b.build());
        } catch (Throwable ignored) {}
    }
}
