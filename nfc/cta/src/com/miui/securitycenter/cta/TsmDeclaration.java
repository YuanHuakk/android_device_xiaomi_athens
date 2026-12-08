// SPDX-License-Identifier: Apache-2.0
package com.miui.securitycenter.cta;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

record TsmDeclaration(String purpose, String location, String sms, String phoneNumber) {
    static final String PRIVACY_POLICY = "https://privacy.mi.com/smartcards/zh_CN/";
    static final String USER_AGREEMENT =
            "https://sf.pay.xiaomi.com/views/smartCardProtocol/userServicesProtocol.html";

    private static final String ACTION_DECLARE = "miui.intent.action.CTA_DECLARE";
    private static final String ACTION_DECLARE_LEGACY =
            "miui.intent.action.SYSTEM_PERMISSION_DECLARE_NEW";
    private static final byte[] STOCK_SIGNER_SHA256 = HexFormat.of().parseHex(
            "c9009d01ebf9f5d0302bc71b2fe9aa9a47a432bba17308a3111b75d7b2149025");
    private static final String[] STOCK_DISCLOSURES = {
        "android.permission-group.LOCATION",
        "android.permission.READ_SMS",
        "android.permission.READ_PHONE_NUMBERS",
    };

    static TsmDeclaration parse(String action, String purpose, String privacyPolicy,
            String userAgreement, boolean showOptionalChoices, String[] runtimePermissions,
            String[] runtimeDescriptions, String[] optionalPermissions,
            String[] optionalDescriptions) {
        if ((!ACTION_DECLARE.equals(action) && !ACTION_DECLARE_LEGACY.equals(action))
                || !hasText(purpose) || !PRIVACY_POLICY.equals(privacyPolicy)
                || !USER_AGREEMENT.equals(userAgreement) || showOptionalChoices) {
            return null;
        }

        String[] descriptions;
        if (Arrays.equals(STOCK_DISCLOSURES, runtimePermissions)
                && optionalPermissions == null && optionalDescriptions == null) {
            descriptions = runtimeDescriptions;
        } else if (runtimePermissions == null && runtimeDescriptions == null
                && Arrays.equals(STOCK_DISCLOSURES, optionalPermissions)) {
            descriptions = optionalDescriptions;
        } else {
            return null;
        }
        if (descriptions == null || descriptions.length != STOCK_DISCLOSURES.length
                || !hasText(descriptions[0]) || !hasText(descriptions[1])
                || !hasText(descriptions[2])) {
            return null;
        }
        return new TsmDeclaration(purpose, descriptions[0], descriptions[1], descriptions[2]);
    }

    static boolean hasStockSigner(byte[] certificate) {
        try {
            return MessageDigest.isEqual(STOCK_SIGNER_SHA256,
                    MessageDigest.getInstance("SHA-256").digest(certificate));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
