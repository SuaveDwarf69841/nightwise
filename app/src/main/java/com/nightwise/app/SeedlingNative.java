package com.nightwise.app;

import android.content.Context;
import android.webkit.JavascriptInterface;

/**
 * The app's web page talks to Leaf's door through this: it publishes what it shares,
 * picks up the mascot's notes, and runs actions you approved in Leaf.
 * Added to the WebView as window.SeedlingNative.
 */
public class SeedlingNative {
    private final Context ctx;
    public SeedlingNative(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    /** True when Leaf is installed (so the page can skip all of this otherwise). */
    @JavascriptInterface public boolean leafInstalled() {
        try { ctx.getPackageManager().getPackageInfo("com.seedling.leaf", 0); return true; } catch (Exception e) { return false; }
    }

    @JavascriptInterface public void publish(String contract, String summary) {
        if (contract == null || summary == null || summary.length() > 200_000) return;
        SeedlingProvider.Box.put(ctx, "contract", contract);
        SeedlingProvider.Box.put(ctx, "summary", summary);
    }

    @JavascriptInterface public String takeNotices() {
        return SeedlingProvider.Box.take(ctx, "notices", "[]");
    }

    @JavascriptInterface public String takeActions() {
        return SeedlingProvider.Box.take(ctx, "actions", "[]");
    }

    /** What became of the last few actions, so Leaf can tell you they went in. */
    @JavascriptInterface public String done() { return SeedlingProvider.Box.get(ctx, "done", "[]"); }
    @JavascriptInterface public void setDone(String json) {
        if (json != null && json.length() < 8_000) SeedlingProvider.Box.put(ctx, "done", json);
    }

    @JavascriptInterface public boolean mascotOn() { return SeedlingProvider.Box.getBool(ctx, "mascot", true); }
    @JavascriptInterface public void setMascotOn(boolean on) { SeedlingProvider.Box.put(ctx, "mascot", on); }
}
