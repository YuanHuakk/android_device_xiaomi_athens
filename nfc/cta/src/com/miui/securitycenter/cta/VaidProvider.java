// SPDX-License-Identifier: Apache-2.0
package com.miui.securitycenter.cta;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.util.Log;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Exposes the local VAID fallback to the unmodified 406 TSM client. */
public final class VaidProvider extends ContentProvider {
    private static final String TAG = "AthensTsmVaid";
    private static final Uri VAID_URI = Uri.parse("content://com.miui.idprovider/vaid");
    private static final String TSM_PACKAGE = "com.miui.tsmclient";
    private static final String STOCK_TSM_APK =
            "/system_ext/app/AthensStockMITSMClient/MITSMClient.apk";
    private static final String SEED_KEY = "VAID_0";
    private static final int SEED_BYTES = 32;
    private static final int VAID_DIGEST_BYTES = 8;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    @SuppressWarnings("deprecation") // The OEM fallback hashes the legacy certificate list.
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        if (!VAID_URI.equals(uri) || !TSM_PACKAGE.equals(getCallingPackage())) {
            return null;
        }
        final Context context = requireContext();
        final PackageInfo caller;
        try {
            caller = context.getPackageManager().getPackageInfo(TSM_PACKAGE,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES
                            | PackageManager.GET_SIGNATURES));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
        final ApplicationInfo app = caller.applicationInfo;
        final Signature[] signers = caller.signingInfo == null
                ? null : caller.signingInfo.getApkContentsSigners();
        if (app == null || app.uid != Binder.getCallingUid()
                || (app.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || (app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                || !STOCK_TSM_APK.equals(app.sourceDir)
                || signers == null || signers.length != 1
                || !TsmDeclaration.hasStockSigner(signers[0].toByteArray())
                || caller.signatures == null || caller.signatures.length == 0) {
            return null;
        }
        final String value = loadOrIssue(context, caller.signatures);
        if (value == null) {
            return null;
        }
        final MatrixCursor cursor = new MatrixCursor(new String[] {"uniform_id"}, 1);
        cursor.addRow(new String[] {value});
        Log.i(TAG, "Local VAID provided to original TSM");
        return cursor;
    }

    private synchronized String loadOrIssue(Context context, Signature[] signatures) {
        final SharedPreferences preferences = context.getSharedPreferences("tsm_vaid",
                Context.MODE_PRIVATE);
        final String storedValue = preferences.getString(TSM_PACKAGE, null);
        if (storedValue != null) {
            return storedValue;
        }
        try {
            final HexFormat hex = HexFormat.of();
            final String storedSeed = preferences.getString(SEED_KEY, null);
            final byte[] seed;
            if (storedSeed == null) {
                seed = new byte[SEED_BYTES];
                new SecureRandom().nextBytes(seed);
            } else {
                seed = hex.parseHex(storedSeed);
            }
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(seed, "HmacSHA256"));
            final ByteBuffer length = ByteBuffer.allocate(Integer.BYTES);
            for (Signature signature : signatures) {
                final byte[] certificate = signature.toByteArray();
                length.putInt(0, certificate.length);
                mac.update(length.array());
                mac.update(certificate);
            }
            final String value = hex.formatHex(mac.doFinal(), 0, VAID_DIGEST_BYTES);
            return preferences.edit().putString(SEED_KEY, hex.formatHex(seed))
                    .putString(TSM_PACKAGE, value).commit() ? value : null;
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            Log.w(TAG, "Could not issue local VAID");
            return null;
        }
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
