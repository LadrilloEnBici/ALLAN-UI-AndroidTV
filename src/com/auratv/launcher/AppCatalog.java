package com.auratv.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Discovers installed Android TV + sideloaded apps, extracts banners/icons and
 * refined cinema accent colors, and maintains user Favorites.
 */
public class AppCatalog {

    private static final String PREFS = "aura_tv_prefs";
    private static final String KEY_FAVORITES = "favorite_packages_csv";

    public static class AppItem {
        public String packageName;
        public String label;
        public String category;
        public String subtitle;
        public int accentColor;
        public Drawable banner;
        public Drawable icon;
        public boolean isLeanback;
        public boolean isFavorite;
        public int priority;
    }

    private static class CuratedMeta {
        final String category;
        final String subtitle;
        final int accentColor;
        final int priority;

        CuratedMeta(String category, String subtitle, String hexColor, int priority) {
            this.category = category;
            this.subtitle = subtitle;
            this.accentColor = Color.parseColor(hexColor);
            this.priority = priority;
        }
    }

    private static final Map<String, CuratedMeta> CURATED = new HashMap<>();
    private static final List<String> DEFAULT_FAVORITES = Arrays.asList(
            "com.stremio.one",
            "com.plexapp.android",
            "com.google.android.youtube.tv",
            "com.crunchyroll.crunchyroid",
            "com.amazon.amazonvideo.livingroom",
            "com.valvesoftware.steamlink",
            "org.videolan.vlc",
            "com.stremioturbo.unlocker"
    );

    static {
        CURATED.put("com.stremio.one", new CuratedMeta("CINE & SERIES", "Streaming 4K HDR en pantalla grande", "#7B5BF2", 1));
        CURATED.put("com.stremioturbo.unlocker", new CuratedMeta("RENDIMIENTO", "Optimizador P2P y Guardian anti-cortes para Stremio", "#00B4D8", 2));
        CURATED.put("com.plexapp.android", new CuratedMeta("BIBLIOTECA", "Tu servidor multimedia personal en alta calidad", "#E5A00D", 3));
        CURATED.put("com.google.android.youtube.tv", new CuratedMeta("VIDEO", "Canales, musica y contenido 4K sin limites", "#E63946", 4));
        CURATED.put("com.crunchyroll.crunchyroid", new CuratedMeta("ANIME", "Estrenos y catalogo completo en HD", "#F47521", 5));
        CURATED.put("com.amazon.amazonvideo.livingroom", new CuratedMeta("CINE & SERIES", "Peliculas, originales y estrenos en HDR", "#00A8E1", 6));
        CURATED.put("com.netflix.ninja", new CuratedMeta("CINE & SERIES", "Series, documentales y cine original", "#E50914", 7));
        CURATED.put("com.disney.disneyplus", new CuratedMeta("CINE & SERIES", "Disney, Pixar, Marvel y Star Wars", "#1B6EF3", 8));
        CURATED.put("uy.com.antel.androidtv.veratv", new CuratedMeta("TV EN VIVO", "Canales nacionales, deportes y eventos", "#2563EB", 9));
        CURATED.put("com.kick.mobile", new CuratedMeta("LIVE STREAM", "Transmisiones en vivo y gaming", "#34D399", 10));
        CURATED.put("com.valvesoftware.steamlink", new CuratedMeta("GAMING", "Juega tu biblioteca de PC por red local", "#3B82F6", 11));
        CURATED.put("com.gamepadbridge.tv", new CuratedMeta("GAMING", "Puente de mandos y controles para el proyector", "#6366F1", 12));
        CURATED.put("org.videolan.vlc", new CuratedMeta("REPRODUCTOR", "Reproduccion universal de archivos locales y red", "#F97316", 13));
        CURATED.put("com.brouken.player", new CuratedMeta("REPRODUCTOR", "Reproductor minimalista ultra ligero", "#14B8A6", 14));
        CURATED.put("com.google.android.youtube.tvmusic", new CuratedMeta("MUSICA", "Playlists, albumes y conciertos", "#EC4899", 15));
        CURATED.put("com.spotify.tv.android", new CuratedMeta("MUSICA", "Musica y podcasts en sonido envolvente", "#1DB954", 16));
        CURATED.put("com.esaba.downloader", new CuratedMeta("UTILIDADES", "Descarga directa de archivos y APKs", "#F59E0B", 20));
        CURATED.put("com.alphainventor.filemanager", new CuratedMeta("UTILIDADES", "Explorador de archivos local y red", "#F59E0B", 21));
        CURATED.put("com.tcl.browser", new CuratedMeta("WEB", "Navegador web adaptado para pantalla grande", "#38BDF8", 22));
        CURATED.put("com.boost.airplay.receiver", new CuratedMeta("CASTING", "Receptor AirPlay y proyeccion inalambrica", "#818CF8", 23));
        CURATED.put("com.nbcast.wirelessscreen", new CuratedMeta("CASTING", "Pantalla inalambrica y duplicacion", "#60A5FA", 24));
        CURATED.put("eu.darken.sdmse", new CuratedMeta("SISTEMA", "Limpieza profunda y mantenimiento", "#22C55E", 25));
    }

    private static final Set<String> EXCLUDED_PACKAGES = new HashSet<>(Arrays.asList(
            "com.auratv.launcher",
            "com.google.android.tvlauncher",
            "com.klevico.monet",
            "com.android.tv.settings"
    ));

    public static List<AppItem> loadAllApps(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Set<String> favSet = loadFavoriteSet(ctx);
        Map<String, AppItem> map = new LinkedHashMap<>();

        // 1. Query native Android TV Leanback apps first (highest quality banners)
        Intent leanbackIntent = new Intent(Intent.ACTION_MAIN, null);
        leanbackIntent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> leanbackList = pm.queryIntentActivities(leanbackIntent, 0);
        for (ResolveInfo ri : leanbackList) {
            addResolveInfo(pm, ri, true, favSet, map);
        }

        // 2. Also include sideloaded standard Android apps
        Intent normalIntent = new Intent(Intent.ACTION_MAIN, null);
        normalIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> normalList = pm.queryIntentActivities(normalIntent, 0);
        for (ResolveInfo ri : normalList) {
            addResolveInfo(pm, ri, false, favSet, map);
        }

        List<AppItem> items = new ArrayList<>(map.values());
        Collections.sort(items, (a, b) -> {
            if (a.priority != b.priority) return Integer.compare(a.priority, b.priority);
            return a.label.compareToIgnoreCase(b.label);
        });
        return items;
    }

    private static void addResolveInfo(
            PackageManager pm,
            ResolveInfo ri,
            boolean isLeanback,
            Set<String> favSet,
            Map<String, AppItem> map
    ) {
        if (ri == null || ri.activityInfo == null) return;
        String pkg = ri.activityInfo.packageName;
        if (pkg == null || EXCLUDED_PACKAGES.contains(pkg)) return;

        // If already added via Leanback, keep it
        if (map.containsKey(pkg)) return;

        AppItem item = new AppItem();
        item.packageName = pkg;
        item.isLeanback = isLeanback;
        CharSequence lbl = ri.loadLabel(pm);
        item.label = (lbl != null && lbl.length() > 0) ? lbl.toString().trim() : pkg;

        // Load high-res TV banner if present
        Drawable banner = null;
        try {
            banner = ri.activityInfo.loadBanner(pm);
            if (banner == null) {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                banner = ai.loadBanner(pm);
            }
        } catch (Exception ignored) {}
        item.banner = banner;

        // Load app icon
        try {
            item.icon = ri.loadIcon(pm);
        } catch (Exception ignored) {}

        CuratedMeta meta = CURATED.get(pkg);
        if (meta != null) {
            item.category = meta.category;
            item.subtitle = meta.subtitle;
            item.accentColor = meta.accentColor;
            item.priority = meta.priority;
        } else {
            item.category = isLeanback ? "APLICACION TV" : "APLICACION";
            item.subtitle = "Pulsa OK para abrir en pantalla completa";
            item.accentColor = extractDominantColor(item.banner != null ? item.banner : item.icon);
            item.priority = isLeanback ? 50 : 80;
        }

        item.isFavorite = favSet.contains(pkg);
        map.put(pkg, item);
    }

    public static Set<String> loadFavoriteSet(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sp.contains(KEY_FAVORITES)) {
            return new LinkedHashSet<>(DEFAULT_FAVORITES);
        }
        String csv = sp.getString(KEY_FAVORITES, "");
        Set<String> set = new LinkedHashSet<>();
        if (csv != null && !csv.isEmpty()) {
            for (String s : csv.split(",")) {
                String trimmed = s.trim();
                if (!trimmed.isEmpty()) set.add(trimmed);
            }
        }
        return set;
    }

    public static boolean toggleFavorite(Context ctx, String packageName) {
        Set<String> set = loadFavoriteSet(ctx);
        boolean nowFav;
        if (set.contains(packageName)) {
            set.remove(packageName);
            nowFav = false;
        } else {
            set.add(packageName);
            nowFav = true;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(p);
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_FAVORITES, sb.toString())
                .apply();
        return nowFav;
    }

    public static Intent getLaunchIntent(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        Intent leanback = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (leanback != null) return leanback;
        return pm.getLaunchIntentForPackage(pkg);
    }

    // Fast, tiny 12x12 downsample to extract a tasteful accent color without heavy memory allocation
    private static int extractDominantColor(Drawable drawable) {
        if (drawable == null) return Color.parseColor("#6E56CF");
        try {
            Bitmap bmp;
            if (drawable instanceof BitmapDrawable && ((BitmapDrawable) drawable).getBitmap() != null) {
                Bitmap src = ((BitmapDrawable) drawable).getBitmap();
                bmp = Bitmap.createScaledBitmap(src, 12, 12, true);
            } else {
                bmp = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                drawable.setBounds(0, 0, 12, 12);
                drawable.draw(c);
            }

            long rSum = 0, gSum = 0, bSum = 0, count = 0;
            float[] hsv = new float[3];
            for (int y = 0; y < bmp.getHeight(); y++) {
                for (int x = 0; x < bmp.getWidth(); x++) {
                    int px = bmp.getPixel(x, y);
                    if (Color.alpha(px) < 180) continue;
                    Color.colorToHSV(px, hsv);
                    // Prefer colorful pixels over pure white/black backgrounds
                    if (hsv[1] > 0.22f && hsv[2] > 0.20f) {
                        rSum += Color.red(px);
                        gSum += Color.green(px);
                        bSum += Color.blue(px);
                        count++;
                    }
                }
            }
            bmp.recycle();

            if (count > 0) {
                return Color.rgb((int) (rSum / count), (int) (gSum / count), (int) (bSum / count));
            }
        } catch (Exception ignored) {}
        return Color.parseColor("#5B7CFA");
    }
}
