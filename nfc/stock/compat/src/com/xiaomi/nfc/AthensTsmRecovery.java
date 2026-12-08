// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.nfc;

import android.app.Application;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteCallback;
import android.os.RemoteException;
import android.os.UserManager;
import android.util.Log;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Restarts the original TSM process to finish its pending close after the raw owner dies. */
public final class AthensTsmRecovery {
    private static final String TAG = "AthensTsmRecovery";
    private static final String TSM = "com.miui.tsmclient";
    private static final String DESCRIPTOR = "com.xiaomi.nfc.IMiNfcAdapter";
    private static final Uri PROVIDER = Uri.parse("content://com.miui.tsmclient.provider");
    private static final String METHOD = "athens.finishPendingRawDoorCardSession";
    private static final String CALLBACK = "result";
    private static final String SUCCESS = "closed";
    private static final int OWNER_STOP_TRANSACTION = 0x4154;
    private static final long RECOVERY_TIMEOUT_MS = 9_000;
    private static final IBinder PROCESS_OWNER = new Binder();

    // Acquiring a cold provider can block. Keep the deadline independent of that worker.
    private static final ScheduledExecutorService WORK = Executors.newScheduledThreadPool(2,
            task -> {
                Thread thread = new Thread(task, TAG);
                thread.setDaemon(true);
                return thread;
            });

    private AthensTsmRecovery() {}

    public static boolean stopPollWithOwner(Context context, Object service, int mode)
            throws RemoteException {
        if (!AthensTsmRawMode.beforeStopPoll(context, service, mode)
                || Process.myUid() != Process.NFC_UID) {
            return false;
        }
        final IBinder binder = ((IInterface) service).asBinder();
        final Parcel data = Parcel.obtain(binder);
        final Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(mode);
            data.writeStrongBinder(PROCESS_OWNER);
            if (!binder.transact(OWNER_STOP_TRANSACTION, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return true;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    public static boolean dispatchOwnerStop(Object stub, int code, Parcel data, Parcel reply)
            throws RemoteException {
        if (code != OWNER_STOP_TRANSACTION) {
            return false;
        }
        if (reply == null) {
            throw new IllegalArgumentException("Raw NFC owner registration must be synchronous");
        }
        data.enforceInterface(DESCRIPTOR);
        final int mode = data.readInt();
        final IBinder owner = data.readStrongBinder();
        data.enforceNoDataAvail();
        AthensRawSeSession.stopPollWithOwner(stub, mode, owner);
        reply.writeNoException();
        return true;
    }

    // Called only for a recorded NXP lease in the signed stock NFC process.
    static void request(Application nfc, Consumer<Boolean> completion) {
        Log.i(TAG, "Requesting original TSM close after raw owner process death");
        final Request request = new Request(completion);
        request.deadline = WORK.schedule(() -> request.finish(false), RECOVERY_TIMEOUT_MS,
                TimeUnit.MILLISECONDS);
        WORK.execute(() -> request.start(nfc));
    }

    // The protected stock provider's framework dispatch authenticates the caller.
    public static Bundle recoverFromProvider(Context context, Bundle extras) {
        final RemoteCallback callback = extras == null ? null
                : extras.getParcelable(CALLBACK, RemoteCallback.class);
        if (callback == null || !AthensTsmRawMode.isRecoveryProcess(context)) {
            return Bundle.EMPTY;
        }
        AthensTsmRawMode.recoverPending((Application) context.getApplicationContext(), closed -> {
            final Bundle result = new Bundle();
            result.putBoolean(SUCCESS, closed);
            callback.sendResult(result);
        });
        final Bundle result = new Bundle();
        result.putBoolean("started", true);
        return result;
    }

    private static final class Request {
        final Consumer<Boolean> completion;
        final AtomicBoolean finished = new AtomicBoolean();
        final AtomicReference<ContentProviderClient> client = new AtomicReference<>();
        ScheduledFuture<?> deadline;

        Request(Consumer<Boolean> completion) {
            this.completion = completion;
        }

        void start(Application nfc) {
            try {
                final UserManager users = nfc.getSystemService(UserManager.class);
                final ApplicationInfo tsm = nfc.getPackageManager().getApplicationInfo(TSM, 0);
                if (finished.get() || users == null || !users.isUserUnlocked()
                        || (tsm.flags & ApplicationInfo.FLAG_STOPPED) != 0
                        || !AthensTsmRawMode.isExactStockTsm(nfc)) {
                    finish(false);
                    return;
                }
                // An unstable reference does not make NFC die if the recovering TSM dies again.
                final ContentProviderClient opened =
                        nfc.getContentResolver().acquireUnstableContentProviderClient(PROVIDER);
                if (opened == null) {
                    finish(false);
                    return;
                }
                client.set(opened);
                if (finished.get()) {
                    closeClient();
                    return;
                }
                final Bundle extras = new Bundle();
                extras.putParcelable(CALLBACK, new RemoteCallback(result ->
                        finish(result != null && result.getBoolean(SUCCESS))));
                final Bundle result = opened.call(METHOD, null, extras);
                if (result == null || !result.getBoolean("started")) {
                    finish(false);
                }
            } catch (PackageManager.NameNotFoundException | RemoteException | RuntimeException e) {
                Log.w(TAG, "Cannot start original TSM raw-mode recovery", e);
                finish(false);
            }
        }

        void finish(boolean closed) {
            if (finished.compareAndSet(false, true)) {
                if (deadline != null) {
                    deadline.cancel(false);
                }
                try {
                    completion.accept(closed);
                } finally {
                    closeClient();
                }
            }
        }

        void closeClient() {
            final ContentProviderClient opened = client.getAndSet(null);
            if (opened != null) {
                opened.close();
            }
        }
    }
}
