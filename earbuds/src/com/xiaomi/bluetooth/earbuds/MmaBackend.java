/* SPDX-License-Identifier: Apache-2.0 */
package com.xiaomi.bluetooth.earbuds;

// Only the pinned SDK classes are loaded; the OEM Application and services never run.
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.os.Handler;
import android.util.Log;

import dalvik.system.PathClassLoader;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class MmaBackend implements EarbudsBackend {
    interface Callback {
        void onState(int mode, boolean busy, boolean error);
    }

    private static final String TAG = "AthensEarbudsMma";
    private static final String SDK = "com.xiaomi.aivsbluetoothsdk.";
    private static final int GET_TARGET_INFO = 2;
    private static final int GET_DEVICE_RUN_INFO = 9;
    private static final int REPORT_DEVICE_STATUS = 14;
    private static final int ANC_CONFIG = 11;
    private static final int MIUI_ROLE = 1;
    private static final long MODE_CONFIRM_INTERVAL_MS = 350;
    private static final int MODE_CONFIRM_ATTEMPTS = 4;
    private static final long BATTERY_POLL_INTERVAL_MS = 4000;
    private static final long BATTERY_EXPIRY_MS = 12000;
    private static final Class<?>[] NONE = new Class<?>[0];
    private static ClassLoader sLoader;
    private final Handler mHandler;
    private final Context mContext;
    private final Callback mCallback;
    private final BiConsumer<int[], Integer> mBatteryCallback;
    private final Object mEngine;
    private final Class<?> mDeviceClass, mParamClass, mCommandClass, mCallbackClass;
    private final Class<?> mEventClass, mConfigClass;
    private final Class<?> mReceiverClass, mDeviceInfoClass, mParserClass;
    private final Object mRouter, mReceiver;
    private final Object mListener;
    private BluetoothDevice mControlDevice;
    private boolean mReceiverRegistered;
    private Object mDevice;
    private BluetoothDevice mTarget;
    private BluetoothLeScanner mScanner;
    private boolean mTriedBle;
    private int mConfigType = -1;
    private int mMode = -1;
    private int mRequestedMode = -1;
    private int mModeVersion;
    private int mWriteModeVersion;
    private int mConfirmAttempts;
    private final byte[] mLevels = new byte[3];
    private boolean mClosed, mReading, mReady, mModeError;
    private boolean mHasBattery;
    private int mBatteryVersion;
    private final Runnable mPoll = () -> readMode(false);
    private final Runnable mConfirm = () -> readMode(true);
    private final Runnable mBatteryPoll = this::requestBattery;
    private final Runnable mBatteryExpiry = this::clearBattery;
    private final Runnable mConnectTimeout = this::connectionFailed;
    private final ScanCallback mScanCallback =
            new ScanCallback() {
                @Override
                public void onScanResult(int callbackType, ScanResult result) {
                    mHandler.post(() -> onBleResult(result));
                }

                @Override
                public void onScanFailed(int errorCode) {
                    mHandler.post(
                            () -> {
                                if (mScanner != null) failConnection();
                            });
                }
            };

    MmaBackend(Context context, Handler handler, Callback callback,
            BiConsumer<int[], Integer> batteryCallback)
            throws ReflectiveOperationException {
        mHandler = handler;
        mContext = context;
        mCallback = callback;
        mBatteryCallback = batteryCallback;
        if (sLoader == null) {
            final File authLibrary;
            try {
                // System-app JNI entries are symlinks into system_ext/lib64. The linker
                // checks the resolved file against this loader's native search paths.
                authLibrary =
                        new File(context.getApplicationInfo().nativeLibraryDir,
                                "libxm_bluetooth.so").getCanonicalFile();
            } catch (IOException e) {
                throw new IllegalStateException("Could not resolve earbud authentication library", e);
            }
            ClassLoader loader =
                    new PathClassLoader(
                            "/system_ext/etc/earbuds/BluetoothExtension.apk",
                            authLibrary.getParent(),
                            context.getClassLoader());
            // The OEM initializer catches UnsatisfiedLinkError and otherwise leaves every
            // authentication request silently disabled until our connection timeout.
            Class<?> auth = Class.forName(SDK + "impl.BluetoothAuth", true, loader);
            Field bootStatus = auth.getDeclaredField("mBootStatus");
            bootStatus.setAccessible(true);
            if (bootStatus.getInt(null) == -1) {
                throw new UnsatisfiedLinkError("Earbud authentication library failed to initialize");
            }
            sLoader = loader;
        }
        // DataHandler routes through this same OEM singleton, including its native auth.
        Object manager =
                type("com.xiaomi.bluetooth.mma.h")
                        .getMethod("e", Context.class)
                        .invoke(null, context);
        mEngine = call(manager, "g", NONE);
        Object config = call(mEngine, "getBluetoothConfig", NONE);
        call(
                config,
                "putBoolean",
                new Class<?>[] {String.class, boolean.class},
                "rcsp.debug_voice_file",
                false);
        mDeviceClass = type(SDK + "db.BluetoothDeviceExt");
        mParamClass = type(SDK + "protocol.rcsp.base.BaseParam");
        mCommandClass = type(SDK + "protocol.rcsp.base.CommandBase");
        mCallbackClass = type(SDK + "interfaces.CommandCallback");
        mEventClass = type(SDK + "interfaces.IBluetoothEventListener");
        mConfigClass = type(SDK + "protocol.rcsp.data.CommonConfig");
        mReceiverClass = type("com.xiaomi.bluetooth.mma.i$c");
        mDeviceInfoClass = type(SDK + "db.BluetoothDeviceInfo");
        mParserClass = type(SDK + "utils.CommonUtil$AddDataToParse");
        mRouter =
                type("com.xiaomi.bluetooth.mma.i")
                        .getMethod("e", Context.class)
                        .invoke(null, context);
        mReceiver =
                proxy(
                        mReceiverClass,
                        (name, args) -> {
                            if (name.equals("c")
                                    && mControlDevice != null
                                    && mControlDevice.equals(args[0])) {
                                onControlData((byte[]) args[1]);
                            }
                        });
        mListener =
                proxy(
                        mEventClass,
                        (name, args) -> {
                            if (mClosed
                                    || mDevice == null
                                    || args == null
                                    || args.length == 0
                                    || !isCurrentDevice(args[0])) return;
                            if (name.equals("onConnection")) {
                                int state = (Integer) args[1];
                                if (state == 4 && !mReady) {
                                    mDevice = args[0];
                                    mReady = true;
                                    mHandler.removeCallbacks(mConnectTimeout);
                                    try {
                                        registerControlReceiver();
                                        discover();
                                        requestBattery();
                                    } catch (ReflectiveOperationException | RuntimeException e) {
                                        Log.w(TAG, "Could not register earbud reply receiver", e);
                                        failConnection();
                                    }
                                } else if (state == 0 || state == 5) {
                                    if (mReady) failConnection();
                                    else connectionFailed();
                                }
                            } else if (name.equals("onDeviceCommand")) {
                                onNotification(args[1]);
                            }
                        });
        call(mEngine, "addEventListener", new Class<?>[] {mEventClass}, mListener);
    }

    private void registerControlReceiver() throws ReflectiveOperationException {
        int channel = (Integer) call(mDevice, "getChannelType", NONE);
        mControlDevice =
                (BluetoothDevice)
                        call(mDevice, channel == 0 ? "getBleDevice" : "getEdrDevice", NONE);
        int vendor = (Integer) call(mDevice, "getVendorID", NONE);
        int product = (Integer) call(mDevice, "getProductID", NONE);
        // Post-auth packets are routed by role, not back to the SDK's pending commands.
        // Register only after connection so m() reuses the authenticated control channel.
        call(
                mRouter,
                "m",
                new Class<?>[] {
                    BluetoothDevice.class, int.class, int.class, int.class, mReceiverClass
                },
                mControlDevice, vendor, product, MIUI_ROLE, mReceiver);
        mReceiverRegistered = true;
        // The SDK forwards role-7 broadcasts only to active clients on SPP.
        if (!(Boolean) call(mRouter, "o", new Class<?>[] {BluetoothDevice.class, int.class},
                mControlDevice, MIUI_ROLE)) {
            Log.w(TAG, "Could not subscribe to earbud broadcasts");
        }
    }

    private void onControlData(byte[] data) {
        try {
            Object devices = call(mEngine, "getConnectDeviceManager", NONE);
            Object info =
                    call(devices, "getBluetoothDeviceInfo",
                            new Class<?>[] {BluetoothDevice.class}, mControlDevice);
            if (info == null) return;
            Object handler = call(info, "getSendDataHandler", NONE);
            if (handler == null) return;
            Object parser = call(handler, "getRecvDataInterFace", NONE);
            // Invoke the public contract; its anonymous implementation is package-private.
            mParserClass.getMethod("addData", mDeviceInfoClass, byte[].class)
                    .invoke(parser, info, data);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "Could not deliver earbud reply to SDK", e);
            failConnection();
        }
    }

    @Override
    public void connect(BluetoothDevice device) throws ReflectiveOperationException {
        mTarget = device;
        mDevice =
                mDeviceClass
                        .getConstructor(BluetoothDevice.class, BluetoothDevice.class)
                        .newInstance(null, device);
        call(mDevice, "setChannelType", new Class<?>[] {int.class}, 1);
        call(mDevice, "setIsDirectlyConnectSpp", new Class<?>[] {boolean.class}, true);
        mHandler.postDelayed(mConnectTimeout, 15000);
        int result = (Integer) call(mEngine, "connect", new Class<?>[] {mDeviceClass}, mDevice);
        if (result != 0) connectionFailed();
    }

    private boolean isCurrentDevice(Object reported) {
        if (reported == null) return false;
        try {
            // The SDK fills vendor/product IDs during auth, so equals() is unsuitable.
            int channel = (Integer) call(mDevice, "getChannelType", NONE);
            if ((Integer) call(reported, "getChannelType", NONE) != channel) return false;
            String address = (String) call(mDevice, "getAddress", NONE);
            return address != null && address.equals(call(reported, "getAddress", NONE));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private void onNotification(Object command) {
        try {
            int opcode = (Integer) call(command, "getOpCode", NONE);
            if (opcode != REPORT_DEVICE_STATUS && opcode != 244) return;
            Object param = call(command, "getParam", NONE);
            if (param == null) return;
            byte[] raw = (byte[]) call(param, "getParamData", NONE);
            if (opcode == 244) {
                if (raw == null || raw.length < 3) return;
                int type = ((raw[1] & 0xff) << 8) | (raw[2] & 0xff);
                // Only consume ANC notifications; other configs have different ack rules.
                if (type != ANC_CONFIG) return;
                if (raw.length == 5 && raw[0] == 4) {
                    rememberLevel(raw[3], raw[4]);
                }
            }
            int type = (Integer) call(command, "getType", NONE);
            if (type == 2 || type == 3) {
                call(
                        mEngine,
                        "sendCmdResponse",
                        new Class<?>[] {mDeviceClass, mCommandClass},
                        mDevice,
                        command);
            }
            if (opcode == REPORT_DEVICE_STATUS) {
                updateBattery(param);
                int mode = parseMode(raw, 4);
                if (mode >= 0) {
                    mModeVersion++;
                    recordMode(mode);
                    if (mConfigType >= 0 && mRequestedMode < 0) publishMode();
                }
            } else if (mConfigType >= 0 && mRequestedMode < 0) {
                // Config notifications can change level preferences. Query the running mode.
                readMode(false);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not handle earbud state notification", e);
        }
    }

    private void requestBattery() {
        if (mClosed) return;
        int version = mBatteryVersion;
        try {
            // The stock target-info command returns the three component battery levels.
            send(
                    GET_TARGET_INFO,
                    null,
                    response -> {
                        // A notification received during this read describes a newer sample.
                        if (mBatteryVersion == version) updateBattery(response);
                        scheduleBatteryRead();
                    });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not query earbud battery levels", e);
            scheduleBatteryRead();
        }
    }

    private void scheduleBatteryRead() {
        mHandler.removeCallbacks(mBatteryPoll);
        mHandler.postDelayed(mBatteryPoll, BATTERY_POLL_INTERVAL_MS);
    }

    private void updateBattery(Object state) {
        if (state == null) return;
        try {
            int[] raw = (int[]) call(state, "getMulQuantity", NONE);
            if (raw == null || raw.length != 3) return;
            int[] levels = new int[raw.length];
            int chargingMask = 0;
            for (int i = 0; i < raw.length; i++) {
                // Stock layout is left, right, case. Bit 7 indicates charging.
                int level = raw[i] & 0x7f;
                levels[i] = level <= 100 ? level : BluetoothDevice.BATTERY_LEVEL_UNKNOWN;
                if (levels[i] >= 0 && (raw[i] & 0x80) != 0) chargingMask |= 1 << i;
            }
            mBatteryVersion++;
            mHasBattery = true;
            mHandler.removeCallbacks(mBatteryExpiry);
            mHandler.postDelayed(mBatteryExpiry, BATTERY_EXPIRY_MS);
            mBatteryCallback.accept(levels, chargingMask);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not read earbud battery levels", e);
        }
    }

    private void clearBattery() {
        if (!mHasBattery) return;
        mHasBattery = false;
        int unknown = BluetoothDevice.BATTERY_LEVEL_UNKNOWN;
        mBatteryCallback.accept(new int[] {unknown, unknown, unknown}, 0);
    }

    private void connectionFailed() {
        if (mClosed) return;
        if (mTriedBle) {
            failConnection();
            return;
        }
        mTriedBle = true;
        mHandler.removeCallbacks(mConnectTimeout);
        try {
            if (mDevice != null) {
                call(mEngine, "disconnectChannel", new Class<?>[] {mDeviceClass}, mDevice);
                mDevice = null;
            }
            BluetoothManager manager = mContext.getSystemService(BluetoothManager.class);
            mScanner = manager.getAdapter().getBluetoothLeScanner();
            if (mScanner == null) {
                failConnection();
                return;
            }
            // Own scan callback: stopping it does not cancel another app's discovery.
            mScanner.startScan(mScanCallback);
            mHandler.postDelayed(mConnectTimeout, 10000);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            failConnection();
        }
    }

    private void onBleResult(ScanResult result) {
        if (mClosed || mScanner == null || result.getScanRecord() == null) return;
        try {
            Class<?> messageClass = type(SDK + "db.BleScanMessage");
            Object info = messageClass.getConstructor().newInstance();
            boolean parsed =
                    (Boolean)
                            type(SDK + "utils.ParseScanData")
                                    .getMethod("parseBleScanMsg", byte[].class, messageClass)
                                    .invoke(null, result.getScanRecord().getBytes(), info);
            if (!parsed) return;
            byte[] address = (byte[]) call(info, "getDeviceEdrAddress", NONE);
            String edr =
                    address != null && address.length == 6
                            ? (String)
                                    type(SDK + "utils.CHexConver")
                                            .getMethod("hexDataCovetToAddress", byte[].class)
                                            .invoke(null, address)
                            : result.getDevice().getAddress();
            // Names and proximity are insufficient to select someone else's earbud.
            if (!mTarget.getAddress().equalsIgnoreCase(edr)) return;
            stopBleScan();
            mHandler.removeCallbacks(mConnectTimeout);
            int vendor = (Integer) call(info, "getVendorID", NONE);
            int product = (Integer) call(info, "getProductID", NONE);
            mDevice =
                    mDeviceClass
                            .getConstructor(
                                    BluetoothDevice.class,
                                    int.class,
                                    int.class,
                                    byte[].class,
                                    int.class)
                            .newInstance(
                                    result.getDevice(), vendor, product, address, result.getRssi());
            call(mDevice, "setEdrDevice", new Class<?>[] {BluetoothDevice.class}, mTarget);
            call(mDevice, "setEdrAddress", new Class<?>[] {String.class}, mTarget.getAddress());
            call(mDevice, "setType", new Class<?>[] {int.class}, 3);
            call(mDevice, "setChannelType", new Class<?>[] {int.class}, 0);
            call(mDevice, "setIsConnectWithPair", new Class<?>[] {boolean.class}, false);
            mHandler.postDelayed(mConnectTimeout, 15000);
            int code = (Integer) call(mEngine, "connect", new Class<?>[] {mDeviceClass}, mDevice);
            if (code != 0) failConnection();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not use BLE control advertisement", e);
            failConnection();
        }
    }

    private void stopBleScan() {
        if (mScanner != null) {
            try {
                mScanner.stopScan(mScanCallback);
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not stop earbud scan", e);
            }
            mScanner = null;
        }
    }

    private void discover() {
        if (mClosed) return;
        try {
            Object param = newParam("GetDeviceConfigParam", int[].class, new int[] {ANC_CONFIG});
            send(
                    243,
                    param,
                    response -> {
                        mConfigType = readLevelConfig(response) ? ANC_CONFIG : 0;
                        readMode(false);
                    });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            mConfigType = 0;
            readMode(false);
        }
    }

    @Override
    public void setMode(int mode) {
        if (mClosed || mRequestedMode >= 0 || mConfigType < 0 || mMode < 0
                || mode < 0 || mode > 2) return;
        mRequestedMode = mode;
        mModeError = false;
        mHandler.removeCallbacks(mPoll);
        publishMode();
        if (!mReading) writeMode();
    }

    private void writeMode() {
        int mode = mRequestedMode;
        mWriteModeVersion = mModeVersion;
        mConfirmAttempts = MODE_CONFIRM_ATTEMPTS;
        try {
            Object param;
            int opcode;
            if (mConfigType == 0) {
                param =
                        newParam(
                                "SetTargetInfoParam", byte[].class, new byte[] {2, 4, (byte) mode});
                opcode = 8;
            } else {
                Object config =
                        mConfigClass
                                .getConstructor(int.class, int.class, byte[].class)
                                .newInstance(
                                        4, mConfigType, new byte[] {(byte) mode, mLevels[mode]});
                Object configs = Array.newInstance(mConfigClass, 1);
                Array.set(configs, 0, config);
                param = newParam("SetDeviceConfigParam", configs.getClass(), configs);
                opcode = 242;
            }
            send(
                    opcode,
                    param,
                    response -> mHandler.postDelayed(mConfirm, MODE_CONFIRM_INTERVAL_MS));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not request earbud noise mode", e);
            finishWrite(true);
        }
    }

    private void readMode(boolean confirming) {
        if (mClosed || mReading || mConfigType < 0) return;
        mHandler.removeCallbacks(mPoll);
        mReading = true;
        int version = mModeVersion;
        try {
            send(
                    GET_DEVICE_RUN_INFO,
                    newParam("GetDeviceRunInfoParam", int.class, -1),
                    response -> finishRead(readRunningMode(response), version, confirming));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not query running noise mode", e);
            finishRead(-1, version, confirming);
        }
    }

    private void finishRead(int mode, int version, boolean confirming) {
        mReading = false;
        if (mode >= 0 && version == mModeVersion) recordMode(mode);
        if (confirming) {
            // A config read or ACK alone can precede the DSP's actual mode change.
            boolean fresh = mode >= 0 || mModeVersion != mWriteModeVersion;
            boolean confirmed = fresh && mMode == mRequestedMode;
            if (confirmed || --mConfirmAttempts == 0) {
                finishWrite(!confirmed);
            } else {
                mHandler.postDelayed(mConfirm, MODE_CONFIRM_INTERVAL_MS);
            }
        } else if (mRequestedMode >= 0) {
            writeMode();
        } else {
            publishMode();
            scheduleRead();
        }
    }

    private void finishWrite(boolean error) {
        if (error) {
            Log.w(TAG, "Noise mode " + mRequestedMode + " unconfirmed, running mode is " + mMode);
        }
        mRequestedMode = -1;
        mModeError = error;
        publishMode();
        scheduleRead();
    }

    private void scheduleRead() {
        if (mClosed) return;
        mHandler.removeCallbacks(mPoll);
        mHandler.postDelayed(mPoll, 3000);
    }

    private boolean readLevelConfig(Object response) {
        if (response == null) return false;
        try {
            Object configs = call(response, "getConfigs", NONE);
            if (configs == null) return false;
            for (int i = 0; i < Array.getLength(configs); i++) {
                Object config = Array.get(configs, i);
                if ((Integer) call(config, "getType", NONE) != ANC_CONFIG) continue;
                byte[] value = (byte[]) call(config, "getValue", NONE);
                return value != null && value.length == 2 && rememberLevel(value[0], value[1]);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "Invalid ANC configuration", e);
        }
        return false;
    }

    private boolean rememberLevel(int mode, byte level) {
        if (mode < 0 || mode >= mLevels.length) return false;
        mLevels[mode] = level;
        return true;
    }

    private int readRunningMode(Object response) {
        if (response == null) return -1;
        try {
            return parseMode((byte[]) call(response, "getRawData", NONE), 9);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "Invalid running ANC state", e);
            return -1;
        }
    }

    private static int parseMode(byte[] raw, int attribute) {
        if (raw == null) return -1;
        for (int offset = 0; offset < raw.length; ) {
            int size = raw[offset] & 0xff;
            if (size < 1 || offset + size + 1 > raw.length) return -1;
            // The SDK getters default to off even if the ANC field is missing.
            if (size == 2 && (raw[offset + 1] & 0xff) == attribute) {
                int mode = raw[offset + 2] & 0xff;
                return mode <= 2 ? mode : -1;
            }
            offset += size + 1;
        }
        return -1;
    }

    private void recordMode(int mode) {
        if (mMode != mode) mModeError = false;
        mMode = mode;
    }

    private void publishMode() {
        mCallback.onState(mMode, mRequestedMode >= 0, mModeError);
    }

    private void send(int opcode, Object param, Consumer<Object> result)
            throws ReflectiveOperationException {
        Object command =
                call(
                        mEngine,
                        "createCmdByType",
                        new Class<?>[] {mDeviceClass, int.class, mParamClass},
                        mDevice,
                        opcode,
                        param);
        boolean[] completed = {false};
        Runnable deadline =
                () -> {
                    if (!mClosed && !completed[0]) {
                        completed[0] = true;
                        result.accept(null);
                    }
                };
        Object callback =
                proxy(
                        mCallbackClass,
                        (name, args) -> {
                            if (mClosed || completed[0]) return;
                            completed[0] = true;
                            mHandler.removeCallbacks(deadline);
                            Object response = null;
                            if (name.equals("onCommandResponse")) {
                                try {
                                    Object reply = args[1];
                                    if ((Integer) call(reply, "getStatus", NONE) == 0) {
                                        response = call(reply, "getResponse", NONE);
                                        if (response == null) response = reply;
                                    }
                                } catch (ReflectiveOperationException | RuntimeException e) {
                                    Log.w(TAG, "Invalid command reply", e);
                                }
                            }
                            result.accept(response);
                        });
        call(
                mEngine,
                "sendCmdAsync",
                new Class<?>[] {mDeviceClass, mCommandClass, int.class, mCallbackClass},
                mDevice,
                command,
                2000,
                callback);
        mHandler.postDelayed(deadline, 8000);
    }

    private void failConnection() {
        if (mClosed) return;
        clearBattery();
        mCallback.onState(-1, false, true);
        close();
    }

    @Override
    public void close() {
        if (mClosed) return;
        mClosed = true;
        stopBleScan();
        mHandler.removeCallbacks(mPoll);
        mHandler.removeCallbacks(mConfirm);
        mHandler.removeCallbacks(mBatteryPoll);
        mHandler.removeCallbacks(mBatteryExpiry);
        mHandler.removeCallbacks(mConnectTimeout);
        try {
            call(mEngine, "removeEventListener", new Class<?>[] {mEventClass}, mListener);
            if (mReceiverRegistered) {
                call(mRouter, "r", new Class<?>[] {BluetoothDevice.class, int.class},
                        mControlDevice, MIUI_ROLE);
                mReceiverRegistered = false;
            }
            if (mDevice != null) {
                // disconnect() also drops A2DP/HFP; release only the control channel.
                call(mEngine, "disconnectChannel", new Class<?>[] {mDeviceClass}, mDevice);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not release control channel", e);
        }
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return sLoader.loadClass(name);
    }

    private Object newParam(String name, Class<?> argument, Object value)
            throws ReflectiveOperationException {
        return type(SDK + "protocol.rcsp.param." + name)
                .getConstructor(argument)
                .newInstance(value);
    }

    private static Object call(Object target, String name, Class<?>[] parameters, Object... args)
            throws ReflectiveOperationException {
        return target.getClass().getMethod(name, parameters).invoke(target, args);
    }

    private interface Event {
        void accept(String name, Object[] arguments);
    }

    private Object proxy(Class<?> contract, Event event) {
        return Proxy.newProxyInstance(
                sLoader,
                new Class<?>[] {contract},
                (object, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        switch (method.getName()) {
                            case "hashCode":
                                return System.identityHashCode(object);
                            case "equals":
                                return object == args[0];
                            case "toString":
                                return TAG;
                            default:
                                return null;
                        }
                    }
                    mHandler.post(
                            () -> {
                                if (!mClosed) event.accept(method.getName(), args);
                            });
                    return null;
                });
    }
}
