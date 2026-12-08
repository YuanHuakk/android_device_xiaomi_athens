// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.nfc;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Runs the 406 TSM's own authenticated raw-mode close when its enrollment page is destroyed. */
public final class AthensTsmRawMode {
    private static final String TAG = "AthensTsmRawMode";
    private static final String TSM = "com.miui.tsmclient";
    private static final String STATE = "athens_raw_mode";
    private static final String PENDING = "close_pending";
    private static final long STOCK_TSM_VERSION = 4230;
    private static final byte[] STOCK_CERT = HexFormat.of().parseHex(
            "C9009D01EBF9F5D0302BC71B2FE9AA9A47A432BBA17308A3111B75D7B2149025");
    private static final Executor CLEANUP = Executors.newSingleThreadExecutor();
    private static volatile Session sSession;
    private static boolean sStockTsm;

    private AthensTsmRawMode() {}

    static boolean beforeStopPoll(Context context, Object remote, int mode) {
        if (mode != 1 || context == null || !TSM.equals(context.getPackageName())
                || !TSM.equals(Application.getProcessName())) {
            return false;
        }
        try {
            if (!sStockTsm && !isExactStockTsm(context)) {
                return false;
            }
            sStockTsm = true;
            final Application app = (Application) context.getApplicationContext();
            final ClassLoader loader = app.getClassLoader();
            // The pinned 406 layout is TagRawModeManager -> active probe -> NXP probe -> Activity.
            final Class<?> managerClass = loader.loadClass("u6.z");
            final Object manager = managerClass.getMethod("b").invoke(null);
            // Only the existing raw-enrollment worker owns this monitor at the stopPoll call.
            if (!Thread.holdsLock(manager)) {
                return false;
            }
            final Object probe = getField(managerClass, manager, "a");
            if (probe == null) {
                return false;
            }
            final Object nxp = getField(loader.loadClass("u6.j0"), probe, "d");
            final Class<?> nxpClass = loader.loadClass("u6.t");
            if (nxp == null || nxp.getClass() != nxpClass) {
                return false;
            }
            final Activity owner = (Activity) getField(nxpClass, nxp, "b");
            if (owner == null) {
                return false;
            }

            final Session previous = sSession;
            if (previous != null) {
                if (previous.nxp == nxp) {
                    return previous.recoverable;
                }
                previous.detach();
            }
            final SharedPreferences state = app.getSharedPreferences(STATE, Context.MODE_PRIVATE);
            if (state.getBoolean(PENDING, false) && closeApplet(app)) {
                state.edit().remove(PENDING).commit();
            }
            final boolean recoverable = state.edit().putBoolean(PENDING, true).commit();
            if (!recoverable) {
                Log.w(TAG, "Cannot record pending TSM raw-mode close");
            }
            final Session session = new Session(app, owner, manager, nxp, remote, state, recoverable);
            sSession = session;
            app.registerActivityLifecycleCallbacks(session);
            if (owner.isDestroyed()) {
                session.queueClose();
            }
            return recoverable;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            Log.w(TAG, "Cannot observe the 406 TSM raw-mode lifecycle", e);
            return false;
        }
    }

    public static void afterStartPoll(Context context) {
        final Session session = sSession;
        if (session != null && context != null && TSM.equals(context.getPackageName())
                && Thread.holdsLock(session.manager)) {
            // The stock probe calls startPoll only after its authenticated applet close succeeds.
            session.complete();
        }
    }

    static boolean isRecoveryProcess(Context context) {
        return context != null && TSM.equals(context.getPackageName())
                && TSM.equals(Application.getProcessName()) && isExactStockTsm(context);
    }

    static boolean isExactStockTsm(Context context) {
        final PackageInfo info;
        try {
            info = context.getPackageManager().getPackageInfo(
                    TSM, PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        if (info.getLongVersionCode() != STOCK_TSM_VERSION || info.signingInfo == null
                || info.applicationInfo == null
                || (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || (info.applicationInfo.flags & (ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                        | ApplicationInfo.FLAG_STOPPED)) != 0) {
            return false;
        }
        final Signature[] signers = info.signingInfo.getApkContentsSigners();
        try {
            return signers != null && signers.length == 1 && MessageDigest.isEqual(STOCK_CERT,
                    MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray()));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static void recoverPending(Application app, Consumer<Boolean> result) {
        // Providers can publish before Application.onCreate finishes. Start after that main
        // thread work, then do account, network and OMAPI calls off the main thread.
        new Handler(Looper.getMainLooper()).post(() ->
                CLEANUP.execute(() -> result.accept(closePendingAfterDeath(app))));
    }

    private static boolean closePendingAfterDeath(Application app) {
        try {
            final Object manager = app.getClassLoader().loadClass("u6.z")
                    .getMethod("b").invoke(null);
            synchronized (manager) {
                if (sSession != null || !isExactStockTsm(app)) {
                    return false;
                }
                final SharedPreferences state = app.getSharedPreferences(STATE,
                        Context.MODE_PRIVATE);
                if (!state.getBoolean(PENDING, false)) {
                    return true;
                }
                boolean closed = closeApplet(app);
                if (!closed && isExactStockTsm(app)) {
                    closed = closeApplet(app);
                }
                if (!closed) {
                    Log.w(TAG, "Original TSM could not close the pending raw mode");
                    return false;
                }
                // Success says the original applet close completed even if storage retries later.
                if (!state.edit().remove(PENDING).commit()) {
                    Log.w(TAG, "Cannot clear the pending TSM raw-mode close");
                }
                Log.i(TAG, "Original TSM confirmed pending raw-mode close");
                return true;
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            Log.w(TAG, "Cannot finish pending TSM raw-mode close after process death", e);
            return false;
        }
    }

    private static boolean closeApplet(Application app) {
        try {
            final ClassLoader loader = app.getClassLoader();
            final Object operation = loader.loadClass("com.miui.tsmclient.model.n")
                    .getMethod("a", String.class).invoke(null, "MIFARE_ENTRANCE");
            final Bundle request = new Bundle();
            request.putBoolean("close", true);
            final Object result = loader.loadClass("com.miui.tsmclient.model.c0").getMethod("a",
                    Context.class, loader.loadClass("com.tsmclient.smartcard.terminal.IScTerminal"),
                    Bundle.class).invoke(operation, app, null, request);
            return result != null && (Boolean) result.getClass().getMethod("c").invoke(result);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            Log.w(TAG, "TSM raw-mode close failed", e);
            return false;
        }
    }

    private static Object getField(Class<?> type, Object object, String field)
            throws ReflectiveOperationException {
        final Field member = type.getDeclaredField(field);
        member.setAccessible(true);
        return member.get(object);
    }

    private static final class Session implements Application.ActivityLifecycleCallbacks {
        final Application app;
        final Activity owner;
        final Object manager;
        final Object nxp;
        final Object remote;
        final SharedPreferences state;
        final boolean recoverable;
        final AtomicBoolean queued = new AtomicBoolean();

        Session(Application app, Activity owner, Object manager, Object nxp, Object remote,
                SharedPreferences state, boolean recoverable) {
            this.app = app;
            this.owner = owner;
            this.manager = manager;
            this.nxp = nxp;
            this.remote = remote;
            this.state = state;
            this.recoverable = recoverable;
        }

        void queueClose() {
            if (queued.compareAndSet(false, true)) {
                CLEANUP.execute(this::closeAfterDestroy);
            }
        }

        void closeAfterDestroy() {
            synchronized (manager) {
                if (sSession != this) {
                    return;
                }
                unregisterRawReceiver();
                final boolean closed = closeApplet(app);
                releaseInterface(closed);
                if (closed) {
                    complete();
                } else {
                    Log.w(TAG, "Keeping pending TSM raw-mode close");
                    detach();
                }
            }
        }

        void unregisterRawReceiver() {
            try {
                final BroadcastReceiver receiver =
                        (BroadcastReceiver) getField(nxp.getClass(), nxp, "f");
                if (receiver != null) {
                    final Class<?> broadcasts = app.getClassLoader().loadClass("l0.a");
                    final Object manager = broadcasts.getMethod("b", Context.class)
                            .invoke(null, app);
                    broadcasts.getMethod("e", BroadcastReceiver.class).invoke(manager, receiver);
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                Log.w(TAG, "Cannot detach the TSM raw probe receiver", e);
            }
        }

        void releaseInterface(boolean appletClosed) {
            try {
                final Class<?> service = remote.getClass().getClassLoader()
                        .loadClass("com.xiaomi.nfc.IMiNfcAdapter");
                final int status = (Integer) service.getMethod("deactivateSeInterface")
                        .invoke(remote);
                if (status == 0 && appletClosed) {
                    service.getMethod("startPoll").invoke(remote);
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                Log.w(TAG, "TSM interface release deferred to the NFC service", e);
            }
        }

        void detach() {
            app.unregisterActivityLifecycleCallbacks(this);
            sSession = null;
        }

        void complete() {
            if (!state.edit().remove(PENDING).commit()) {
                Log.w(TAG, "Cannot clear the pending TSM raw-mode close");
            }
            detach();
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
            if (activity == owner) {
                queueClose();
            }
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) {}
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityResumed(Activity activity) {}
        @Override public void onActivityPaused(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    }
}
