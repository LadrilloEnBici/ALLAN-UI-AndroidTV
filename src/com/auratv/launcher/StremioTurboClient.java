package com.auratv.launcher;

import org.json.JSONArray;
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
 * Accurately resolves the actively playing episode in multi-file season packs
 * using selections[] priority>=1 + exact pieceLength alignment.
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

        public boolean matches(int conns, long soft, long hard, int minPeers, int hsMs, int reqMs, long cache) {
            return btMaxConnections == conns
                    && btDownloadSpeedSoftLimit == soft
                    && btDownloadSpeedHardLimit == hard
                    && btMinPeersForStable == minPeers
                    && btHandshakeTimeout == hsMs
                    && btRequestTimeout == reqMs
                    && (cache < 0 || cacheSize == cache);
        }
    }

    public static class ActiveStream {
        public String infoHash = "";
        public int fileIdx = -1; // -1 means unknown (never guess blindly in multi-file packs!)
        public String streamName = "";
        public long streamLen = 0;
        public long fileOffsetInTorrent = 0;
        public long pieceLength = 0;
        public long activePlayByte = 0;
        public long bufferedAheadBytes = 0;
        public long downloaded = 0;
        public double downloadMBps = 0.0;
        public int peers = 0;
        public int unchoked = 0;
    }

    public static class LiveStats {
        public int activeTorrents = 0;
        public double downloadMBps = 0.0;
        public int connectedPeers = 0;
        public int unchokedPeers = 0;
        public ActiveStream primaryStream = null;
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
                String hash = keys.next();
                JSONObject item = root.optJSONObject(hash);
                if (item == null) continue;

                st.activeTorrents++;
                double spd = item.optDouble("downloadSpeed", 0.0) / 1048576.0;
                int peers = item.optInt("peers", 0);
                int unchoked = item.optInt("unchoked", 0);
                st.downloadMBps += spd;
                st.connectedPeers += peers;
                st.unchokedPeers += unchoked;

                ActiveStream as = parseActiveStream(hash, item);
                if (st.primaryStream == null || (as.fileIdx >= 0 && st.primaryStream.fileIdx < 0)
                        || as.downloadMBps > st.primaryStream.downloadMBps) {
                    st.primaryStream = as;
                }
            }
        } catch (Exception ignored) {}
        return st;
    }

    private static ActiveStream parseActiveStream(String hash, JSONObject item) {
        ActiveStream as = new ActiveStream();
        as.infoHash = hash;
        as.streamName = item.optString("streamName", item.optString("name", ""));
        as.downloaded = item.optLong("downloaded", 0L);
        as.downloadMBps = item.optDouble("downloadSpeed", 0.0) / 1048576.0;
        as.peers = item.optInt("peers", 0);
        as.unchoked = item.optInt("unchoked", 0);

        JSONArray files = item.optJSONArray("files");
        JSONArray selections = item.optJSONArray("selections");

        // Find the active player's priority>=1 selection (never touch priority==0!)
        JSONObject activeSel = null;
        if (selections != null) {
            int bestPrio = 0;
            for (int i = 0; i < selections.length(); i++) {
                JSONObject sel = selections.optJSONObject(i);
                if (sel == null) continue;
                int prio = sel.optInt("priority", 0);
                if (prio > bestPrio) {
                    bestPrio = prio;
                    activeSel = sel;
                }
            }
        }

        if (files == null || files.length() == 0) {
            return as;
        }

        // Single-file torrent (movie) -> trivially fileIdx = 0
        if (files.length() == 1) {
            JSONObject f0 = files.optJSONObject(0);
            if (f0 != null) {
                as.fileIdx = 0;
                as.streamName = f0.optString("name", as.streamName);
                as.streamLen = f0.optLong("length", 0L);
                as.fileOffsetInTorrent = f0.optLong("offset", 0L);
                if (activeSel != null) {
                    long selTo = activeSel.optLong("to", 0L);
                    long selFrom = activeSel.optLong("from", 0L);
                    long selOff = activeSel.optLong("offset", 0L);
                    as.pieceLength = inferPieceLength(as.fileOffsetInTorrent, as.streamLen, selTo);
                    if (as.pieceLength > 0) {
                        as.activePlayByte = Math.max(0L, selFrom * as.pieceLength - as.fileOffsetInTorrent);
                        as.bufferedAheadBytes = selOff * as.pieceLength;
                    }
                }
            }
            return as;
        }

        // Multi-file season pack: match active priority>=1 selection strictly to the exact episode!
        if (activeSel != null) {
            long selFrom = activeSel.optLong("from", -1L);
            long selTo = activeSel.optLong("to", -1L);
            long selOff = activeSel.optLong("offset", 0L);

            if (selFrom >= 0 && selTo > selFrom) {
                // Test standard BitTorrent power-of-2 piece lengths: 128 KB .. 32 MB
                for (long pLen = 131072L; pLen <= 33554432L; pLen <<= 1) {
                    for (int i = 0; i < files.length(); i++) {
                        JSONObject f = files.optJSONObject(i);
                        if (f == null) continue;
                        long fOff = f.optLong("offset", 0L);
                        long fLen = f.optLong("length", 0L);
                        if (fLen < 50L * 1048576L) continue;

                        long fStartPiece = fOff / pLen;
                        long fEndPiece = (fOff + fLen) / pLen;

                        // Active selection must lie inside this file AND its end piece must match file end (+/- 2 pieces)
                        if (selFrom >= fStartPiece - 1 && Math.abs(selTo - fEndPiece) <= 2) {
                            as.fileIdx = i;
                            as.streamName = f.optString("name", as.streamName);
                            as.streamLen = fLen;
                            as.fileOffsetInTorrent = fOff;
                            as.pieceLength = pLen;
                            as.activePlayByte = Math.max(0L, selFrom * pLen - fOff);
                            as.bufferedAheadBytes = selOff * pLen;
                            return as;
                        }
                    }
                }
            }
        }

        return as;
    }

    private static long inferPieceLength(long fOff, long fLen, long selTo) {
        if (selTo <= 0 || fLen <= 0) return 0L;
        for (long pLen = 131072L; pLen <= 33554432L; pLen <<= 1) {
            long fEndPiece = (fOff + fLen) / pLen;
            if (Math.abs(selTo - fEndPiece) <= 4) return pLen;
        }
        return 0L;
    }

    /**
     * Gentle single-range disk warmer (only called if user explicitly enables Pre-Buffer
     * and the exact active file's ahead buffer is below threshold).
     */
    public static long warmDiskRange(String infoHash, int fileIdx, long startByte, long endByte, byte[] scratchBuf) throws Exception {
        String urlStr = BASE_URL + "/" + infoHash + "/" + fileIdx;
        HttpURLConnection conn = null;
        long totalRead = 0;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Range", "bytes=" + startByte + "-" + endByte);
            conn.setRequestProperty("User-Agent", "ALLAN-UI-PreBuffer/2.5");

            int code = conn.getResponseCode();
            if (code != 206 && code != 200) throw new Exception("HTTP " + code);
            InputStream is = conn.getInputStream();
            int n;
            while ((n = is.read(scratchBuf)) != -1) {
                totalRead += n;
            }
            is.close();
            return totalRead;
        } finally {
            if (conn != null) conn.disconnect();
        }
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
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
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
