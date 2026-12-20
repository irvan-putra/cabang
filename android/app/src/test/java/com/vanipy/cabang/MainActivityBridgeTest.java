// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 irvan-putra
package com.vanipy.cabang;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.view.ViewGroup;
import android.webkit.WebView;
import java.io.File;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/**
 * The Activity's own side of the bridge, with a core that is not Python.
 *
 * The Python runtime cannot start in a JVM test, so this uses the one seam the Activity offers:
 * it names the core in {@code newCore()} and a test can name a different one. Everything the
 * page can reach through {@code CabangHost} is exercised here against that core, which is what
 * proves the wiring rather than the Python side.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityBridgeTest {

    /** Counts what the page asked for, and answers without a Python runtime. */
    static class RecordingCore implements Bridge.Core {
        final AtomicInteger snapshots = new AtomicInteger();
        final AtomicInteger chats = new AtomicInteger();
        final AtomicInteger replies = new AtomicInteger();
        final AtomicInteger creates = new AtomicInteger();
        volatile String lastText;
        volatile File wrote;

        public String snapshotJson() { snapshots.incrementAndGet(); return "{\"accounts\":[]}"; }
        public String chatJson(int a, int c, int n) { chats.incrementAndGet(); return "{\"messages\":[]}"; }
        public void sendReply(int a, int c, int q, String t) { replies.incrementAndGet(); lastText = t; }
        public String exportBackup(int a, String dir, String code) throws Exception {
            File f = new File(dir, "b.tar");
            java.nio.file.Files.write(f.toPath(), "DATA".getBytes());
            wrote = f;
            return f.getPath();
        }
        public void createIdentity() { creates.incrementAndGet(); }
        public void close() { }
    }

    /** The Activity with the Python side replaced. */
    public static class WithRecordingCore extends MainActivity {
        final RecordingCore core = new RecordingCore();
        @Override Bridge.Core newCore() { return core; }
    }

    private static WebView webOf(Activity a) {
        return (WebView) ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0);
    }

    private static Object host(WebView w) {
        return Shadows.shadowOf(w).getJavascriptInterface("CabangHost");
    }

    private static Object call(Object host, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = host.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(host, args);
    }

    @Test public void refreshAsksTheCoreOnceAndDeliversToThePage() throws Exception {
        ActivityController<WithRecordingCore> c = Robolectric.buildActivity(WithRecordingCore.class).create();
        WithRecordingCore a = c.get();
        WebView w = webOf(a);
        call(host(w), "refresh", new Class<?>[0]);
        // Wait for what the page would see, not for the core counter: the answer travels from the
        // core thread to the UI thread, and a test that stops at the counter reads the page before
        // the answer has been posted to it. That race is what made this test fail in CI after
        // passing twice.
        String js = waitForJs(w);
        assertEquals(1, a.core.snapshots.get());
        assertNotNull("the page was never given the snapshot", js);
        assertTrue(js, js.startsWith("window.cabangLoad("));
    }

    @Test public void aChatAskReachesTheCoreWithTheAccountAndChat() throws Exception {
        WithRecordingCore a = Robolectric.buildActivity(WithRecordingCore.class).create().get();
        WebView w = webOf(a);
        call(host(w), "loadChat", new Class<?>[]{int.class, int.class, int.class}, 0, 7, 25);
        String js = waitForJs(w);
        assertEquals(1, a.core.chats.get());
        assertTrue(js, js.startsWith("window.cabangChat("));
    }

    @Test public void aReplyFromThePageReachesTheCore() throws Exception {
        WithRecordingCore a = Robolectric.buildActivity(WithRecordingCore.class).create().get();
        WebView w = webOf(a);
        call(host(w), "sendReply", new Class<?>[]{int.class, int.class, int.class, String.class}, 0, 7, 3, "hi there");
        waitFor(() -> a.core.replies.get() == 1);
        assertEquals(1, a.core.replies.get());
        assertEquals("hi there", a.core.lastText);
    }

    @Test public void theSetupButtonReachesTheCore() throws Exception {
        WithRecordingCore a = Robolectric.buildActivity(WithRecordingCore.class).create().get();
        call(host(webOf(a)), "createIdentity", new Class<?>[0]);
        waitFor(() -> a.core.creates.get() == 1);
        assertEquals(1, a.core.creates.get());
    }

    @Test public void aConfirmedBackupRunsThroughTheBridgeAndReportsToThePage() throws Exception {
        ActivityController<WithRecordingCore> c = Robolectric.buildActivity(WithRecordingCore.class).create();
        WithRecordingCore a = c.get();
        WebView w = webOf(a);
        Object host = host(w);

        // Step one makes the code; step two would open the save dialog.
        call(host, "backupPrepare", new Class<?>[]{int.class}, 2);
        ShadowLooper.idleMainLooper();

        // The person picked a destination. Nothing in this test can serve a content:// write, so
        // the copy fails and the page must be told that it failed rather than that it was saved.
        Method result = Activity.class.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
        result.setAccessible(true);
        result.invoke(a, 2, Activity.RESULT_OK, new Intent().setData(Uri.parse("content://nowhere/backup.tar")));
        waitFor(() -> Shadows.shadowOf(w).getLastEvaluatedJavascript() != null
                && Shadows.shadowOf(w).getLastEvaluatedJavascript().startsWith("window.cabangBackup("));
        ShadowLooper.idleMainLooper();
        String js = Shadows.shadowOf(w).getLastEvaluatedJavascript();
        assertNotNull(js);
        assertTrue(js, js.startsWith("window.cabangBackup("));
        assertTrue("a failed copy must not be reported as saved: " + js, js.contains("error"));
        assertFalse(js, js.contains("ok"));
    }

    /** Waits for the app to send something to the page, and returns it. */
    private static String waitForJs(WebView w) throws InterruptedException {
        for (int i = 0; i < 250; i++) {
            ShadowLooper.idleMainLooper();
            String js = Shadows.shadowOf(w).getLastEvaluatedJavascript();
            if (js != null) return js;
            Thread.sleep(20);
        }
        return Shadows.shadowOf(w).getLastEvaluatedJavascript();
    }

    private interface Condition { boolean holds(); }

    private static void waitFor(Condition c) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (c.holds()) return;
            ShadowLooper.idleMainLooper();
            Thread.sleep(20);
        }
        assertTrue("the work never reached the core", c.holds());
    }
}
