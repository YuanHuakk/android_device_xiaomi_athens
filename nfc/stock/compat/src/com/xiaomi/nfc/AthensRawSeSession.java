// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.nfc;

import android.Manifest;
import android.app.ActivityThread;
import android.app.Application;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Bounds the lifetime of a raw session without changing the stock NFC Binder interface. */
public final class AthensRawSeSession {
    private static final String TAG = "AthensRawSeSession";
    private static final String NFC_PACKAGE = "com.android.nfc";
    private static final String STOCK_STUB =
            "com.android.nfc.NfcService$MiNfcAdapterService";
    private static final byte[] STOCK_CERT = HexFormat.of().parseHex(
            "C9009D01EBF9F5D0302BC71B2FE9AA9A47A432BBA17308A3111B75D7B2149025");
    private static final int NFC_UID = 1027;
    private static final int RAW_POLL_MODE = 1;
    private static final int SUCCESS = 0;
    private static final int UNAVAILABLE = -1;
    private static final long SESSION_TIMEOUT_MS = 27_000;
    // The stock 406 NFC service's polling watchdog resumes discovery separately.
    private static final long POLLING_TIMEOUT_MS = 40_000;
    private static final long RETRY_MS = 1_000;
    private static final int MAX_TIMER_RETRIES = 3;

    private static final Object LOCK = new Object();
    private static final ScheduledExecutorService CLEANUP =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, TAG);
                thread.setDaemon(true);
                return thread;
            });

    // Accessed only under LOCK. The Lease object identifies one generation of recovery work.
    private static Lease sLease;
    // Keep the client's death notification after the timed transport lease has ended.
    private static Lease sOwner;
    private static final ThreadLocal<Lease> STOPPING_LEASE = new ThreadLocal<>();

    private AthensRawSeSession() {}

    public static void stopPoll(Object stockStub, int mode) throws RemoteException {
        Application app = getStockApplication(stockStub);
        if (app == null) {
            invoke(stockStub, "stopPoll", mode);
            return;
        }
        stopPoll(stockStub, mode, app, null);
    }

    /** An additive Binder request for the stock client's process-owned lifetime token. */
    public static void stopPollWithOwner(Object stockStub, int mode, IBinder ownerToken)
            throws RemoteException {
        Application app = getStockApplication(stockStub);
        if (app == null || !isRemoteNfcCaller() || mode != RAW_POLL_MODE
                || ownerToken == null || ownerToken instanceof Binder) {
            throw new SecurityException("Invalid raw NFC owner");
        }
        stopPoll(stockStub, mode, app, ownerToken);
    }

    private static void stopPoll(Object stockStub, int mode, Application app, IBinder ownerToken)
            throws RemoteException {
        enforceAdmin(app);
        synchronized (LOCK) {
            retireExpiredLease();
            boolean trackCaller = isRemoteNfcCaller() && mode == RAW_POLL_MODE;
            if (sLease != null && trackCaller
                    && SystemClock.uptimeMillis() >= sLease.pollingDeadline
                    && tryRelease(sLease)) {
                clearLease(sLease);
            }
            if (sLease != null) {
                return;
            }
            if (!trackCaller) {
                invoke(stockStub, "stopPoll", mode);
                return;
            }

            Lease lease = new Lease(stockStub, app, ownerToken,
                    Binder.getCallingUid(), Binder.getCallingPid());
            if (ownerToken != null) {
                // A client that died before the registration must not stop hardware polling.
                ownerToken.linkToDeath(lease.deathRecipient, 0);
                if (lease.ownerDied || !ownerToken.isBinderAlive()) {
                    ownerToken.unlinkToDeath(lease.deathRecipient, 0);
                    throw new RemoteException("Raw NFC owner has gone away");
                }
            }
            clearOwner(sOwner);
            if (ownerToken != null) {
                sOwner = lease;
            }
            sLease = lease;
            schedule(lease, SESSION_TIMEOUT_MS);
            STOPPING_LEASE.set(lease);
            try {
                // Stock stopPoll has no status and can enter SRD mode before pausing discovery.
                invoke(stockStub, "stopPoll", mode);
            } catch (RemoteException | RuntimeException | Error e) {
                lease.closing = true;
                throw e;
            } finally {
                STOPPING_LEASE.remove();
                lease.pollingDeadline = SystemClock.uptimeMillis() + POLLING_TIMEOUT_MS;
                if (lease.closing) {
                    schedule(lease, 0);
                }
            }
        }
    }

    /** Called synchronously after the framework successfully pauses polling for stock stopPoll. */
    public static void notePollingPaused() {
        Lease lease = STOPPING_LEASE.get();
        if (lease != null && lease.isCaller(lease.stub)) {
            lease.ownsPollingPause = true;
        }
    }

    public static int activateSeInterface(Object stockStub) throws RemoteException {
        Application app = getStockApplication(stockStub);
        if (app == null) {
            return invokeStatus(stockStub, "activateSeInterface");
        }

        enforceAdmin(app);
        synchronized (LOCK) {
            retireExpiredLease();
            Lease lease = sLease;
            if (lease == null) {
                return invokeStatus(stockStub, "activateSeInterface");
            }
            if (!lease.isCaller(stockStub) || lease.ownerDied || lease.closing || lease.released
                    || SystemClock.uptimeMillis() >= lease.deadline) {
                return UNAVAILABLE;
            }
            if (lease.activated) {
                return SUCCESS;
            }

            // A failed activation may already have changed hardware state.
            lease.closing = true;
            try {
                int status = invokeStatus(stockStub, "activateSeInterface");
                if (status == SUCCESS && !lease.ownerDied
                        && SystemClock.uptimeMillis() < lease.deadline) {
                    lease.activated = true;
                    lease.closing = false;
                    return SUCCESS;
                }
                return status == SUCCESS ? UNAVAILABLE : status;
            } finally {
                if (lease.closing) {
                    schedule(lease, 0);
                }
            }
        }
    }

    public static int deactivateSeInterface(Object stockStub) throws RemoteException {
        Application app = getStockApplication(stockStub);
        if (app == null) {
            return invokeStatus(stockStub, "deactivateSeInterface");
        }

        enforceAdmin(app);
        synchronized (LOCK) {
            retireExpiredLease();
            Lease lease = sLease;
            if (lease == null) {
                return invokeStatus(stockStub, "deactivateSeInterface");
            }
            if (!lease.isCaller(stockStub) || lease.ownerDied) {
                return UNAVAILABLE;
            }
            return release(lease);
        }
    }

    public static void startPoll(Object stockStub) throws RemoteException {
        Application app = getStockApplication(stockStub);
        if (app == null) {
            invoke(stockStub, "startPoll");
            return;
        }

        enforceAdmin(app);
        synchronized (LOCK) {
            retireExpiredLease();
            Lease lease = sLease;
            if (lease == null) {
                invoke(stockStub, "startPoll");
                if (sOwner != null && !sOwner.ownerDied && sOwner.isCaller(stockStub)) {
                    clearOwner(sOwner);
                }
                return;
            }
            if (!lease.isCaller(stockStub) || lease.ownerDied || release(lease) != SUCCESS) {
                return;
            }
            // Once the lease has expired, let the watchdog handle polling ownership.
            if (SystemClock.uptimeMillis() < lease.deadline) {
                invoke(stockStub, "startPoll");
                clearLease(lease);
            }
            // The original TSM probe requests startPoll after its authenticated applet close.
            clearOwner(lease);
        }
    }

    private static Application getStockApplication(Object stub) {
        Application app = ActivityThread.currentApplication();
        if (app == null || Process.myUid() != NFC_UID || !NFC_PACKAGE.equals(app.getPackageName())
                || !STOCK_STUB.equals(stub.getClass().getName())) {
            return null;
        }
        try {
            var pkg = app.getPackageManager().getPackageInfo(NFC_PACKAGE,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
            Signature[] signers = pkg.signingInfo == null
                    ? null : pkg.signingInfo.getApkContentsSigners();
            if (signers != null && signers.length == 1 && MessageDigest.isEqual(STOCK_CERT,
                    MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray()))) {
                return app;
            }
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException e) {
            Log.w(TAG, "Cannot verify stock NFC owner", e);
        }
        return null;
    }

    private static boolean isRemoteNfcCaller() {
        return Binder.getCallingUid() == NFC_UID && Binder.getCallingPid() > 0
                && Binder.getCallingPid() != Process.myPid();
    }

    private static void enforceAdmin(Application app) {
        app.enforceCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS,
                "WRITE_SECURE_SETTINGS required for raw NFC operation");
    }

    private static int release(Lease lease) throws RemoteException {
        lease.closing = true;
        if (lease.released) {
            return SUCCESS;
        }
        int status = invokeStatus(lease.stub, "deactivateSeInterface");
        lease.released = status == SUCCESS;
        return status;
    }

    private static void retireExpiredLease() {
        Lease lease = sLease;
        if (lease != null && lease.released
                && SystemClock.uptimeMillis() >= lease.pollingDeadline) {
            clearLease(lease);
        }
    }

    private static void schedule(Lease lease, long delay) {
        if (lease.future != null) {
            lease.future.cancel(false);
        }
        lease.future = CLEANUP.schedule(() -> expire(lease), delay, TimeUnit.MILLISECONDS);
    }

    private static void expire(Lease lease) {
        synchronized (LOCK) {
            if (sLease != lease) {
                return;
            }
            if (sOwner == lease && lease.ownerDied && !lease.released
                    && SystemClock.uptimeMillis() < lease.deadline) {
                lease.closing = true;
                schedule(lease, lease.deadline - SystemClock.uptimeMillis());
                return;
            }
            finishTransport(lease);
        }
    }

    private static void recoverOwner(Lease lease) {
        synchronized (LOCK) {
            if (sOwner != lease || lease.recoveryRequested) {
                return;
            }
            lease.recoveryRequested = true;
            if (sLease == lease) {
                lease.closing = true;
                schedule(lease, Math.max(0, lease.deadline - SystemClock.uptimeMillis()));
            }
        }
        try {
            AthensTsmRecovery.request(lease.application, confirmed ->
                    CLEANUP.execute(() -> completeRecovery(lease, Boolean.TRUE.equals(confirmed))));
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "Cannot request stock TSM recovery", e);
            completeRecovery(lease, false);
        }
    }

    private static void completeRecovery(Lease lease, boolean confirmed) {
        synchronized (LOCK) {
            if (sOwner != lease) {
                return;
            }
            lease.recoveryConfirmed = confirmed;
            if (!confirmed) {
                Log.w(TAG, "Stock TSM applet close could not be confirmed");
            }
            clearOwner(lease);
            if (sLease == lease) {
                finishTransport(lease);
            }
        }
    }

    private static void finishTransport(Lease lease) {
        if (!tryRelease(lease)) {
            if (lease.timerRetries++ < MAX_TIMER_RETRIES) {
                schedule(lease, RETRY_MS);
            }
            return;
        }
        if (lease.recoveryConfirmed && lease.ownsPollingPause && !lease.resumeAttempted
                && SystemClock.uptimeMillis() < lease.pollingDeadline) {
            lease.resumeAttempted = true;
            try {
                Log.i(TAG, "Released raw eSE interface; requesting RF resume");
                invoke(lease.stub, "startPoll");
            } catch (RemoteException | RuntimeException | LinkageError e) {
                Log.w(TAG, "Stock raw NFC resume failed; polling watchdog remains active", e);
            }
        }
        if (SystemClock.uptimeMillis() >= lease.pollingDeadline) {
            clearLease(lease);
        } else {
            schedule(lease, lease.pollingDeadline - SystemClock.uptimeMillis());
        }
    }

    private static boolean tryRelease(Lease lease) {
        try {
            if (release(lease) == SUCCESS) {
                return true;
            }
            Log.w(TAG, "Stock raw NFC release did not succeed");
        } catch (RemoteException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Stock raw NFC release failed", e);
        }
        return false;
    }

    private static void clearLease(Lease lease) {
        sLease = null;
        lease.future.cancel(false);
    }

    private static void clearOwner(Lease lease) {
        if (lease != null && sOwner == lease) {
            sOwner = null;
            lease.ownerToken.unlinkToDeath(lease.deathRecipient, 0);
        }
    }

    private static int invokeStatus(Object stub, String operation) throws RemoteException {
        return (int) invoke(stub, operation);
    }

    private static Object invoke(Object stub, String operation, Object... arguments)
            throws RemoteException {
        try {
            Class<?> type = Class.forName("com.xiaomi.nfc.IMiNfcAdapter", false,
                    stub.getClass().getClassLoader());
            Class<?>[] parameterTypes = arguments.length == 0
                    ? new Class<?>[0] : new Class<?>[]{int.class};
            return type.getMethod(operation, parameterTypes).invoke(stub, arguments);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RemoteException remote) {
                throw remote;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Unexpected stock NFC failure", cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot dispatch stock NFC operation " + operation, e);
        }
    }

    private static final class Lease {
        final Object stub;
        final Application application;
        final IBinder ownerToken;
        final IBinder.DeathRecipient deathRecipient = () -> {
            ownerDied = true;
            CLEANUP.execute(() -> recoverOwner(this));
        };
        final int uid;
        final int pid;
        final long deadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS;
        long pollingDeadline;
        int timerRetries;
        boolean activated;
        boolean closing;
        boolean released;
        volatile boolean ownerDied;
        boolean ownsPollingPause;
        boolean recoveryRequested;
        boolean recoveryConfirmed;
        boolean resumeAttempted;
        ScheduledFuture<?> future;

        Lease(Object stub, Application application, IBinder ownerToken, int uid, int pid) {
            this.stub = stub;
            this.application = application;
            this.ownerToken = ownerToken;
            this.uid = uid;
            this.pid = pid;
        }

        boolean isCaller(Object callerStub) {
            return stub == callerStub && uid == Binder.getCallingUid()
                    && pid == Binder.getCallingPid();
        }
    }
}
