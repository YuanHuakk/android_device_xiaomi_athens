// SPDX-License-Identifier: Apache-2.0

package com.xiaomi.account.utils;

import android.content.Intent;

/** Provides the stock account APK's intent helper on AOSP. */
public class MiuiIntent {
    public static int getMiuiFlags(Intent intent) {
        // AOSP launches the account consent and login screens without MIUI split-window flags.
        return 0;
    }
}
