// SPDX-License-Identifier: Apache-2.0

package com.xiaomi.account.utils;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

/** Provides the stock account APK's device name helper on AOSP. */
public class MiuiSettings {
    public static String getDeviceName(Context context) {
        String deviceName = Settings.Global.getString(
                context.getContentResolver(), Settings.Global.DEVICE_NAME);
        return deviceName == null || deviceName.isEmpty() ? Build.MODEL : deviceName;
    }
}
