package com.ankilite;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Downloads an .apkg/.colpkg from a link into the cache, ready for ApkgImporter. */
final class DeckDownloader {
    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DRIVE_ID = Pattern.compile("drive\\.google\\.com/(?:file/d/|open\\?id=|uc\\?(?:.*&)?id=)([\\w-]+)");
    private static final int MAX_REDIRECTS = 10;
    private static final ApkgImporter.Progress SILENT = new ApkgImporter.Progress() {
        @Override public void on(String msg) { }
    };

    /** First http(s) link in some shared text, or null. */
    static String findUrl(CharSequence text) {
        if (text == null) return null;
        Matcher m = URL_IN_TEXT.matcher(text);
        return m.find() ? m.group().replaceAll("[)\\].,;'\"]+$", "") : null;
    }

    /** Turns "view" links from common file hosts into direct download links. */
    static String directLink(String url) {
        String u = url.trim();
        if (!u.matches("(?i)https?://.*")) u = "https://" + u;
        Matcher d = DRIVE_ID.matcher(u);
        if (d.find()) return "https://drive.usercontent.google.com/download?id=" + d.group(1) + "&export=download&confirm=t";
        if (u.contains("dropbox.com/")) {
            if (u.matches(".*[?&]dl=0.*")) return u.replaceFirst("([?&])dl=0", "$1dl=1");
            if (!u.matches(".*[?&](dl|raw)=1.*")) return u + (u.contains("?") ? "&" : "?") + "dl=1";
        }
        if (u.matches("(?i)https?://github\\.com/[^/]+/[^/]+/blob/.*") && !u.contains("raw=1")) {
            return u + (u.contains("?") ? "&" : "?") + "raw=1";
        }
        return u;
    }

    /** Downloads to the cache. The caller deletes the file when done. */
    static File download(Context ctx, String link, ApkgImporter.Progress pr) throws IOException {
        String url = directLink(link);
        if (url.toLowerCase(Locale.US).contains("ankiweb.net/shared/info")) {
            throw new IOException("AnkiWeb shared deck pages can't be downloaded directly.\n\n"
                    + "Tap \"Download\" on that page in your browser, then open the downloaded file with AnkiLite.");
        }

        HttpURLConnection con = open(url, pr);
        File out = new File(ctx.getCacheDir(), "download.apkg");
        long total = con.getContentLength();
        try {
            InputStream in = new BufferedInputStream(con.getInputStream());
            try {
                OutputStream os = new FileOutputStream(out);
                try {
                    byte[] buf = new byte[64 * 1024];
                    long done = 0, lastShown = -1;
                    int n;
                    boolean first = true;
                    while ((n = in.read(buf)) > 0) {
                        if (first) {
                            first = false;
                            // .apkg/.colpkg are zip files, which start with "PK"
                            if (n < 2 || buf[0] != 'P' || buf[1] != 'K') {
                                throw new IOException(looksLikeHtml(buf, n)
                                        ? "That link opens a web page, not a deck file.\n\n"
                                          + "Use the file's direct download link, or download it in your browser "
                                          + "and open it with AnkiLite."
                                        : "That file is not an Anki deck (.apkg).");
                            }
                        }
                        os.write(buf, 0, n);
                        done += n;
                        long mb = done / (1024 * 1024);
                        if (mb != lastShown) {
                            lastShown = mb;
                            pr.on("Downloading… " + mb + (total > 0 ? " / " + (total / (1024 * 1024)) : "") + " MB");
                        }
                    }
                    if (first) throw new IOException("The download was empty.");
                    if (total > 0 && done < total) throw new IOException("The download was interrupted. Try again.");
                } finally { os.close(); }
            } finally { in.close(); }
        } catch (IOException e) {
            out.delete();
            throw e;
        } finally {
            con.disconnect();
        }
        return out;
    }

    /** Small text file (e.g. the deck catalog), at most 1 MB. */
    static String fetchText(String url) throws IOException {
        HttpURLConnection con = open(url, SILENT);
        try {
            InputStream in = con.getInputStream();
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > 1024 * 1024) throw new IOException("The deck list is too big.");
                }
                return bo.toString("UTF-8");
            } finally { in.close(); }
        } finally { con.disconnect(); }
    }

    /** Opens url, following redirects (also between http and https); throws unless the answer is 200 OK. */
    private static HttpURLConnection open(String url, ApkgImporter.Progress pr) throws IOException {
        for (int i = 0; ; i++) {
            if (i > MAX_REDIRECTS) throw new IOException("Too many redirects.");
            pr.on("Connecting…");
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(20000);
            con.setReadTimeout(60000);
            con.setInstanceFollowRedirects(false); // follow ourselves, so http <-> https redirects work too
            con.setRequestProperty("User-Agent", "AnkiLite");
            int code = con.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = con.getHeaderField("Location");
                con.disconnect();
                if (loc == null) throw new IOException("Bad redirect from the server.");
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                con.disconnect();
                throw new IOException("Download failed: the server answered " + code
                        + (code == 403 || code == 401 ? " (the file is private or needs a login)" : "")
                        + (code == 404 ? " (file not found)" : "") + ".");
            }
            return con;
        }
    }

    private static boolean looksLikeHtml(byte[] b, int n) {
        String head = new String(b, 0, Math.min(n, 512)).trim().toLowerCase(Locale.US);
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.contains("<head");
    }
}
