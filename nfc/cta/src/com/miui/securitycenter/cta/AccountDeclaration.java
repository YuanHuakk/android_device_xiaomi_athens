// SPDX-License-Identifier: Apache-2.0
package com.miui.securitycenter.cta;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

record AccountDeclaration(String purpose, String privacyPolicy, String userAgreement,
        String[] runtimeDescriptions, String optionalDescription) {
    private static final String ACTION_DECLARE =
            "miui.intent.action.SYSTEM_PERMISSION_DECLARE_NEW";
    private static final String PRIVACY_POLICY_PREFIX = "https://privacy.mi.com/miaccount/";
    private static final Pattern USER_AGREEMENT_URL = Pattern.compile(
            "https://account\\.xiaomi\\.com/about/protocol/agreement\\?_locale="
                    + "([a-z]{2,8}(?:_(?:[A-Z]{2}|[0-9]{3}))?)");
    private static final String[] RUNTIME_PERMISSIONS = {
        "android.permission.READ_PHONE_STATE",
        "android.permission.CALL_PHONE",
        "android.permission-group.LOCATION",
        "android.permission.READ_SMS",
        "android.permission-group.STORAGE",
        "android.permission.BLUETOOTH_ADMIN",
    };
    private static final String[] OPTIONAL_PERMISSIONS = {"android.permission-group.CAMERA"};

    AccountDeclaration {
        runtimeDescriptions = runtimeDescriptions.clone();
    }

    @Override
    public String[] runtimeDescriptions() {
        return runtimeDescriptions.clone();
    }

    static AccountDeclaration parse(String action, String purpose, String privacy, String terms,
            boolean mandatory, boolean showReadPhone, String[] runtimePermissions,
            String[] runtimeDescriptions, String[] optionalPermissions,
            String[] optionalDescriptions) {
        if (!ACTION_DECLARE.equals(action) || !hasText(purpose) || mandatory || !showReadPhone
                || !Arrays.equals(RUNTIME_PERMISSIONS, runtimePermissions)
                || !Arrays.equals(OPTIONAL_PERMISSIONS, optionalPermissions)
                || runtimeDescriptions == null
                || runtimeDescriptions.length != RUNTIME_PERMISSIONS.length
                || optionalDescriptions == null
                || optionalDescriptions.length != OPTIONAL_PERMISSIONS.length
                || !hasText(optionalDescriptions[0]) || terms == null) {
            return null;
        }

        for (String description : runtimeDescriptions) {
            if (!hasText(description)) {
                return null;
            }
        }

        Matcher agreement = USER_AGREEMENT_URL.matcher(terms);
        if (!agreement.matches()
                || !(PRIVACY_POLICY_PREFIX + agreement.group(1) + "/").equals(privacy)) {
            return null;
        }

        return new AccountDeclaration(purpose, privacy, terms, runtimeDescriptions,
                optionalDescriptions[0]);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
