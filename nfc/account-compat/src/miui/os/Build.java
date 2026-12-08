// SPDX-License-Identifier: Apache-2.0

package miui.os;

import android.os.SystemProperties;

/** Build metadata used by the factory Xiaomi Account APK. */
public final class Build {
    private static final String INCREMENTAL = android.os.Build.VERSION.INCREMENTAL;
    private static final String VERSION = "(OS|V)\\d+(\\.\\d+)*\\.[A-Z]{4,}";

    public static final boolean IS_ALPHA_BUILD = false;
    public static final boolean IS_DEBUGGABLE = SystemProperties.getInt("ro.debuggable", 0) == 1;
    public static final boolean IS_DEVELOPMENT_VERSION =
            INCREMENTAL.matches("\\d+(.\\d+){2,}(-internal)?")
            || INCREMENTAL.matches("V\\d+(\\.\\d+)*\\.DEV")
            || INCREMENTAL.matches(VERSION + "\\.(BETA|DEV|PRE|PRE-OS31)");
    public static final boolean IS_INTERNATIONAL_BUILD =
            SystemProperties.get("ro.product.mod_device").contains("_global");
    public static final boolean IS_PRIVATE_BUILD =
            SystemProperties.getBoolean("ro.mi.development", false);
    public static final boolean IS_PRIVATE_WATER_MARKER = IS_PRIVATE_BUILD;
    public static final boolean IS_STABLE_VERSION =
            "user".equals(android.os.Build.TYPE) && INCREMENTAL.matches(VERSION);
    public static final boolean IS_TABLET =
            SystemProperties.get("ro.build.characteristics").contains("tablet");

    private Build() {}

    public static String getRegion() {
        return SystemProperties.get("ro.miui.region", "CN");
    }

    public static boolean checkRegion(String region) {
        return getRegion().equalsIgnoreCase(region);
    }
}
