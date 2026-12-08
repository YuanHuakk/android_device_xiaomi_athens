# SPDX-License-Identifier: Apache-2.0

ifeq ($(TARGET_DEVICE),athens)
# Target-files generation copies the staging tree, including obsolete APK paths.
$(call add-clean-step, rm -f "$(PRODUCT_OUT)/system_ext/app/MITSMClient/MITSMClient.apk")

# Remove the retired Folme JAR and its dexpreopt files from reused staging trees.
$(call add-clean-step, rm -f "$(PRODUCT_OUT)/system_ext/framework/athens-folme-406.jar" "$(PRODUCT_OUT)/system_ext/framework/oat/arm64/athens-folme-406.odex" "$(PRODUCT_OUT)/system_ext/framework/oat/arm64/athens-folme-406.vdex")
endif

ifeq ($(TARGET_PRODUCT),infinity_athens)
# Avoid copying former NFC packages into target-files when reusing a staging tree.
$(call add-clean-step, rm -f \
    "$(PRODUCT_OUT)/system/app/SecureElement/SecureElement.apk" \
    "$(PRODUCT_OUT)/system/app/SecureElement/oat/"*/SecureElement.odex \
    "$(PRODUCT_OUT)/system/app/SecureElement/oat/"*/SecureElement.vdex \
    "$(PRODUCT_OUT)/system_ext/app/AthensMITSMClient/MITSMClient.apk" \
    "$(PRODUCT_OUT)/system_ext/priv-app/AthensNfcCompat/AthensNfcCompat.apk" \
    "$(PRODUCT_OUT)/system_ext/framework/com.nxp.nfc.nq.jar")
endif
