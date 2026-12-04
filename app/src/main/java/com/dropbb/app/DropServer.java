package com.dropbb.app;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DropServer {

    public static final int DEFAULT_PORT = 8080;
    private static final int[] FALLBACK_PORTS = {8080, 8888, 8765, 9090, 0};

    public interface OnFileReceivedListener {
        void onFileReceived(String fileName, String savedPath);
    }

    private final Context context;
    private final OnFileReceivedListener listener;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private volatile boolean running = false;
    private int activePort = DEFAULT_PORT;

    public DropServer(Context context, OnFileReceivedListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public int getPort() {
        return activePort;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        IOException lastErr = null;
        ServerSocket bound = null;
        for (int p : FALLBACK_PORTS) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p));
                bound = ss;
                activePort = ss.getLocalPort();
                break;
            } catch (IOException e) {
                lastErr = e;
            }
        }
        if (bound == null) {
            throw (lastErr != null ? lastErr : new IOException("Unable to bind port"));
        }
        serverSocket = bound;
        pool = Executors.newCachedThreadPool();
        running = true;

        Thread acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket client = serverSocket.accept();
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                handleClient(client);
                            }
                        });
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        });
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
            serverSocket = null;
        }
        if (pool != null) {
            try { pool.shutdownNow(); } catch (Exception ignored) {}
            pool = null;
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(60000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 16384);
            OutputStream out = socket.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                socket.close();
                return;
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                socket.close();
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String rawTarget = parts[1];

            Map<String, String> headers = new HashMap<String, String>();
            String hLine;
            while ((hLine = readLine(in)) != null && !hLine.isEmpty()) {
                int idx = hLine.indexOf(':');
                if (idx > 0) {
                    headers.put(hLine.substring(0, idx).trim().toLowerCase(Locale.US),
                            hLine.substring(idx + 1).trim());
                }
            }

            String path = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }
            Map<String, String> params = parseQuery(query);

            if ("GET".equals(method)) {
                if ("/".equals(path) || "/index.html".equals(path)) {
                    byte[] html = buildWebUi().getBytes("UTF-8");
                    sendResponse(out, "200 OK", "text/html; charset=utf-8", html);
                } else if ("/SpaceGrotesk-Regular.ttf".equals(path)) {
                    byte[] font = readAsset("fonts/SpaceGrotesk-Regular.ttf");
                    if (font != null) {
                        sendResponse(out, "200 OK", "font/ttf", font);
                    } else {
                        sendResponse(out, "404 Not Found", "text/plain", "Not Found".getBytes("UTF-8"));
                    }
                } else if ("/api/files".equals(path)) {
                    String tab = params.containsKey("tab") ? params.get("tab") : "music";
                    String dir = params.get("dir");
                    String json = listFilesJson(tab, dir);
                    sendResponse(out, "200 OK", "application/json; charset=utf-8", json.getBytes("UTF-8"));
                } else if ("/download".equals(path)) {
                    String filePath = params.get("path");
                    serveFileDownload(out, filePath);
                } else {
                    sendResponse(out, "404 Not Found", "text/plain", "Not Found".getBytes("UTF-8"));
                }
            } else if ("POST".equals(method) && "/upload".equals(path)) {
                handleUpload(in, out, headers, params);
            } else {
                sendResponse(out, "405 Method Not Allowed", "text/plain", "Method Not Allowed".getBytes("UTF-8"));
            }

            out.flush();
            socket.close();
        } catch (Exception e) {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void handleUpload(InputStream in, OutputStream out, Map<String, String> headers, Map<String, String> params) throws Exception {
        long contentLen = 0;
        if (headers.containsKey("content-length")) {
            try { contentLen = Long.parseLong(headers.get("content-length")); } catch (Exception ignored) {}
        }

        String rawName = params.get("name");
        if (rawName == null || rawName.trim().isEmpty()) {
            rawName = headers.get("x-filename");
        }
        if (rawName == null || rawName.trim().isEmpty()) {
            rawName = "drop_" + System.currentTimeMillis();
        }
        String safeName = sanitizeFilename(rawName);
        File targetDir = getTargetDirForFile(safeName);
        if (!targetDir.exists()) targetDir.mkdirs();

        File outFile = uniqueFile(targetDir, safeName);
        FileOutputStream fos = new FileOutputStream(outFile);
        byte[] buf = new byte[16384];
        long remaining = contentLen;
        while (remaining > 0) {
            int toRead = (int) Math.min(buf.length, remaining);
            int read = in.read(buf, 0, toRead);
            if (read == -1) break;
            fos.write(buf, 0, read);
            remaining -= read;
        }
        fos.flush();
        fos.close();

        MediaScannerConnection.scanFile(context, new String[]{outFile.getAbsolutePath()}, null, null);
        if (listener != null) {
            listener.onFileReceived(outFile.getName(), outFile.getAbsolutePath());
        }

        String resp = "{\"ok\":true,\"name\":" + JSONObject.quote(outFile.getName()) +
                ",\"path\":" + JSONObject.quote(outFile.getAbsolutePath()) + "}";
        sendResponse(out, "200 OK", "application/json; charset=utf-8", resp.getBytes("UTF-8"));
    }

    private void serveFileDownload(OutputStream out, String filePath) throws IOException {
        if (filePath == null || filePath.isEmpty()) {
            sendResponse(out, "400 Bad Request", "text/plain", "Missing path".getBytes("UTF-8"));
            return;
        }
        File f = new File(filePath);
        if (!isAllowedPath(f)) {
            sendResponse(out, "403 Forbidden", "text/plain", ("Access denied: " + filePath).getBytes("UTF-8"));
            return;
        }
        if (!f.exists() || !f.isFile()) {
            sendResponse(out, "404 Not Found", "text/plain", ("File not found: " + filePath).getBytes("UTF-8"));
            return;
        }

        String mime = guessMime(f.getName());
        String header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: " + mime + "\r\n" +
                "Content-Length: " + f.length() + "\r\n" +
                "Content-Disposition: attachment; filename=\"" + f.getName().replace("\"", "") + "\"\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes("UTF-8"));

        FileInputStream fis = new FileInputStream(f);
        byte[] buf = new byte[16384];
        int len;
        while ((len = fis.read(buf)) != -1) {
            out.write(buf, 0, len);
        }
        fis.close();
    }

    public static List<File> getStorageRoots() {
        List<File> roots = new ArrayList<File>();
        List<String> seenCanon = new ArrayList<String>();
        List<String> candidates = new ArrayList<String>();

        File ext = Environment.getExternalStorageDirectory();
        if (ext != null) candidates.add(ext.getAbsolutePath());

        String sec = System.getenv("SECONDARY_STORAGE");
        if (sec != null && !sec.isEmpty()) {
            for (String p : sec.split(":")) candidates.add(p);
        }
        candidates.add("/storage/sdcard1");
        candidates.add("/removable_sdcard");
        candidates.add("/mnt/sdcard1");
        candidates.add("/mnt/extsd");
        candidates.add("/storage/extSdCard");
        candidates.add("/accounts/1000/removable/sdcard");

        for (String path : candidates) {
            if (path == null || path.trim().isEmpty()) continue;
            try {
                File f = new File(path.trim());
                if (f.exists() && f.isDirectory() && f.canRead()) {
                    String canon = f.getCanonicalPath();
                    if (!seenCanon.contains(canon)) {
                        seenCanon.add(canon);
                        roots.add(f);
                    }
                }
            } catch (Exception ignored) {}
        }
        return roots;
    }

    private static void scanRecursive(File dir, String tab, int depth, List<File> out, int limit) {
        if (depth > 4 || out.size() >= limit) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (out.size() >= limit) break;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                String lower = name.toLowerCase(Locale.US);
                if ("android".equals(lower) || "lost.dir".equals(lower) || "cache".equals(lower)) continue;
                scanRecursive(f, tab, depth + 1, out, limit);
            } else if (f.isFile()) {
                if (matchesTab(name, tab)) {
                    out.add(f);
                }
            }
        }
    }

    private static boolean matchesTab(String name, String tab) {
        if ("all".equals(tab)) return true;
        String l = name.toLowerCase(Locale.US);
        if ("music".equals(tab)) {
            return l.endsWith(".mp3") || l.endsWith(".m4a") || l.endsWith(".aac") ||
                    l.endsWith(".flac") || l.endsWith(".wav") || l.endsWith(".ogg") || l.endsWith(".opus");
        }
        if ("pictures".equals(tab)) {
            return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") ||
                    l.endsWith(".gif") || l.endsWith(".webp") || l.endsWith(".heic") ||
                    l.endsWith(".mp4") || l.endsWith(".mov");
        }
        return true;
    }

    public static List<File> getFilesForTab(String tab) {
        List<File> files = new ArrayList<File>();
        if ("received".equals(tab)) {
            File sd = Environment.getExternalStorageDirectory();
            List<File> dirs = Arrays.asList(
                    new File(sd, "DropBB"),
                    new File(sd, "Pictures/DropBB"),
                    new File(sd, "Music/DropBB")
            );
            for (File d : dirs) {
                if (d.exists() && d.isDirectory()) {
                    File[] list = d.listFiles();
                    if (list != null) {
                        for (File f : list) {
                            if (f.isFile() && !f.getName().startsWith(".")) files.add(f);
                        }
                    }
                }
            }
        } else {
            for (File root : getStorageRoots()) {
                scanRecursive(root, tab, 0, files, 350);
            }
        }
        java.util.Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return files;
    }

    public static boolean isAllowedPath(File f) {
        try {
            String fAbs = f.getAbsolutePath();
            String fCanon = f.getCanonicalPath();
            for (File root : getStorageRoots()) {
                if (fAbs.startsWith(root.getAbsolutePath()) || fCanon.startsWith(root.getCanonicalPath())) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static List<File> getDirectoryListing(String dirPath) {
        List<File> out = new ArrayList<File>();
        if (dirPath == null || dirPath.trim().isEmpty()) {
            return getStorageRoots();
        }
        File dir = new File(dirPath);
        if (!isAllowedPath(dir) || !dir.exists() || !dir.isDirectory()) {
            return getStorageRoots();
        }
        File[] list = dir.listFiles();
        if (list == null) return out;
        List<File> dirs = new ArrayList<File>();
        List<File> files = new ArrayList<File>();
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(f);
            else if (f.isFile()) files.add(f);
        }
        Comparator<File> byName = new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        };
        java.util.Collections.sort(dirs, byName);
        java.util.Collections.sort(files, byName);
        out.addAll(dirs);
        out.addAll(files);
        return out;
    }

    public static String getStorageLabel(File f) {
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null && f.getCanonicalPath().equals(ext.getCanonicalPath())) {
                return "Internal Storage";
            }
            for (File r : getStorageRoots()) {
                if (f.getCanonicalPath().equals(r.getCanonicalPath())) {
                    return "MicroSD Card (" + r.getName() + ")";
                }
            }
        } catch (Exception ignored) {}
        return f.getName();
    }

    private String listFilesJson(String tab, String dirPath) {
        JSONArray arr = new JSONArray();
        if ("all".equals(tab)) {
            List<File> items = getDirectoryListing(dirPath);
            boolean atRoot = (dirPath == null || dirPath.trim().isEmpty());
            for (File f : items) {
                try {
                    JSONObject o = new JSONObject();
                    boolean isDir = f.isDirectory();
                    o.put("name", atRoot ? getStorageLabel(f) : f.getName());
                    o.put("path", f.getAbsolutePath());
                    o.put("isDir", isDir);
                    o.put("size", isDir ? "folder" : formatSize(f.length()));
                    arr.put(o);
                } catch (Exception ignored) {}
            }
            return arr.toString();
        }

        List<File> files = getFilesForTab(tab);
        int max = Math.min(files.size(), 150);
        for (int i = 0; i < max; i++) {
            File f = files.get(i);
            try {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("path", f.getAbsolutePath());
                o.put("isDir", false);
                o.put("size", formatSize(f.length()));
                arr.put(o);
            } catch (Exception ignored) {}
        }
        return arr.toString();
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private File getTargetDirForFile(String name) {
        File sd = Environment.getExternalStorageDirectory();
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
                lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".heic")) {
            return new File(sd, "Pictures/DropBB");
        }
        if (lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac") ||
                lower.endsWith(".flac") || lower.endsWith(".wav") || lower.endsWith(".ogg")) {
            return new File(sd, "Music/DropBB");
        }
        return new File(sd, "DropBB");
    }

    private File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int n = 1;
        while (f.exists()) {
            f = new File(dir, base + "_" + n + ext);
            n++;
        }
        return f;
    }

    private String sanitizeFilename(String raw) {
        String s = raw.replace("\\", "/");
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        s = s.replaceAll("[^a-zA-Z0-9._\\- ()]", "_").trim();
        return s.isEmpty() ? "file_" + System.currentTimeMillis() : s;
    }

    private String guessMime(String name) {
        String l = name.toLowerCase(Locale.US);
        if (l.endsWith(".jpg") || l.endsWith(".jpeg")) return "image/jpeg";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".mp3")) return "audio/mpeg";
        if (l.endsWith(".m4a")) return "audio/mp4";
        if (l.endsWith(".mp4") || l.endsWith(".mov")) return "video/mp4";
        if (l.endsWith(".pdf")) return "application/pdf";
        return "application/octet-stream";
    }

    private byte[] readAsset(String path) {
        InputStream is = null;
        try {
            is = context.getAssets().open(path);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int len;
            while ((len = is.read(buf)) != -1) bos.write(buf, 0, len);
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (is != null) try { is.close(); } catch (Exception ignored) {}
        }
    }

    private void sendResponse(OutputStream out, String status, String contentType, byte[] body) throws IOException {
        String header = "HTTP/1.1 " + status + "\r\n" +
                "Content-Type: " + contentType + "\r\n" +
                "Content-Length: " + body.length + "\r\n" +
                "Cache-Control: no-cache\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes("UTF-8"));
        out.write(body);
    }

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        if (b == -1 && bos.size() == 0) return null;
        return bos.toString("UTF-8");
    }

    private Map<String, String> parseQuery(String q) {
        Map<String, String> map = new HashMap<String, String>();
        if (q == null || q.isEmpty()) return map;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq).replace("+", "%2B"), "UTF-8");
                    String v = URLDecoder.decode(pair.substring(eq + 1).replace("+", "%2B"), "UTF-8");
                    map.put(k, v);
                } catch (Exception ignored) {}
            }
        }
        return map;
    }

    private String buildWebUi() {
        return "<!DOCTYPE html><html><head>" +
                "<meta charset='UTF-8'/>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'/>" +
                "<title>DropBB</title>" +
                "<style>" +
                "@font-face{font-family:'Space Grotesk';src:url('/SpaceGrotesk-Regular.ttf') format('truetype');}" +
                "*{box-sizing:border-box;margin:0;padding:0;font-family:'Space Grotesk',monospace;}" +
                "body{background:#0F0F10;color:#F2F2F2;padding-bottom:30px;}" +
                ".hdr{background:#141416;border-bottom:1px solid #252528;padding:12px 16px;display:flex;justify-content:space-between;align-items:center;position:sticky;top:0;}" +
                ".title{font-size:16px;font-weight:bold;}" +
                ".sub{font-size:11px;color:#808086;}" +
                ".box{margin:14px 16px;padding:18px;border:1px dashed #323237;background:#171719;border-radius:6px;text-align:center;cursor:pointer;}" +
                ".btn-txt{font-size:14px;font-weight:bold;color:#F2F2F2;}" +
                ".hint{font-size:11px;color:#808086;margin-top:4px;}" +
                "#progWrap{margin:0 16px 12px 16px;display:none;}" +
                "#progBarBg{height:6px;background:#1C1C1F;border-radius:3px;overflow:hidden;border:1px solid #323237;}" +
                "#progBar{height:100%;width:0%;background:#F2F2F2;transition:width .15s;}" +
                "#statusMsg{font-size:11px;color:#808086;margin-top:6px;}" +
                ".tabs{display:flex;border-top:1px solid #252528;border-bottom:1px solid #252528;background:#141416;}" +
                ".tab{flex:1;text-align:center;padding:10px 0;font-size:12px;color:#808086;cursor:pointer;}" +
                ".tab.active{color:#F2F2F2;font-weight:bold;border-bottom:2px solid #F2F2F2;}" +
                ".row{display:flex;justify-content:space-between;align-items:center;padding:12px 16px;border-bottom:1px solid #252528;}" +
                ".fname{font-size:13px;color:#F2F2F2;word-break:break-all;}" +
                ".fmeta{font-size:11px;color:#808086;margin-top:2px;}" +
                ".getbtn{background:#1F1F23;border:1px solid #323237;color:#F2F2F2;padding:6px 10px;border-radius:4px;font-size:12px;text-decoration:none;margin-left:10px;white-space:nowrap;}" +
                ".empty{padding:28px 16px;text-align:center;color:#808086;font-size:12px;}" +
                "</style></head><body>" +
                "<div class='hdr'><div><div class='title'>dropbb</div><div class='sub'>iphone 6s ↔ blackberry</div></div>" +
                "<span class='sub' onclick='loadFiles()'>[refresh]</span></div>" +
                "<div class='box' onclick=\"document.getElementById('picker').click()\">" +
                "<div class='btn-txt'>[ + send photos / songs / files ]</div>" +
                "<div class='hint'>tap to pick from Photos or Files</div>" +
                "<input id='picker' type='file' multiple style='display:none' onchange='uploadFiles(this.files)'/></div>" +
                "<div id='progWrap'><div id='progBarBg'><div id='progBar'></div></div><div id='statusMsg'></div></div>" +
                "<div class='tabs'>" +
                "<div class='tab active' id='t-music' onclick=\"setTab('music')\">[music]</div>" +
                "<div class='tab' id='t-pictures' onclick=\"setTab('pictures')\">[pics]</div>" +
                "<div class='tab' id='t-all' onclick=\"setTab('all')\">[browse]</div>" +
                "<div class='tab' id='t-received' onclick=\"setTab('received')\">[drop]</div>" +
                "</div><div id='pathBar' style='display:none;padding:8px 16px;background:#171719;border-bottom:1px solid #252528;font-size:11px;color:#808086;justify-content:space-between;align-items:center;'>" +
                "<span id='curPathLabel'>/</span><span onclick='goUp()' style='color:#F2F2F2;cursor:pointer;'>[← up]</span></div><div id='list'></div>" +
                "<script>" +
                "var curTab='music';var browseDir='';var dirStack=[];" +
                "function setTab(t){curTab=t;if(t!=='all'){browseDir='';dirStack=[];}['music','pictures','all','received'].forEach(function(x){document.getElementById('t-'+x).className='tab'+(x===t?' active':'');});loadFiles();}" +
                "function openDir(p){dirStack.push(browseDir);browseDir=p;loadFiles();}" +
                "function goUp(){browseDir=dirStack.length?dirStack.pop():'';loadFiles();}" +
                "function enc(s){return encodeURIComponent(s).replace(/'/g,'%27');}" +
                "function esc(s){return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/\"/g,'&quot;').replace(/'/g,'&#39;');}" +
                "function loadFiles(){var pb=document.getElementById('pathBar');if(curTab==='all'&&browseDir){pb.style.display='flex';document.getElementById('curPathLabel').textContent=browseDir;}else{pb.style.display='none';}" +
                "var url='/api/files?tab='+curTab+(curTab==='all'&&browseDir?'&dir='+enc(browseDir):'');" +
                "fetch(url).then(function(r){return r.json();}).then(function(arr){" +
                "var el=document.getElementById('list');if(!arr.length){el.innerHTML=\"<div class='empty'>no files here</div>\";return;}" +
                "el.innerHTML=arr.map(function(f){if(f.isDir){return \"<div class='row' style='cursor:pointer;' data-dir='\"+esc(f.path)+\"' onclick='openDir(this.getAttribute(\\\"data-dir\\\"))'><div><div class='fname'>[dir] \"+esc(f.name)+\"</div><div class='fmeta'>\"+esc(f.size)+\"</div></div><span class='getbtn'>[open]</span></div>\";}" +
                "return \"<div class='row'><div><div class='fname'>\"+esc(f.name)+\"</div><div class='fmeta'>\"+esc(f.size)+\"</div></div>\"+" +
                "\"<a class='getbtn' href='/download?path=\"+enc(f.path)+\"'>[get]</a></div>\";}).join('');});}" +
                "function uploadFiles(files){if(!files||!files.length)return;var wrap=document.getElementById('progWrap'),bar=document.getElementById('progBar'),msg=document.getElementById('statusMsg');wrap.style.display='block';" +
                "var idx=0;function next(){if(idx>=files.length){bar.style.width='100%';msg.textContent='done! sent '+files.length+' file(s) to BlackBerry';setTab('received');return;}" +
                "var f=files[idx];msg.textContent='sending ('+(idx+1)+'/'+files.length+'): '+f.name;var xhr=new XMLHttpRequest();" +
                "xhr.open('POST','/upload?name='+enc(f.name),true);" +
                "xhr.upload.onprogress=function(e){if(e.lengthComputable){bar.style.width=Math.round((e.loaded/e.total)*100)+'%';}};" +
                "xhr.onload=function(){idx++;next();};xhr.onerror=function(){msg.textContent='error sending '+f.name;};xhr.send(f);}next();}" +
                "loadFiles();</script></body></html>";
    }
}
