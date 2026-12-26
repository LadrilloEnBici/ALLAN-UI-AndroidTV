package com.auratv.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight, zero-API-key live data service:
 * 1) Real weather via IP geolocation + Open-Meteo
 * 2) Real trending Movies & Series slides via Stremio Cinemeta
 */
public class LiveFeedService {

    private static final String PREFS = "allan_ui_cache";

    public static class WeatherData {
        public String city = "";
        public int tempC = Integer.MIN_VALUE;
        public int feelsLikeC = Integer.MIN_VALUE;
        public int maxC = Integer.MIN_VALUE;
        public int minC = Integer.MIN_VALUE;
        public String condition = "Actualizando clima...";
        public String glyph = "⛅";
        public boolean valid = false;
    }

    public static class ShowSlide {
        public String id;
        public String type; // "movie" or "series"
        public String badge;
        public String title;
        public String subtitle;
        public String metaLine;
        public String backdropUrl;
        public Bitmap backdropBitmap;
        public int accentColor = Color.parseColor("#6E56CF");
        public String targetPackage = "com.stremio.one";
    }

    public static WeatherData loadCachedWeather(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        WeatherData w = new WeatherData();
        if (sp.getBoolean("w_valid", false)) {
            w.city = sp.getString("w_city", "");
            w.tempC = sp.getInt("w_temp", 20);
            w.feelsLikeC = sp.getInt("w_feels", 20);
            w.maxC = sp.getInt("w_max", 24);
            w.minC = sp.getInt("w_min", 15);
            w.condition = sp.getString("w_cond", "");
            w.glyph = sp.getString("w_glyph", "⛅");
            w.valid = true;
        }
        return w;
    }

    public static WeatherData fetchLiveWeather(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        double lat = Double.longBitsToDouble(sp.getLong("geo_lat", Double.doubleToLongBits(Double.NaN)));
        double lon = Double.longBitsToDouble(sp.getLong("geo_lon", Double.doubleToLongBits(Double.NaN)));
        String city = sp.getString("geo_city", "");

        if (Double.isNaN(lat) || Double.isNaN(lon) || city.isEmpty()) {
            try {
                String geoJson = httpGetString("https://ipwho.is/", 4000, 5000);
                JSONObject g = new JSONObject(geoJson);
                if (g.optBoolean("success", false)) {
                    lat = g.optDouble("latitude", Double.NaN);
                    lon = g.optDouble("longitude", Double.NaN);
                    city = g.optString("city", "");
                }
            } catch (Exception ignored) {}

            if (Double.isNaN(lat) || Double.isNaN(lon)) {
                try {
                    String geoJson = httpGetString("http://ip-api.com/json/?fields=city,lat,lon", 4000, 5000);
                    JSONObject g = new JSONObject(geoJson);
                    lat = g.optDouble("lat", Double.NaN);
                    lon = g.optDouble("lon", Double.NaN);
                    city = g.optString("city", "");
                } catch (Exception ignored) {}
            }

            if (!Double.isNaN(lat) && !Double.isNaN(lon)) {
                sp.edit()
                        .putLong("geo_lat", Double.doubleToLongBits(lat))
                        .putLong("geo_lon", Double.doubleToLongBits(lon))
                        .putString("geo_city", city)
                        .apply();
            }
        }

        if (Double.isNaN(lat) || Double.isNaN(lon)) {
            return loadCachedWeather(ctx);
        }

        try {
            String url = String.format(
                    java.util.Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,apparent_temperature,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1",
                    lat, lon
            );
            String json = httpGetString(url, 4500, 5500);
            JSONObject root = new JSONObject(json);
            JSONObject cur = root.getJSONObject("current");
            JSONObject daily = root.optJSONObject("daily");

            WeatherData w = new WeatherData();
            w.city = city.isEmpty() ? "Tu ubicacion" : city;
            w.tempC = (int) Math.round(cur.optDouble("temperature_2m", 20.0));
            w.feelsLikeC = (int) Math.round(cur.optDouble("apparent_temperature", w.tempC));
            int code = cur.optInt("weather_code", 0);
            boolean isDay = cur.optInt("is_day", 1) == 1;
            String[] desc = describeWmoCode(code, isDay);
            w.glyph = desc[0];
            w.condition = desc[1];

            if (daily != null) {
                JSONArray maxArr = daily.optJSONArray("temperature_2m_max");
                JSONArray minArr = daily.optJSONArray("temperature_2m_min");
                if (maxArr != null && maxArr.length() > 0) w.maxC = (int) Math.round(maxArr.optDouble(0, w.tempC));
                if (minArr != null && minArr.length() > 0) w.minC = (int) Math.round(minArr.optDouble(0, w.tempC));
            }
            w.valid = true;

            sp.edit()
                    .putBoolean("w_valid", true)
                    .putString("w_city", w.city)
                    .putInt("w_temp", w.tempC)
                    .putInt("w_feels", w.feelsLikeC)
                    .putInt("w_max", w.maxC)
                    .putInt("w_min", w.minC)
                    .putString("w_cond", w.condition)
                    .putString("w_glyph", w.glyph)
                    .apply();

            return w;
        } catch (Exception e) {
            return loadCachedWeather(ctx);
        }
    }

    public static List<ShowSlide> fetchFeaturedSlides() {
        List<ShowSlide> movies = fetchCinemetaList(
                "https://v3-cinemeta.strem.io/catalog/movie/top.json", "movie", 5);
        List<ShowSlide> series = fetchCinemetaList(
                "https://v3-cinemeta.strem.io/catalog/series/top.json", "series", 5);

        List<ShowSlide> mixed = new ArrayList<>();
        int max = Math.max(movies.size(), series.size());
        for (int i = 0; i < max && mixed.size() < 8; i++) {
            if (i < movies.size()) mixed.add(movies.get(i));
            if (i < series.size() && mixed.size() < 8) mixed.add(series.get(i));
        }

        // Download compact RGB_565 widescreen backdrops (560x315 keeps RAM ultra-low on 1.7 GB projectors)
        for (ShowSlide s : mixed) {
            if (s.backdropUrl != null && !s.backdropUrl.isEmpty()) {
                Bitmap bmp = downloadScaledBackdrop(s.backdropUrl, 560, 315);
                if (bmp != null) {
                    s.backdropBitmap = bmp;
                    s.accentColor = sampleBackdropAccent(bmp);
                }
            }
        }
        return mixed;
    }

    private static List<ShowSlide> fetchCinemetaList(String urlStr, String type, int limit) {
        List<ShowSlide> out = new ArrayList<>();
        try {
            String raw = httpGetString(urlStr, 5000, 6500);
            JSONObject root = new JSONObject(raw);
            JSONArray metas = root.optJSONArray("metas");
            if (metas == null) return out;

            for (int i = 0; i < metas.length() && out.size() < limit; i++) {
                JSONObject m = metas.optJSONObject(i);
                if (m == null) continue;
                String id = m.optString("id", "");
                String name = m.optString("name", "");
                String bg = m.optString("background", "");
                if (bg.isEmpty()) bg = m.optString("poster", "");
                if (name.isEmpty() || bg.isEmpty()) continue;

                ShowSlide s = new ShowSlide();
                s.id = id;
                s.type = type;
                s.title = name;
                s.backdropUrl = bg;

                String rating = m.optString("imdbRating", "");
                String year = m.optString("releaseInfo", "");
                StringBuilder badgeSb = new StringBuilder();
                badgeSb.append(type.equals("series") ? "SERIE DESTACADA" : "PELICULA DESTACADA");
                if (!rating.isEmpty()) badgeSb.append("  •  ★ ").append(rating);
                s.badge = badgeSb.toString();

                StringBuilder metaSb = new StringBuilder();
                if (!year.isEmpty()) metaSb.append(year);
                JSONArray genres = m.optJSONArray("genres");
                if (genres != null && genres.length() > 0) {
                    for (int g = 0; g < Math.min(2, genres.length()); g++) {
                        String gn = genres.optString(g, "");
                        if (!gn.isEmpty()) {
                            if (metaSb.length() > 0) metaSb.append("  •  ");
                            metaSb.append(gn);
                        }
                    }
                }
                s.metaLine = metaSb.length() > 0 ? metaSb.toString() : "Tendencia en Stremio";

                String desc = m.optString("description", "").replace("\n", " ").trim();
                s.subtitle = desc.isEmpty() ? "Pulsa OK para ver detalles y reproducir en Stremio" : desc;
                out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static Bitmap downloadScaledBackdrop(String urlStr, int reqW, int reqH) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(6500);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "ALLAN-UI/2.0");
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return null;

            byte[] bytes = readAllBytes(conn.getInputStream(), 2 * 1024 * 1024);
            if (bytes == null || bytes.length == 0) return null;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while ((bounds.outWidth / sample) > reqW * 2 && (bounds.outHeight / sample) > reqH * 2) {
                sample *= 2;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (decoded == null) return null;

            if (decoded.getWidth() > reqW) {
                int targetH = Math.max(1, Math.round(decoded.getHeight() * (reqW / (float) decoded.getWidth())));
                Bitmap scaled = Bitmap.createScaledBitmap(decoded, reqW, targetH, true);
                if (scaled != decoded) decoded.recycle();
                return scaled;
            }
            return decoded;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static int sampleBackdropAccent(Bitmap bmp) {
        try {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            long r = 0, g = 0, b = 0, cnt = 0;
            float[] hsv = new float[3];
            for (int y = h / 6; y < (h * 5) / 6; y += Math.max(1, h / 10)) {
                for (int x = w / 6; x < (w * 5) / 6; x += Math.max(1, w / 10)) {
                    int px = bmp.getPixel(x, y);
                    Color.colorToHSV(px, hsv);
                    if (hsv[1] > 0.25f && hsv[2] > 0.22f) {
                        r += Color.red(px);
                        g += Color.green(px);
                        b += Color.blue(px);
                        cnt++;
                    }
                }
            }
            if (cnt > 0) return Color.rgb((int) (r / cnt), (int) (g / cnt), (int) (b / cnt));
        } catch (Exception ignored) {}
        return Color.parseColor("#6E56CF");
    }

    private static String[] describeWmoCode(int code, boolean isDay) {
        if (code == 0) return new String[] { isDay ? "☀" : "🌙", "Despejado" };
        if (code == 1 || code == 2) return new String[] { isDay ? "⛅" : "☁", "Parcialmente nublado" };
        if (code == 3) return new String[] { "☁", "Nublado" };
        if (code == 45 || code == 48) return new String[] { "🌫", "Niebla" };
        if (code >= 51 && code <= 57) return new String[] { "🌦", "Llovizna" };
        if (code >= 61 && code <= 67) return new String[] { "🌧", "Lluvia" };
        if (code >= 71 && code <= 77) return new String[] { "❄", "Nieve" };
        if (code >= 80 && code <= 82) return new String[] { "🌧", "Chaparrones" };
        if (code >= 95) return new String[] { "⛈", "Tormenta" };
        return new String[] { isDay ? "⛅" : "☁", "Variable" };
    }

    private static String httpGetString(String urlStr, int connectMs, int readMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "ALLAN-UI/2.0");
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) {
                throw new Exception("HTTP " + conn.getResponseCode());
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAllBytes(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) return null;
            out.write(buf, 0, n);
        }
        is.close();
        return out.toByteArray();
    }
}
