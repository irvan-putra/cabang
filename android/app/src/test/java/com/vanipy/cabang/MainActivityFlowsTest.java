// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 irvan-putra
package com.vanipy.cabang;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowLooper;

/**
 * The paths the page drives from JavaScript, and the two system dialogs they open.
 *
 * Every case here is one the page can actually reach: an asset request, a file pick, the
 * backup flow's two steps and its cancel. Nothing is asserted about Python: the core is a
 * device-side runtime and these tests stay on the UI side of the bridge.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityFlowsTest {

    private static final int FLAG_SECURE = android.view.WindowManager.LayoutParams.FLAG_SECURE;

    private static WebView webOf(Activity a) {
        return (WebView) ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0);
    }

    private static WebResourceRequest req(String url) {
        return new WebResourceRequest() {
            public Uri getUrl() { return Uri.parse(url); }
            public boolean isForMainFrame() { return true; }
            public boolean isRedirect() { return false; }
            public boolean hasGesture() { return true; }
            public String getMethod() { return "GET"; }
            public java.util.Map<String, String> getRequestHeaders() { return new HashMap<>(); }
        };
    }

    private static void result(Activity a, int code, int res, Intent data) throws Exception {
        Method m = Activity.class.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
        m.setAccessible(true);
        m.invoke(a, code, res, data);
    }

    private static Object host(WebView w) {
        return Shadows.shadowOf(w).getJavascriptInterface("CabangHost");
    }

    @Test public void aBundledAssetIsServedAndAnythingElseIsNot() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().get();
        WebView w = webOf(a);
        WebViewClient client = Shadows.shadowOf(w).getWebViewClient();

        // A bundled asset is left to the WebView's own loader.
        assertNull(client.shouldInterceptRequest(w, req("file:///android_asset/index.html")));

        // Anything else is answered here, with an empty body: never fetched, never shown.
        WebResourceResponse r = client.shouldInterceptRequest(w, req("https://example.invalid/x"));
        assertNotNull(r);
        assertEquals("text/plain", r.getMimeType());
        assertEquals("utf-8", r.getEncoding());
        assertNull(r.getData());
    }

    @Test public void theFileChooserAsksForAnyOpenableFileAndCancelsAnEarlierPick() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().get();
        WebView w = webOf(a);
        WebChromeClient chrome = Shadows.shadowOf(w).getWebChromeClient();
        ShadowActivity sa = Shadows.shadowOf(a);

        List<Uri[]> delivered = new CopyOnWriteArrayList<>();
        ValueCallback<Uri[]> first = delivered::add;
        assertTrue(chrome.onShowFileChooser(w, first, null));
        ShadowActivity.IntentForResult firstStart = sa.getNextStartedActivityForResult();
        assertNotNull(firstStart);
        assertEquals(1, firstStart.requestCode);
        assertEquals(Intent.ACTION_GET_CONTENT, firstStart.intent.getAction());
        assertEquals("*/*", firstStart.intent.getType());
        assertTrue(firstStart.intent.hasCategory(Intent.CATEGORY_OPENABLE));

        // A second pick while the first is open must cancel the first rather than leak it:
        // the page is holding a callback and would wait for it forever.
        ValueCallback<Uri[]> second = delivered::add;
        assertTrue(chrome.onShowFileChooser(w, second, null));
        assertEquals(1, delivered.size());
        assertNull(delivered.get(0));
        assertNotNull(sa.getNextStartedActivityForResult());
    }

    @Test public void aChosenFileReachesThePageAndACancelledPickDoesNot() throws Exception {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).create();
        MainActivity a = c.get();
        WebView w = webOf(a);
        List<Uri[]> delivered = new CopyOnWriteArrayList<>();
        Shadows.shadowOf(w).getWebChromeClient().onShowFileChooser(w, delivered::add, null);

        Uri picked = Uri.parse("content://media/1/2");
        result(a, 1, Activity.RESULT_OK, new Intent().setData(picked));
        assertEquals(1, delivered.size());
        assertArrayEquals(new Uri[]{picked}, delivered.get(0));

        // A cancelled pick delivers null once, and the callback is cleared with it.
        Shadows.shadowOf(w).getWebChromeClient().onShowFileChooser(w, delivered::add, null);
        result(a, 1, Activity.RESULT_CANCELED, null);
        assertEquals(2, delivered.size());
        assertNull(delivered.get(1));

        // A result for the picker with no callback pending is ignored, not a crash.
        result(a, 1, Activity.RESULT_OK, new Intent().setData(picked));
        assertEquals(2, delivered.size());
    }

    @Test public void backupStepOneMakesACodeAndBlocksScreenshots() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().get();
        WebView w = webOf(a);
        Object host = host(w);
        assertEquals(0, a.getWindow().getAttributes().flags & FLAG_SECURE);

        // No account, no code, and nothing on screen to protect.
        Method prepare = host.getClass().getDeclaredMethod("backupPrepare", int.class);
        prepare.setAccessible(true);
        assertEquals("", prepare.invoke(host, -1));
        assertEquals(0, a.getWindow().getAttributes().flags & FLAG_SECURE);

        // 20 random hex digits in five groups of four, dashes between: 24 characters, and the
        // page shows it exactly as it comes back.
        String code = (String) prepare.invoke(host, 4);
        assertEquals(24, code.length());
        assertTrue(code, code.matches("[0-9a-f]{4}(-[0-9a-f]{4}){4}"));
        ShadowLooper.idleMainLooper();
        assertNotEquals(0, a.getWindow().getAttributes().flags & FLAG_SECURE);
    }

    @Test public void backupStepTwoOnlyOpensTheSaveDialogOnceACodeExists() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().get();
        WebView w = webOf(a);
        Object host = host(w);
        ShadowActivity sa = Shadows.shadowOf(a);

        Method start = host.getClass().getDeclaredMethod("backupStart");
        start.setAccessible(true);
        start.invoke(host);   // nothing prepared: no dialog, no file
        ShadowLooper.idleMainLooper();
        assertNull(sa.getNextStartedActivityForResult());

        Method prepare = host.getClass().getDeclaredMethod("backupPrepare", int.class);
        prepare.setAccessible(true);
        prepare.invoke(host, 2);
        start.invoke(host);
        ShadowLooper.idleMainLooper();
        ShadowActivity.IntentForResult started = sa.getNextStartedActivityForResult();
        assertNotNull(started);
        assertEquals(2, started.requestCode);
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.getAction());
        assertEquals("application/x-tar", started.intent.getType());
        assertEquals("cabang-backup.tar", started.intent.getStringExtra(Intent.EXTRA_TITLE));
        assertTrue(started.intent.hasCategory(Intent.CATEGORY_OPENABLE));
    }

    @Test public void cancellingTheBackupClearsTheCodeAndUnblocksScreenshots() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().get();
        Object host = host(webOf(a));
        Method prepare = host.getClass().getDeclaredMethod("backupPrepare", int.class);
        Method cancel = host.getClass().getDeclaredMethod("backupCancel");
        prepare.setAccessible(true);
        cancel.setAccessible(true);

        prepare.invoke(host, 1);
        ShadowLooper.idleMainLooper();
        assertNotEquals(0, a.getWindow().getAttributes().flags & FLAG_SECURE);
        cancel.invoke(host);
        ShadowLooper.idleMainLooper();
        assertEquals(0, a.getWindow().getAttributes().flags & FLAG_SECURE);

        // After a cancel there is nothing to save, so step two opens no dialog.
        Method start = host.getClass().getDeclaredMethod("backupStart");
        start.setAccessible(true);
        start.invoke(host);
        ShadowLooper.idleMainLooper();
        assertNull(Shadows.shadowOf(a).getNextStartedActivityForResult());
    }

    @Test public void thePageIsToldTheLargestFileItMayPick() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().get();
        Object host = host(webOf(a));
        Method m = host.getClass().getDeclaredMethod("maxPickBytes");
        m.setAccessible(true);
        assertEquals(20 * 1024 * 1024, m.invoke(host));
    }

    @Test public void aCancelledSaveDialogTellsThePageAndClearsTheCode() throws Exception {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).create();
        MainActivity a = c.get();
        WebView w = webOf(a);
        Object host = host(w);
        Method prepare = host.getClass().getDeclaredMethod("backupPrepare", int.class);
        prepare.setAccessible(true);
        prepare.invoke(host, 3);
        ShadowLooper.idleMainLooper();

        result(a, 2, Activity.RESULT_CANCELED, null);
        ShadowLooper.idleMainLooper();
        assertEquals("window.cabangBackup({cancelled:true})", Shadows.shadowOf(w).getLastEvaluatedJavascript());
        assertEquals(0, a.getWindow().getAttributes().flags & FLAG_SECURE);

        // And the code is gone: a second result has nothing to save and says so again.
        result(a, 2, Activity.RESULT_OK, new Intent().setData(Uri.parse("content://doc/1")));
        ShadowLooper.idleMainLooper();
        assertEquals("window.cabangBackup({cancelled:true})", Shadows.shadowOf(w).getLastEvaluatedJavascript());
    }
}
