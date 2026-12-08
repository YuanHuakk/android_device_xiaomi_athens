package org.lineageos.athens.nfc;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.nfc.NfcAdapter;
import android.nfc.NfcOemExtension;
import android.nfc.RoutingStatus;
import android.nfc.cardemulation.CardEmulation;
import android.os.Binder;
import android.os.Process;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.util.Log;

import com.xiaomi.nfc.IMiNfcAdapter;

import java.lang.reflect.Method;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class NfcCompatApplication extends Application {
    private static final String TAG = "AthensNfcCompat";
    private static final int SE_UNAVAILABLE = -1;
    private static final int NXP_MODE_SUCCESS = 0;
    private static final int NXP_MI_NFC_FEATURE_VERSION = 16;
    private static final int DOOR_CARD_POLLING_MODE = 1;
    private static final long DOOR_CARD_PAUSE_MS = 30_000;
    private static final long SE_CLEANUP_RETRY_MS = 1_000;

    @Override
    public void onCreate() {
        super.onCreate();
        ServiceManager.addService("mi_nfc", new MiNfcAdapter());
    }

    private final class MiNfcAdapter extends IMiNfcAdapter.Stub {
        private final ScheduledExecutorService mCleanup = Executors.newSingleThreadScheduledExecutor();
        private NxpAdapter mNxpAdapter;
        private PollingLease mPollingLease;

        private void enforceAccess() {
            if (Binder.getCallingUid() != Process.myUid()) {
                throw new SecurityException("NFC UID required");
            }
            enforceCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS,
                    "WRITE_SECURE_SETTINGS required");
        }

        @Override
        public int getSeRouting() {
            enforceAccess();
            try {
                NfcAdapter adapter = NfcAdapter.getDefaultAdapter(NfcCompatApplication.this);
                if (adapter == null || !adapter.isEnabled()) {
                    return SE_UNAVAILABLE;
                }
                RoutingStatus routing = adapter.getNfcOemExtension().getRoutingStatus();
                int offHostRoute = routing.getDefaultOffHostRoute();
                if (offHostRoute == CardEmulation.PROTOCOL_AND_TECHNOLOGY_ROUTE_ESE
                        || offHostRoute == CardEmulation.PROTOCOL_AND_TECHNOLOGY_ROUTE_UICC) {
                    return offHostRoute;
                }
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "NFC routing status is unavailable", e);
            }
            return SE_UNAVAILABLE;
        }

        @Override
        public int getVersion() {
            enforceAccess();
            return 1;
        }

        @Override
        public int getFeatureVersion(String feature) {
            enforceAccess();
            // TSM selects the mi_nfc polling path at version 16. Older versions use
            // String-based methods that the installed NXP library does not implement.
            return "NXP_MW".equals(feature) ? NXP_MI_NFC_FEATURE_VERSION : 0;
        }

        @Override
        public synchronized int activateSeInterface() {
            enforceAccess();
            PollingLease lease = getCallerLease();
            if (lease == null) {
                return SE_UNAVAILABLE;
            }
            if (lease.seState == SeState.ACTIVE) {
                return NXP_MODE_SUCCESS;
            }
            if (lease.seState == SeState.CLEANUP_REQUIRED) {
                return SE_UNAVAILABLE;
            }
            // The vendor operation can partially succeed before reporting an error.
            lease.seState = SeState.CLEANUP_REQUIRED;
            int status = setSeInterfaceActive(true);
            if (status != NXP_MODE_SUCCESS) {
                finishLease(lease, false);
            } else if (SystemClock.uptimeMillis() >= lease.deadline) {
                finishLease(lease, false);
                return SE_UNAVAILABLE;
            } else {
                lease.seState = SeState.ACTIVE;
            }
            return status;
        }

        @Override
        public synchronized int deactivateSeInterface() {
            enforceAccess();
            PollingLease lease = getCallerLease();
            if (lease == null) {
                return SE_UNAVAILABLE;
            }
            if (lease.seState == SeState.IDLE) {
                return NXP_MODE_SUCCESS;
            }
            int status = setSeInterfaceActive(false);
            lease.seState = status == NXP_MODE_SUCCESS ? SeState.IDLE : SeState.CLEANUP_REQUIRED;
            return status;
        }

        private int setSeInterfaceActive(boolean active) {
            try {
                NxpAdapter nxp = getNxpAdapter();
                Method operation = active ? nxp.activateSeInterface : nxp.deactivateSeInterface;
                return (int) operation.invoke(nxp.adapter);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                Log.w(TAG, "NXP eSE interface operation failed", e);
                return SE_UNAVAILABLE;
            }
        }

        @Override
        public synchronized void stopPoll(int mode) {
            enforceAccess();
            if (mode != DOOR_CARD_POLLING_MODE) {
                Log.w(TAG, "Unsupported NFC polling mode " + mode);
                return;
            }
            PollingLease previous = mPollingLease;
            if (previous != null) {
                if (SystemClock.uptimeMillis() >= previous.deadline && previous.cleanup == null) {
                    finishLease(previous, false);
                }
                if (mPollingLease != null) {
                    return;
                }
            }
            try {
                NfcAdapter adapter = NfcAdapter.getDefaultAdapter(NfcCompatApplication.this);
                if (adapter == null || !adapter.isEnabled()) {
                    return;
                }
                NfcOemExtension nfc = adapter.getNfcOemExtension();
                long timeout = Math.min(DOOR_CARD_PAUSE_MS, nfc.getMaxPausePollingTimeoutMills());
                // Let NfcService own the timeout so it also restores discovery if this process dies.
                if (timeout <= 0) {
                    return;
                }
                long deadline = SystemClock.uptimeMillis() + timeout;
                if (nfc.pausePolling(timeout) != NfcOemExtension.POLLING_STATE_CHANGE_SUCCEEDED) {
                    return;
                }
                PollingLease lease = new PollingLease(Binder.getCallingPid(), deadline, nfc);
                mPollingLease = lease;
                lease.cleanup = mCleanup.schedule(() -> expireLease(lease),
                        Math.max(0, deadline - SystemClock.uptimeMillis()), TimeUnit.MILLISECONDS);
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "Unable to pause NFC polling", e);
            }
        }

        @Override
        public synchronized void startPoll() {
            enforceAccess();
            PollingLease lease = mPollingLease;
            if (lease != null && !lease.closing && lease.ownerPid == Binder.getCallingPid()) {
                finishLease(lease, lease.seState != SeState.CLEANUP_REQUIRED);
            }
        }

        private PollingLease getCallerLease() {
            PollingLease lease = mPollingLease;
            return lease != null && !lease.closing && lease.ownerPid == Binder.getCallingPid()
                    && SystemClock.uptimeMillis() < lease.deadline ? lease : null;
        }

        private synchronized void expireLease(PollingLease lease) {
            if (mPollingLease == lease) {
                finishLease(lease, false);
            }
        }

        private void finishLease(PollingLease lease, boolean resumeEarly) {
            lease.closing = true;
            if (lease.cleanup != null) {
                lease.cleanup.cancel(false);
                lease.cleanup = null;
            }
            if (lease.seState != SeState.IDLE && setSeInterfaceActive(false) != NXP_MODE_SUCCESS) {
                lease.seState = SeState.CLEANUP_REQUIRED;
                if (!lease.cleanupRetried) {
                    lease.cleanupRetried = true;
                    lease.cleanup = mCleanup.schedule(() -> expireLease(lease),
                            SE_CLEANUP_RETRY_MS, TimeUnit.MILLISECONDS);
                }
                Log.w(TAG, "Waiting for NFC polling timeout and eSE cleanup");
                return;
            }
            mPollingLease = null;
            if (resumeEarly && SystemClock.uptimeMillis() < lease.deadline) {
                try {
                    lease.nfc.resumePolling();
                } catch (RuntimeException | LinkageError e) {
                    Log.w(TAG, "Waiting for the NFC polling timeout to restore discovery", e);
                }
            }
        }

        private NxpAdapter getNxpAdapter() throws ReflectiveOperationException {
            if (mNxpAdapter == null) {
                mNxpAdapter = new NxpAdapter();
            }
            return mNxpAdapter;
        }
    }

    private enum SeState {
        IDLE,
        ACTIVE,
        CLEANUP_REQUIRED
    }

    private static final class PollingLease {
        final int ownerPid;
        final long deadline;
        final NfcOemExtension nfc;
        ScheduledFuture<?> cleanup;
        SeState seState = SeState.IDLE;
        boolean cleanupRetried;
        boolean closing;

        PollingLease(int ownerPid, long deadline, NfcOemExtension nfc) {
            this.ownerPid = ownerPid;
            this.deadline = deadline;
            this.nfc = nfc;
        }
    }

    private final class NxpAdapter {
        final Object adapter;
        final Method activateSeInterface;
        final Method deactivateSeInterface;

        NxpAdapter() throws ReflectiveOperationException {
            NfcAdapter nfcAdapter = NfcAdapter.getDefaultAdapter(NfcCompatApplication.this);
            if (nfcAdapter == null) {
                throw new IllegalStateException("NFC is unavailable");
            }
            Class<?> type = getClassLoader().loadClass("com.nxp.nfc.NxpNfcAdapter");
            Method factory = type.getMethod("getNxpNfcAdapter", NfcAdapter.class, Context.class);
            activateSeInterface = type.getMethod("activateSeInterface");
            deactivateSeInterface = type.getMethod("deactivateSeInterface");
            adapter = factory.invoke(null, nfcAdapter, NfcCompatApplication.this);
            if (adapter == null) {
                throw new IllegalStateException("NXP adapter is unavailable");
            }
        }
    }
}
