package com.auratv.launcher;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Local HTTP client for Stremio's internal streaming server (127.0.0.1:11470).
 */
public class StremioTurboClient {

    public static final String BASE_URL = "http://127.0.0.1:11470";

    public static class Snapshot {
        public String serverVersion = "";
        public int btMaxConnections = -1;
        public long btDownloadSpeedSoftLimit = -1;
        public long btDownloadSpeedHardLimit = -1;
        public int btMinPeersForStable = -1;
        public int btHandshakeTimeout = -1;
        public int btRequestTimeout = -1;
        public long cacheSize = -1;

        public String softStr() {
            if (btDownloadSpeedSoftLimit < 0) return "--";
            return String.format("%.1f MB/s", btDownloadSpeedSoftLimit / 1048576.0);
        }

        public String hardStr() {
            if (btDownloadSpeedHardLimit < 0) return "--";
            double mbps = (btDownloadSpeedHardLimit * 8.0) / 1000000.0;
            return String.format("%.1f MB/s (%.0f Mbps)", btDownloadSpeedHardLimit / 1048576.0, mbps);
        }

        public String cacheStr() {
            if (cacheSize < 0) return "--";
            if (cacheSize == 0) return "0 GB";
            return String.format("%.1f GB", cacheSize / 1073741824.0);
        }

        public boolean matches(int conns, long soft, long hard) {
            return btMaxConnections == conns
                    && btDownloadSpeedSoftLimit == soft
                    && btDownloadSpeedHardLimit == hard;
        }
    }

    public static class LiveStats {
        public int activeTorrents = 0;
        public double downloadMBps = 0.0;
        public int connectedPeers = 0;
    }

    public static Snapshot fetchSettings() throws Exception {
        String body = httpGet(BASE_URL + "/settings", 2000, 3000);
        JSONObject root = new JSONObject(body);
        JSONObject vals = root.has("values") && root.optJSONObject("values") != null
                ? root.getJSONObject("values")
                : root;

        Snapshot s = new Snapshot();
        s.serverVersion = vals.optString("serverVersion", root.optString("serverVersion", ""));
        s.btMaxConnections = vals.optInt("btMaxConnections", -1);
        s.btDownloadSpeedSoftLimit = vals.optLong("btDownloadSpeedSoftLimit", -1);
        s.btDownloadSpeedHardLimit = vals.optLong("btDownloadSpeedHardLimit", -1);
        s.btMinPeersForStable = vals.optInt("btMinPeersForStable", -1);
        s.btHandshakeTimeout = vals.optInt("btHandshakeTimeout", -1);
        s.btRequestTimeout = vals.optInt("btRequestTimeout", -1);
        s.cacheSize = vals.optLong("cacheSize", -1);
        return s;
    }

    public static LiveStats fetchLiveStats() {
        LiveStats st = new LiveStats();
        try {
            String body = httpGet(BASE_URL + "/stats.json", 1200, 1800);
            JSONObject root = new JSONObject(body);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                JSONObject item = root.optJSONObject(keys.next());
                if (item == null) continue;
                st.activeTorrents++;
                st.downloadMBps += item.optDouble("downloadSpeed", 0.0) / 1048576.0;
                st.connectedPeers += item.optInt("peers", 0);
            }
        } catch (Exception ignored) {}
        return st;
    }

    public static Snapshot applySettings(
            int maxConnections,
            long softLimitBytes,
            long hardLimitBytes,
            int minPeers,
            int handshakeTimeout,
            int requestTimeout,
            long cacheSizeBytes
    ) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("btMaxConnections", maxConnections);
        payload.put("btDownloadSpeedSoftLimit", softLimitBytes);
        payload.put("btDownloadSpeedHardLimit", hardLimitBytes);
        payload.put("btMinPeersForStable", minPeers);
        payload.put("btHandshakeTimeout", handshakeTimeout);
        payload.put("btRequestTimeout", requestTimeout);
        if (cacheSizeBytes >= 0) {
            payload.put("cacheSize", cacheSizeBytes);
        }

        byte[] data = payload.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(BASE_URL + "/settings").openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setFixedLengthStreamingMode(data.length);

            OutputStream os = conn.getOutputStream();
            os.write(data);
            os.flush();
            os.close();

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code);
            }
            try {
                readStream(conn.getInputStream());
            } catch (Exception ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return fetchSettings();
    }

    private static String httpGet(String urlStr, int connectMs, int readMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            return readStream(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }
}
