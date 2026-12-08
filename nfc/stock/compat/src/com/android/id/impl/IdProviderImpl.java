// SPDX-License-Identifier: Apache-2.0
package com.android.id.impl;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

/** Identifier API looked up reflectively by the original TSM SDK. */
public final class IdProviderImpl {
    private static final Uri VAID_URI = Uri.parse("content://com.miui.idprovider/vaid");

    public String getVAID(Context context) {
        try (Cursor result = context.getContentResolver().query(VAID_URI,
                new String[] {"uniform_id"}, null, null, null)) {
            if (result != null && result.moveToFirst()) {
                return result.getString(result.getColumnIndexOrThrow("uniform_id"));
            }
        } catch (IllegalArgumentException | SecurityException e) {
            Log.w("AthensTsmVaid", "VAID provider rejected the request");
        }
        return null;
    }

    // The SDK resolves all four methods during initialization.
    public String getUDID(Context context) {
        return null;
    }

    public String getOAID(Context context) {
        return null;
    }

    public String getAAID(Context context) {
        return null;
    }
}
