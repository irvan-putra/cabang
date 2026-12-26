// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 irvan-putra
package com.vanipy.cabang;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * The six calls the page can make, and the close, driven without a Python runtime.
 *
 * Each case is one line of PythonCore: the module function it names and the argument order it
 * passes. That is the part that can be wrong without anything throwing - a swapped account and
 * chat number reads as the wrong conversation, not as a crash - so it is the part worth pinning.
 */
public class PythonCoreTest {

    /** Records what the bridge asked for, and answers without Python. */
    static final class Recorder implements PythonCore.Runtime {
        final List<String> calls = new ArrayList<>();
        String answer = "{}";
        boolean closed;

        public String callString(String attr, Object... args) { record(attr, args); return answer; }
        public void call(String attr, Object... args) { record(attr, args); }
        public void close() { closed = true; }

        private void record(String attr, Object... args) {
            StringBuilder b = new StringBuilder(attr);
            for (Object a : args) b.append('|').append(a);
            calls.add(b.toString());
        }
    }

    private final Recorder rt = new Recorder();
    private final PythonCore core = new PythonCore(rt);

    @Test public void snapshotJsonAsksForTheSnapshotWithNoArguments() throws Exception {
        core.snapshotJson();
        assertEquals("snapshot_json", rt.calls.get(0));
    }

    @Test public void snapshotJsonReturnsWhatTheModuleReturned() throws Exception {
        rt.answer = "{\"accounts\":[1]}";
        assertEquals("{\"accounts\":[1]}", core.snapshotJson());
    }

    @Test public void chatJsonPassesAccountChatAndLimitInThatOrder() throws Exception {
        core.chatJson(7, 9, 50);
        assertEquals("chat_json|7|9|50", rt.calls.get(0));
    }

    @Test public void sendReplyPassesAccountChatQuotedAndTextInThatOrder() throws Exception {
        core.sendReply(2, 4, 6, "hello");
        assertEquals("send_reply|2|4|6|hello", rt.calls.get(0));
    }

    @Test public void exportBackupPassesAccountDirectoryAndCodeInThatOrder() throws Exception {
        // The directory comes from the machine, not from this file: a hardcoded
        // /tmp path passes here and fails on an isolated CI network (#10).
        String dir = System.getProperty("java.io.tmpdir") + "/cabang-backup";
        String archive = dir + "/b.tar";
        rt.answer = archive;
        assertEquals(archive, core.exportBackup(1, dir, "abcd-ef01"));
        assertEquals("export_backup|1|" + dir + "|abcd-ef01", rt.calls.get(0));
    }

    @Test public void createIdentityNamesThisApp() throws Exception {
        core.createIdentity();
        assertEquals("create_identity|Cabang", rt.calls.get(0));
    }

    @Test public void closeClosesTheRuntime() {
        core.close();
        assertTrue(rt.closed);
    }
}
