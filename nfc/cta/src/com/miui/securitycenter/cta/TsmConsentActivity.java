// SPDX-License-Identifier: Apache-2.0
package com.miui.securitycenter.cta;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.BadParcelableException;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.miui.securitycenter.R;

import java.util.Arrays;

public final class TsmConsentActivity extends Activity {
    private static final String TAG = "AthensXiaomiConsent";
    private static final String TSM_PACKAGE = "com.miui.tsmclient";
    private static final String ACCOUNT_PACKAGE = "com.xiaomi.account";
    private static final String CAMERA_PACKAGE = "com.android.camera";
    private static final String NFC_PACKAGE = "com.android.nfc";
    private static final String COMPAT_TSM_APK =
            "/system_ext/app/AthensMITSMClient/MITSMClient.apk";
    private static final String NFC_APK_PREFIX = "/apex/com.android.nfcservices/priv-app/NfcNciApex@";
    private static final String NFC_APK_SUFFIX = "/NfcNciApex.apk";
    private static final String CAMERA_APK =
            "/system_ext/priv-app/MiuiCameraAthens/MiuiCamera.apk";
    private static final String ACTION_CAMERA_DECLARE =
            "miui.intent.action.SYSTEM_PERMISSION_DECLARE";
    private static final String ACTION_CAMERA_DECLARE_NEW =
            "miui.intent.action.SYSTEM_PERMISSION_DECLARE_NEW";
    private static final int RESULT_CALLER_REJECTED = -2;
    private static final int RESULT_USER_DECLINED = 666;
    private static final int[] TSM_LABELS = {
        R.string.location, R.string.sms, R.string.phone_number,
    };
    private static final int[] ACCOUNT_LABELS = {
        R.string.phone_state, R.string.phone_calls, R.string.location, R.string.sms,
        R.string.storage, R.string.bluetooth, R.string.optional_camera,
    };
    private static final String[] CAMERA_PERMISSIONS = {
        "android.permission-group.CAMERA",
        "android.permission-group.READ_MEDIA_VISUAL",
        "android.permission-group.READ_MEDIA_AURAL",
        "android.permission-group.MICROPHONE",
    };
    private static final int[] CAMERA_LABELS = {
        R.string.camera, R.string.photos_and_videos, R.string.music_and_audio, R.string.microphone,
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        getWindow().setHideOverlayWindows(true);

        final String caller = getCallingPackage();
        if (!isTrustedCaller(caller)) {
            if (TSM_PACKAGE.equals(caller)) {
                setResult(RESULT_CALLER_REJECTED);
            }
            finish();
            return;
        }

        final boolean account = ACCOUNT_PACKAGE.equals(caller);
        if (account) {
            setResult(RESULT_USER_DECLINED);
        }
        try {
            final Intent request = getIntent();
            if (account) {
                showAccountDeclaration(caller, request);
                return;
            }
            if (CAMERA_PACKAGE.equals(caller)) {
                showCameraDeclaration(caller, request);
                return;
            }
            final TsmDeclaration declaration = TsmDeclaration.parse(request.getAction(),
                    request.getStringExtra("all_purpose"), request.getStringExtra("privacy_policy"),
                    request.getStringExtra("user_agreement"),
                    request.getBooleanExtra("optional_perm_show", true),
                    request.getStringArrayExtra("runtime_perm"),
                    request.getStringArrayExtra("runtime_perm_desc"),
                    request.getStringArrayExtra("optional_perm"),
                    request.getStringArrayExtra("optional_perm_desc"));
            if (declaration == null) {
                finish();
                return;
            }
            showDeclaration(caller, R.string.declaration_title, declaration.purpose(),
                    TSM_LABELS, new String[] {
                            declaration.location(), declaration.sms(), declaration.phoneNumber(),
                    }, TsmDeclaration.PRIVACY_POLICY, TsmDeclaration.USER_AGREEMENT);
        } catch (BadParcelableException | ClassCastException e) {
            finish();
        }
    }

    private void showAccountDeclaration(String caller, Intent request) {
        final AccountDeclaration declaration = AccountDeclaration.parse(request.getAction(),
                request.getStringExtra("all_purpose"), request.getStringExtra("privacy_policy"),
                request.getStringExtra("user_agreement"),
                request.getBooleanExtra("mandatory_permission", true),
                request.getBooleanExtra("show_read_phone", false),
                request.getStringArrayExtra("runtime_perm"),
                request.getStringArrayExtra("runtime_perm_desc"),
                request.getStringArrayExtra("optional_perm"),
                request.getStringArrayExtra("optional_perm_desc"));
        if (declaration == null) {
            finish();
            return;
        }
        final String[] descriptions = new String[ACCOUNT_LABELS.length];
        final String[] runtime = declaration.runtimeDescriptions();
        System.arraycopy(runtime, 0, descriptions, 0, runtime.length);
        descriptions[runtime.length] = declaration.optionalDescription();
        showDeclaration(caller, R.string.account_title, declaration.purpose(), ACCOUNT_LABELS,
                descriptions, declaration.privacyPolicy(), declaration.userAgreement());
    }

    private void showCameraDeclaration(String caller, Intent request) {
        final String action = request.getAction();
        final String purpose = request.getStringExtra("all_purpose");
        final String[] descriptions = request.getStringArrayExtra("runtime_perm_desc");
        if ((!ACTION_CAMERA_DECLARE.equals(action) && !ACTION_CAMERA_DECLARE_NEW.equals(action))
                || !Arrays.equals(CAMERA_PERMISSIONS, request.getStringArrayExtra("runtime_perm"))
                || purpose == null || purpose.isBlank()
                || descriptions == null || descriptions.length != CAMERA_PERMISSIONS.length) {
            finish();
            return;
        }
        for (String description : descriptions) {
            if (description == null || description.isBlank()) {
                finish();
                return;
            }
        }
        showDeclaration(caller, R.string.camera_title, purpose, CAMERA_LABELS, descriptions,
                getString(R.string.camera_privacy_policy_url),
                getString(R.string.camera_user_agreement_url));
    }

    private boolean isTrustedCaller(String caller) {
        // Check both the real result recipient and the real launcher. A forwarded result
        // can otherwise name a trusted recipient even if another package launched us.
        if (!TSM_PACKAGE.equals(caller) && !ACCOUNT_PACKAGE.equals(caller)
                && !CAMERA_PACKAGE.equals(caller)) {
            return false;
        }
        if (!caller.equals(getCallingPackage()) || !caller.equals(getLaunchedFromPackage())
                || (getIntent().getFlags() & Intent.FLAG_ACTIVITY_FORWARD_RESULT) != 0) {
            Log.w(TAG, "Declaration launcher does not match its result recipient");
            return false;
        }
        try {
            final PackageManager pm = getPackageManager();
            final PackageInfo app = pm.getPackageInfo(caller,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
            final ApplicationInfo info = app.applicationInfo;
            if (!isPreinstalled(info) || info.uid != getLaunchedFromUid()) {
                Log.w(TAG, "Declaration launcher is not the attributed system package");
                return false;
            }
            if (CAMERA_PACKAGE.equals(caller)) {
                return CAMERA_APK.equals(info.sourceDir)
                        && pm.checkSignatures("android", caller) == PackageManager.SIGNATURE_MATCH;
            }
            final Signature signer = getCurrentSigner(app);
            if (signer == null) {
                return false;
            }
            if (TsmDeclaration.hasStockSigner(signer.toByteArray())
                    || (TSM_PACKAGE.equals(caller) && isCompatTsm(pm, info, signer))) {
                return true;
            }
            Log.w(TAG, "Declaration launcher does not match its allowed signing identity");
            return false;
        } catch (PackageManager.NameNotFoundException e) {
            Log.w(TAG, "Declaration launcher is unavailable");
            return false;
        }
    }

    private static boolean isCompatTsm(PackageManager pm, ApplicationInfo tsm, Signature signer) {
        if (!COMPAT_TSM_APK.equals(tsm.sourceDir)) {
            return false;
        }
        try {
            final PackageInfo nfc = pm.getPackageInfo(NFC_PACKAGE,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
            final ApplicationInfo info = nfc.applicationInfo;
            return isPreinstalled(info) && info.sourceDir != null
                    && info.sourceDir.startsWith(NFC_APK_PREFIX)
                    && info.sourceDir.endsWith(NFC_APK_SUFFIX)
                    && info.uid == tsm.uid && signer.equals(getCurrentSigner(nfc));
        } catch (PackageManager.NameNotFoundException e) {
            Log.w(TAG, "System NFC package is unavailable for the TSM declaration");
            return false;
        }
    }

    private static boolean isPreinstalled(ApplicationInfo info) {
        return info != null && (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (info.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
    }

    private static Signature getCurrentSigner(PackageInfo app) {
        final Signature[] signers = app.signingInfo != null
                ? app.signingInfo.getApkContentsSigners() : null;
        return signers != null && signers.length == 1 ? signers[0] : null;
    }

    private void showDeclaration(String caller, int title, String purpose, int[] labels,
            String[] descriptions, String privacyPolicy, String userAgreement) {
        View content = getLayoutInflater().inflate(R.layout.declaration, null);
        content.<TextView>findViewById(R.id.purpose).setText(purpose);
        final LinearLayout disclosures = content.findViewById(R.id.disclosures);
        final int spacing = Math.round(8 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < labels.length; i++) {
            final TextView disclosure = new TextView(this);
            disclosure.setText(getString(R.string.permission_description,
                    getString(labels[i]), descriptions[i]));
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.topMargin = spacing;
            disclosures.addView(disclosure, params);
        }
        content.findViewById(R.id.privacy_policy).setOnClickListener(
                view -> openDocument(privacyPolicy));
        content.findViewById(R.id.user_agreement).setOnClickListener(
                view -> openDocument(userAgreement));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(content)
                .setNegativeButton(R.string.decline, (d, button) -> {
                    if (CAMERA_PACKAGE.equals(caller)) {
                        setResult(RESULT_USER_DECLINED);
                    }
                    finish();
                })
                .setPositiveButton(R.string.agree, (d, button) -> {
                    if (isTrustedCaller(caller)) {
                        setResult(RESULT_FIRST_USER);
                    }
                    finish();
                })
                .setOnCancelListener(d -> finish())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        dialog.getWindow().setHideOverlayWindows(true);
        Button agree = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        agree.setFilterTouchesWhenObscured(true);
    }

    private void openDocument(String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.browser_unavailable, Toast.LENGTH_LONG).show();
        }
    }
}
