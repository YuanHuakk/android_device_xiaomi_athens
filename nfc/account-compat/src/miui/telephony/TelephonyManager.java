// SPDX-License-Identifier: Apache-2.0

package miui.telephony;

import android.content.Context;
import android.telephony.SubscriptionManager;

/** Compatibility for the factory Xiaomi Account APK's contextless telephony API. */
public final class TelephonyManager {
    private static final TelephonyManager INSTANCE = new TelephonyManager();

    private TelephonyManager() {}

    public static TelephonyManager getDefault() {
        return INSTANCE;
    }

    public String getSimOperatorNameForSlot(int slotIndex) {
        if (slotIndex < 0) {
            return "";
        }
        try {
            int subId = SubscriptionManager.getSubscriptionId(slotIndex);
            if (!SubscriptionManager.isUsableSubscriptionId(subId)) {
                return "";
            }
            // The APK's API has no Context, so retrieve this process's Application.
            Context context = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (context == null) {
                return "";
            }
            android.telephony.TelephonyManager manager =
                    context.getSystemService(android.telephony.TelephonyManager.class);
            return manager == null ? "" : manager.createForSubscriptionId(subId).getSimOperatorName();
        } catch (ReflectiveOperationException | SecurityException | IllegalStateException
                | UnsupportedOperationException e) {
            return "";
        }
    }

    public String getSmallDeviceId() {
        // The stock APK catches this and performs its own platform-permission-checked fallback.
        throw new UnsupportedOperationException("MIUI device IDs are unavailable");
    }
}
