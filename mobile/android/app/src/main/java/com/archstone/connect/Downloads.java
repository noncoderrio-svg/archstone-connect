package com.archstone.connect;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import org.json.JSONObject;

/**
 * App 1.6: files the CRM hands out (CSV exports, contact cards, documents, call recordings with the download
 * permission) are saved to the phone instead of doing nothing. The WebView has no downloads of its own.
 *
 * - The CRM's own links: Android's download manager fetches them with the person's sign-in, into Downloads, and its
 *   notification opens the file.
 * - Files the page made itself (blob: and data: links): the page reads them and hands the bytes over (saveFile), then
 *   the file is saved and opened.
 * - Any other site's file: opened in the phone's browser. The sign-in is never sent anywhere but the CRM.
 */
final class Downloads {
    private Downloads() {}

    /**
     * A page-made file arrives as one base64 data: URL string over the JS bridge (about 2.7 times its size in memory,
     * plus the decoded bytes), so the limit is kept low enough for phones with a small app heap.
     */
    static final int MAX_PAGE_FILE = 8 * 1024 * 1024;

    /** Runs once per page: remembers the download name of the link the page clicks, for blob: and data: files. */
    static final String NAME_WATCH =
        "(function(){if(window.__archstoneDl)return;window.__archstoneDl=1;"
        + "document.addEventListener('click',function(e){var a=e.target&&e.target.closest?e.target.closest('a[download]'):null;"
        + "if(a)window.__archstoneDownloadName=a.getAttribute('download')||'';},true);"
        + "var oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){"
        + "if(this.hasAttribute('download'))window.__archstoneDownloadName=this.getAttribute('download')||'';"
        + "return oc.apply(this,arguments);};})();";

    /** The DownloadListener's job. Main thread. */
    static void start(Activity activity, WebView view, String url, String userAgent, String disposition, String mime, boolean crmPage) {
        if (url == null) return;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if ("blob".equals(scheme) || "data".equals(scheme)) {
            if (!crmPage) return; // only files the CRM's own page made
            readFromPage(view, url, mime);
            return;
        }
        // The CRM's own file, asked for by the CRM's own page: fetched with the person's sign-in. Any other page asking
        // for a CRM address gets no sign-in: it falls through to the browser below.
        if (crmPage && ("https".equals(scheme) || "http".equals(scheme)) && MainActivity.isCrmAddress(url)) {
            enqueue(activity, url, userAgent, disposition, mime);
            return;
        }
        // Another site's file (or a CRM link from another site): the phone's browser handles it, without the CRM sign-in.
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (RuntimeException e) {
            Toast.makeText(activity, "No app on this phone can open that file.", Toast.LENGTH_LONG).show();
        }
    }

    private static void enqueue(Activity activity, String url, String userAgent, String disposition, String mime) {
        try {
            String name = Links.fileName(firstNonEmpty(Links.dispositionName(disposition), URLUtil.guessFileName(url, disposition, mime)), "download");
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) req.addRequestHeader("Cookie", cookies);
            if (userAgent != null) req.addRequestHeader("User-Agent", userAgent);
            if (mime != null && !mime.isEmpty()) req.setMimeType(mime);
            req.setTitle(name);
            req.setDescription("From Archstone CRM");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            if (Build.VERSION.SDK_INT >= 29) {
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            } else {
                // Android 9 and older need a storage permission for the shared Downloads folder: the app's own one instead.
                req.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, name);
            }
            DownloadManager dm = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(req);
            Toast.makeText(activity, "Downloading " + name + "…", Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            Toast.makeText(activity, "Could not download the file.", Toast.LENGTH_LONG).show();
        }
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : b;
    }

    /** Asks the page for a file it made (blob: or data:); the bytes come back through ArchstoneApp.saveFile. */
    private static void readFromPage(WebView view, String url, String mime) {
        String js = "(function(u,m){var n=window.__archstoneDownloadName||'';window.__archstoneDownloadName='';"
            + "fetch(u).then(function(r){return r.blob();}).then(function(b){"
            + "if(b.size>" + MAX_PAGE_FILE + "){window.ArchstoneApp.saveFile('',n,'too-large');return;}"
            + "var f=new FileReader();f.onloadend=function(){window.ArchstoneApp.saveFile(String(f.result),n,b.type||m||'');};"
            + "f.onerror=function(){window.ArchstoneApp.saveFile('',n,'error');};f.readAsDataURL(b);})"
            + ".catch(function(){window.ArchstoneApp.saveFile('',n,'error');});})("
            + JSONObject.quote(url) + "," + JSONObject.quote(mime == null ? "" : mime) + ")";
        view.evaluateJavascript(js, null);
    }

    /** Saves a file the page handed over as a data: URL, then opens it. Worker thread for the writing. */
    static void savePageFile(Activity activity, String dataUrl, String wantedName, String mimeOrError) {
        if ("too-large".equals(mimeOrError)) { toast(activity, "That file is too big to save from the app."); return; }
        if ("error".equals(mimeOrError) || dataUrl == null || dataUrl.isEmpty()) { toast(activity, "Could not save the file."); return; }
        int comma = dataUrl.indexOf(',');
        if (!dataUrl.startsWith("data:") || comma < 0) { toast(activity, "Could not save the file."); return; }
        String head = dataUrl.substring(5, comma);
        String mime = mimeOrError == null || mimeOrError.isEmpty() ? head.split(";")[0] : mimeOrError.split(";")[0].trim();
        if (mime.isEmpty()) mime = "application/octet-stream";
        byte[] bytes;
        try {
            bytes = head.contains(";base64")
                ? Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
                : Uri.decode(dataUrl.substring(comma + 1)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            toast(activity, "Could not save the file.");
            return;
        } catch (OutOfMemoryError e) {
            // A small phone ran out of memory decoding it: say so instead of closing the app.
            toast(activity, "That file is too big to save from the app.");
            return;
        }
        if (bytes.length > MAX_PAGE_FILE) { toast(activity, "That file is too big to save from the app."); return; }
        String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
        String name = Links.fileName(wantedName, "archstone-" + System.currentTimeMillis() + (ext == null ? "" : "." + ext));
        final String finalMime = mime;
        new Thread(() -> {
            Uri saved = write(activity, name, finalMime, bytes);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (saved == null) { toast(activity, "Could not save the file."); return; }
                toast(activity, Build.VERSION.SDK_INT >= 29 ? "Saved in Downloads: " + name : "Saved: " + name);
                Intent open = new Intent(Intent.ACTION_VIEW).setDataAndType(saved, finalMime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    activity.startActivity(Intent.createChooser(open, "Open " + name));
                } catch (RuntimeException ignored) {
                    // Nothing opens this kind of file; it is saved all the same.
                }
            });
        }, "archstone-save").start();
    }

    /** Android 10+: the shared Downloads folder, no permission needed. Older: the app's own Downloads folder, shared through FileProvider. */
    private static Uri write(Context context, String name, String mime, byte[] bytes) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = context.getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, mime);
                v.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) return null;
                try (OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) return null;
                    out.write(bytes);
                }
                v.clear();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, v, null, null);
                return uri;
            }
            File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = new File(context.getCacheDir(), "downloads");
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File file = new File(dir, name);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            }
            return FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
        } catch (Exception e) {
            return null;
        }
    }

    private static void toast(Activity a, String s) {
        a.runOnUiThread(() -> Toast.makeText(a, s, Toast.LENGTH_LONG).show());
    }
}
