package com.nightwise.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Leaf's reader door into this app (the "Seedling contract").
 *
 *  - Only Leaf can open it: the provider is guarded by com.nightwise.app.permission.SEEDLING, which
 *    Android only grants to an app signed with Leaf's key (see AndroidManifest.xml).
 *  - query  content://com.nightwise.app.seedling/contract  → what this app shares (JSON)
 *  - query  content://com.nightwise.app.seedling/summary   → the latest summary the app published (JSON)
 *  - insert content://com.nightwise.app.seedling/notices   → a short note from Leaf's mascot, shown in the app
 *  - call   "action"                             → an action you approved in Leaf, queued for the app
 *
 * Leaf's notes and actions are kept in one small file in the app's no-backup folder, apart
 * from the app's own data, so they are never synced or backed up with it. Nothing here goes online.
 */
public class SeedlingProvider extends ContentProvider {
    static final String PERM = "com.nightwise.app.permission.SEEDLING";

    /** A tiny key-value file in noBackupFilesDir (never included in cloud or device backups). */
    static final class Box {
        private static File file(Context c) { return new File(c.getNoBackupFilesDir(), "seedling.json"); }
        private static JSONObject read(Context c) {
            try (FileInputStream in = new FileInputStream(file(c))) {
                byte[] b = new byte[(int) file(c).length()];
                int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
                return new JSONObject(new String(b, 0, n, "UTF-8"));
            } catch (Exception e) { return new JSONObject(); }
        }
        static synchronized String get(Context c, String k, String def) { return read(c).optString(k, def); }
        static synchronized boolean getBool(Context c, String k, boolean def) { return read(c).optBoolean(k, def); }
        static synchronized void put(Context c, String k, Object v) {
            try {
                JSONObject o = read(c);
                if (v == null) o.remove(k); else o.put(k, v);
                File tmp = new File(c.getNoBackupFilesDir(), "seedling.json.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(o.toString().getBytes("UTF-8")); }
                tmp.renameTo(file(c));
            } catch (Exception ignored) { }
        }
        /** Read and clear in one step. */
        static synchronized String take(Context c, String k, String def) { String v = get(c, k, def); put(c, k, null); return v; }
    }

    @Override public boolean onCreate() { return true; }

    private void guard() {
        Context c = getContext();
        if (c == null || c.checkCallingPermission(PERM) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Only Leaf may use this door.");
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        guard();
        String path = uri.getLastPathSegment();
        String json = "contract".equals(path) ? Box.get(getContext(), "contract", "")
                : "summary".equals(path) ? Box.get(getContext(), "summary", "") : "";
        if (json.isEmpty()) return null;
        MatrixCursor m = new MatrixCursor(new String[]{"json"});
        m.addRow(new Object[]{json});
        return m;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        guard();
        if (!"notices".equals(uri.getLastPathSegment()) || values == null) return null;
        String text = values.getAsString("text");
        if (text == null || text.trim().isEmpty()) return null;
        try {
            JSONArray a = new JSONArray(Box.get(getContext(), "notices", "[]"));
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            o.put("text", text.length() > 160 ? text.substring(0, 160) : text);
            o.put("mood", values.getAsString("mood") == null ? "calm" : values.getAsString("mood"));
            a.put(o);
            while (a.length() > 5) a.remove(0);
            Box.put(getContext(), "notices", a.toString());
        } catch (Exception ignored) { }
        return uri;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        guard();
        Bundle out = new Bundle();
        if (!"action".equals(method) || arg == null) { out.putString("message", "Unknown request."); return out; }
        try {
            JSONObject contract = new JSONObject(Box.get(getContext(), "contract", "{}"));
            JSONArray actions = contract.optJSONArray("actions");
            boolean offered = false;
            if (actions != null) for (int i = 0; i < actions.length(); i++)
                if (arg.equals(actions.optJSONObject(i).optString("name"))) offered = true;
            if (!offered) { out.putString("message", "This app doesn't offer \"" + arg + "\"."); return out; }
            JSONArray q = new JSONArray(Box.get(getContext(), "actions", "[]"));
            if (q.length() >= 20) { out.putString("message", "Open the app first: 20 requests are already waiting."); return out; }
            JSONObject o = new JSONObject();
            // The number is also when you approved it, and Leaf looks for it later to know it was done.
            long id = System.currentTimeMillis();
            if (q.length() > 0) id = Math.max(id, q.getJSONObject(q.length() - 1).optLong("id") + 1);
            o.put("id", id);
            o.put("action", arg);
            o.put("details", new JSONObject(extras != null && extras.getString("json") != null ? extras.getString("json") : "{}"));
            q.put(o);
            Box.put(getContext(), "actions", q.toString());
            out.putLong("id", id);
            out.putString("message", "Queued. It happens the next time you open the app.");
        } catch (Exception e) {
            out.putString("message", "Couldn't queue that: " + e.getMessage());
        }
        return out;
    }

    @Override public String getType(Uri uri) { return "application/json"; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
