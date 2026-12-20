// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 irvan-putra
package com.vanipy.cabang;

import static org.junit.Assert.*;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * What the bridge does when the core, the destination or the disk says no.
 *
 * Each case is a failure the page has to hear about: a core call that throws, a destination that
 * cannot be opened, a file that cannot be read back. None of them may hang the page, and none of
 * them may report success.
 */
public class BridgeErrorPathsTest {

    /** A core whose every call throws the message it was given. */
    static class FailingCore implements Bridge.Core {
        final String message;
        FailingCore(String message) { this.message = message; }
        public String snapshotJson() throws Exception { throw new RuntimeException(message); }
        public String chatJson(int a, int c, int n) throws Exception { throw new RuntimeException(message); }
        public void sendReply(int a, int c, int q, String t) throws Exception { throw new RuntimeException(message); }
        public String exportBackup(int a, String dir, String code) throws Exception { throw new RuntimeException(message + " " + code); }
        public void createIdentity() throws Exception { throw new RuntimeException(message); }
        public void close() { }
    }

    /** A core that writes a real file and reports success, so the copy is the thing that fails. */
    static class WritingCore implements Bridge.Core {
        public String snapshotJson() { return "{}"; }
        public String chatJson(int a, int c, int n) { return "{}"; }
        public void sendReply(int a, int c, int q, String t) { }
        public String exportBackup(int a, String dir, String code) throws Exception {
            File f = new File(dir, "b.tar");
            java.nio.file.Files.write(f.toPath(), "DATA".getBytes());
            return f.getPath();
        }
        public void createIdentity() { }
        public void close() { }
    }

    /** Collects what would have reached the page, and lets a test wait for it. */
    static class Collected {
        final List<String> scripts = new CopyOnWriteArrayList<>();
        final CountDownLatch done = new CountDownLatch(1);
        final Bridge.Sink sink = js -> { scripts.add(js); done.countDown(); };
        String await() throws InterruptedException {
            assertTrue("the page was never told", done.await(5, TimeUnit.SECONDS));
            return scripts.get(0);
        }
    }

    @Test public void aChatTheCoreCannotLoadReachesThePageAsAnError() throws Exception {
        Collected c = new Collected();
        Bridge b = new Bridge(new FailingCore("chat is gone"), c.sink);
        assertTrue(b.loadChat(0, 5, 50));
        String js = c.await();
        assertTrue(js, js.startsWith("window.cabangChat("));
        assertTrue(js, js.contains("chat is gone"));
        assertFalse(js, js.contains("ok"));
    }

    @Test public void aReplyTheCoreRejectsReachesThePageAsAnError() throws Exception {
        Collected c = new Collected();
        Bridge b = new Bridge(new FailingCore("no such chat"), c.sink);
        assertTrue(b.sendReply(0, 5, 9, "hello"));
        String js = c.await();
        assertTrue(js, js.startsWith("window.cabangSent("));
        assertTrue(js, js.contains("no such chat"));
    }

    @Test public void anIdentityThatCannotBeMadeReachesThePageAsAnError() throws Exception {
        Collected c = new Collected();
        Bridge b = new Bridge(new FailingCore("relay unreachable"), c.sink);
        assertTrue(b.createIdentity());
        String js = c.await();
        assertTrue(js, js.startsWith("window.cabangIdentity("));
        assertTrue(js, js.contains("relay unreachable"));
    }

    @Test public void onlyOneIdentityIsCreatedAtATime() throws Exception {
        // A second tap while the first create is still talking to the relay must be refused, not
        // queued: two identities on one device is not something the person asked for.
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        Bridge.Core slow = new WritingCore() {
            @Override public void createIdentity() {
                calls.incrementAndGet();
                inside.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        };
        Collected c = new Collected();
        Bridge b = new Bridge(slow, c.sink);
        assertTrue(b.createIdentity());
        assertTrue(inside.await(5, TimeUnit.SECONDS));
        assertFalse("a second create while one is running must be refused", b.createIdentity());
        assertEquals(1, calls.get());
        release.countDown();
        assertTrue(c.done.await(5, TimeUnit.SECONDS));
    }

    @Test public void aBackupWhoseDestinationWillNotOpenIsNotReportedAsSaved() throws Exception {
        Collected c = new Collected();
        Bridge b = new Bridge(new WritingCore(), c.sink);
        File tmp = new File(System.getProperty("java.io.tmpdir"), "cabang-backup-test");
        // The destination opens to nothing: the copy cannot start, so nothing was saved.
        Bridge.Opener nowhere = () -> null;
        Bridge.Source readBack = () -> null;
        assertTrue(b.backup(0, "abcd-efgh-ijkl-mnop", tmp, nowhere, readBack));
        String js = c.await();
        assertTrue(js, js.startsWith("window.cabangBackup("));
        assertTrue(js, js.contains("error"));
        assertFalse(js, js.contains("ok"));
    }

    @Test public void aCoreErrorThatEchoedTheCodeNeverReachesThePage() throws Exception {
        Collected c = new Collected();
        String code = "abcd-efgh-ijkl-mnop";
        Bridge b = new Bridge(new FailingCore("export failed for"), c.sink);
        File tmp = new File(System.getProperty("java.io.tmpdir"), "cabang-backup-test-2");
        Bridge.Opener nowhere = () -> null;
        Bridge.Source readBack = () -> null;
        assertTrue(b.backup(0, code, tmp, nowhere, readBack));
        String js = c.await();
        assertFalse("the code must never be echoed back to the page", js.contains(code));
        assertTrue(js, js.contains("[code]"));
    }

    @Test public void everyCharacterThatCouldEndTheScriptIsEscaped() {
        // Carriage return, the two Unicode line separators, and a bare control character: each
        // of these ends a JavaScript string or statement in some engine if left alone.
        assertEquals("\"a\\rb\"", Bridge.jsString("a\rb"));
        assertEquals("\"a\\u2028b\"", Bridge.jsString("a\u2028b"));
        assertEquals("\"a\\u2029b\"", Bridge.jsString("a\u2029b"));
        assertEquals("\"a\\u0001b\"", Bridge.jsString("a\u0001b"));
        assertEquals("\"a\\u003cb\"", Bridge.jsString("a<b"));
    }
}
