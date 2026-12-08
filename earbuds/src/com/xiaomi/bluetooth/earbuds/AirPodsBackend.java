/* SPDX-License-Identifier: Apache-2.0 */
package com.xiaomi.bluetooth.earbuds;

// Uses the 406 initialization and control packets, independently of the MMA SDK.
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AirPodsBackend implements EarbudsBackend {
    interface Callback {
        void onState(int mode, int modeMask, boolean busy, boolean error);
    }

    private static final String TAG = "AthensAirPods";
    private static final Set<String> ANC_MODELS =
            Set.of("1B20", "0E20", "1420", "2420", "2720", "0A20", "1F20");
    private static final byte[] CONTROL = {4, 0, 4, 0, 9, 0};
    private static final byte[][] INITIALIZATION = {
        {0, 0, 4, 0, 1, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {4, 0, 4, 0, 15, 0, -1, -1, -2, -1},
        {4, 0, 4, 0, 15, 0, -1, -1, -1, -1},
        {4, 0, 4, 0, 9, 0, 0x34, 1, 0, 0, 0},
    };

    private final Handler mHandler;
    private final Callback mCallback;
    private final Object mSocketLock = new Object();
    private final ExecutorService mWriter =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread thread = new Thread(r, "AthensAirPodsWrite");
                        thread.setDaemon(true);
                        return thread;
                    });
    private BluetoothSocket mSocket;
    private Thread mReader;
    private volatile boolean mClosed;
    private int mMode = -1;
    private int mMask = 7;
    private int mRequestedMode = -1;
    private final Runnable mConnectionTimeout = () -> disconnected(null);
    private final Runnable mWriteTimeout = this::onWriteTimeout;

    AirPodsBackend(Handler handler, Callback callback) {
        mHandler = handler;
        mCallback = callback;
    }

    private void onWriteTimeout() {
        if (!mClosed && mRequestedMode >= 0) {
            mRequestedMode = -1;
            mCallback.onState(mMode, mMask, false, true);
        }
    }

    static boolean supportsAnc(int productId) {
        // DIP provides a numeric ID; the 406 model table uses its little-endian bytes.
        String code =
                String.format(Locale.ROOT, "%02X%02X", productId & 0xff, (productId >>> 8) & 0xff);
        return ANC_MODELS.contains(code);
    }

    @Override
    public void connect(BluetoothDevice device) {
        mHandler.postDelayed(mConnectionTimeout, 5000);
        mReader = new Thread(() -> readConnection(device), "AthensAirPodsRead");
        mReader.setDaemon(true);
        mReader.start();
    }

    private void readConnection(BluetoothDevice device) {
        try {
            BluetoothSocket socket = device.createL2capSocket(0x1001);
            socket.setL2capBasicMode(true);
            synchronized (mSocketLock) {
                if (mClosed) {
                    socket.close();
                    return;
                }
                mSocket = socket;
            }
            socket.connect();
            mHandler.post(
                    () -> {
                        if (mClosed) return;
                        mHandler.removeCallbacks(mConnectionTimeout);
                        // A connected socket is insufficient; require an actual listening-mode
                        // reply.
                        mHandler.postDelayed(mConnectionTimeout, 8000);
                        initialize();
                    });
            InputStream input = socket.getInputStream();
            byte[] chunk = new byte[4096];
            byte[] pending = new byte[0];
            while (!mClosed) {
                int size = input.read(chunk);
                if (size < 0) throw new IOException("Control channel ended");
                if (size == 0) continue;
                int oldSize = pending.length;
                pending = Arrays.copyOf(pending, oldSize + size);
                System.arraycopy(chunk, 0, pending, oldSize, size);
                int consumed = 0;
                for (int i = 0; i + CONTROL.length <= pending.length; ) {
                    if (!matchesControl(pending, i)) {
                        consumed = ++i;
                        continue;
                    }
                    if (i + 11 > pending.length) break;
                    if ((pending[i + 6] & 0xff) == 0x0d) {
                        int raw = pending[i + 7] & 0xff;
                        if (raw >= 1 && raw <= 4) {
                            mHandler.post(() -> onMode(raw - 1));
                        }
                    }
                    i += 11;
                    consumed = i;
                }
                pending = Arrays.copyOfRange(pending, consumed, pending.length);
            }
        } catch (IOException | RuntimeException e) {
            mHandler.post(() -> disconnected(e));
        }
    }

    private static boolean matchesControl(byte[] bytes, int offset) {
        for (int i = 0; i < CONTROL.length; i++) {
            if (bytes[offset + i] != CONTROL[i]) return false;
        }
        return true;
    }

    private void initialize() {
        mWriter.execute(
                () -> {
                    try {
                        for (byte[] packet : INITIALIZATION) {
                            Thread.sleep(100);
                            if (mClosed) return;
                            write(packet);
                        }
                    } catch (IOException | RuntimeException e) {
                        mHandler.post(() -> disconnected(e));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
    }

    private void onMode(int mode) {
        if (mClosed) return;
        mHandler.removeCallbacks(mConnectionTimeout);
        mMode = mode;
        // Adaptive is exposed only after this device actually reports it.
        mMask |= 1 << mode;
        if (mRequestedMode == mode) {
            mRequestedMode = -1;
            mHandler.removeCallbacks(mWriteTimeout);
        }
        mCallback.onState(mMode, mMask, mRequestedMode >= 0, false);
    }

    @Override
    public void setMode(int mode) {
        if (mClosed
                || mMode < 0
                || mRequestedMode >= 0
                || mode < 0
                || mode > 3
                || (mMask & (1 << mode)) == 0) return;
        mRequestedMode = mode;
        mCallback.onState(mMode, mMask, true, false);
        mHandler.postDelayed(mWriteTimeout, 4000);
        byte[] packet = {4, 0, 4, 0, 9, 0, 0x0d, (byte) (mode + 1), 0, 0, 0};
        mWriter.execute(
                () -> {
                    try {
                        if (!mClosed) write(packet);
                    } catch (IOException | RuntimeException e) {
                        mHandler.post(() -> disconnected(e));
                    }
                });
    }

    private void write(byte[] packet) throws IOException {
        BluetoothSocket socket;
        synchronized (mSocketLock) {
            socket = mSocket;
        }
        if (socket == null) throw new IOException("No control socket");
        socket.getOutputStream().write(packet);
        socket.getOutputStream().flush();
    }

    private void disconnected(Exception error) {
        if (mClosed) return;
        if (error != null) Log.w(TAG, "Control connection unavailable", error);
        mCallback.onState(-1, 0, false, true);
        close();
    }

    @Override
    public void close() {
        synchronized (mSocketLock) {
            if (mClosed) return;
            mClosed = true;
            if (mSocket != null) {
                try {
                    mSocket.close();
                } catch (IOException e) {
                    Log.w(TAG, "Could not close control socket", e);
                }
                mSocket = null;
            }
        }
        mHandler.removeCallbacks(mConnectionTimeout);
        mHandler.removeCallbacks(mWriteTimeout);
        mWriter.shutdownNow();
        if (mReader != null) mReader.interrupt();
    }
}
