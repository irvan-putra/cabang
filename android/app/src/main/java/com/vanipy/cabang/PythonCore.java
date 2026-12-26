// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 irvan-putra
package com.vanipy.cabang;

import android.app.Activity;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.io.File;

/**
 * The Python side of the bridge, in one place instead of inside the Activity.
 *
 * Every call the page can make lands here and reaches the runtime through {@link Runtime}, so a JVM
 * test drives all six of them with a recorder and checks the module function and the argument order
 * without a Python runtime to start.
 *
 * {@link ChaquopyRuntime} is the only part that needs the real thing: Chaquopy's PyObject cannot be
 * built off a device (its only constructor is private and callAttr runs in native code), so those
 * few lines are proven by the device job, not here. Nothing is excluded to make that true - the
 * lines that a JVM test cannot reach are the ones that start the interpreter.
 */
final class PythonCore implements Bridge.Core {
    /** What the bridge needs from the runtime: call a module function, and close. */
    interface Runtime {
        String callString(String attr, Object... args);
        void call(String attr, Object... args);
        void close();
    }

    private final Runtime rt;

    PythonCore(Runtime rt) { this.rt = rt; }

    public String chatJson(int account, int chat, int limit) { return rt.callString("chat_json", account, chat, limit); }

    public String snapshotJson() { return rt.callString("snapshot_json"); }

    public void sendReply(int account, int chat, int quoted, String text) { rt.call("send_reply", account, chat, quoted, text); }

    public String exportBackup(int account, String dir, String code) { return rt.callString("export_backup", account, dir, code); }

    public void createIdentity() { rt.call("create_identity", "Cabang"); }

    public void close() { rt.close(); }

    /**
     * The real runtime. Started lazily on the bridge thread; the rpc handle is opened once and every
     * later call passes it first, which is the order cabang_core expects.
     */
    static final class ChaquopyRuntime implements Runtime {
        private final Activity activity;
        private PyObject module, rpc;

        ChaquopyRuntime(Activity activity) { this.activity = activity; }

        private synchronized PyObject module() {
            if (module == null) {
                if (!Python.isStarted()) Python.start(new AndroidPlatform(activity));
                module = Python.getInstance().getModule("cabang_core");
                File dir = new File(activity.getFilesDir(), "accounts");
                String server = new File(activity.getApplicationInfo().nativeLibraryDir, "librpcsrv.so").getPath();
                rpc = module.callAttr("open_rpc", dir.getPath(), server);
                try { module.callAttr("start_configured_io", rpc); } catch (Exception ignored) { }
            }
            return module;
        }

        private PyObject invoke(String attr, Object... args) {
            Object[] a = new Object[args.length + 1];
            a[0] = rpc;
            System.arraycopy(args, 0, a, 1, args.length);
            return module().callAttr(attr, a);
        }

        public String callString(String attr, Object... args) { return invoke(attr, args).toString(); }

        public void call(String attr, Object... args) { invoke(attr, args); }

        public synchronized void close() {
            if (module != null && rpc != null) { module.callAttr("close_rpc", rpc); rpc = null; }
        }
    }
}
