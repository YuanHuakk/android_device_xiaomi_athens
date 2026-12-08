// SPDX-License-Identifier: Apache-2.0

package com.xiaomi.account.utils;

import android.os.SystemProperties;
import miui.os.Build;

/** Preserves the account APK's metadata API for devices without a MIUI version property. */
public final class MiuiBuild {
    public static final boolean IS_TABLET = Build.IS_TABLET;
    public static final boolean IS_INTERNATIONAL_BUILD = Build.IS_INTERNATIONAL_BUILD;
    public static final boolean IS_PRIVATE_BUILD = Build.IS_PRIVATE_BUILD;
    public static final boolean IS_STABLE_VERSION = Build.IS_STABLE_VERSION;
    public static final boolean IS_ALPHA_BUILD = Build.IS_ALPHA_BUILD;
    public static final boolean IS_DEVELOPMENT_VERSION = Build.IS_DEVELOPMENT_VERSION;
    public static final boolean IS_DEBUGGABLE = Build.IS_DEBUGGABLE;

    private MiuiBuild() {}

    public static String getMiOSVersion() {
        return SystemProperties.get("ro.mi.os.version.name");
    }

    public static String getMiuiVersion() {
        return SystemProperties.get("ro.miui.ui.version.name");
    }

    public static int getMiuiVersionCode() {
        return SystemProperties.getInt("ro.miui.ui.version.code", 0);
    }

    public static String getRegion() {
        return Build.getRegion();
    }

    public static boolean isMiOSOrMiuiSystem() {
        // The stock account implementation uses this to select its own MIUI code paths.
        return true;
    }

    public static boolean isPrivateWaterMarker() {
        return Build.IS_PRIVATE_WATER_MARKER;
    }

    public static boolean isRegion(String region) {
        return Build.checkRegion(region);
    }
}
