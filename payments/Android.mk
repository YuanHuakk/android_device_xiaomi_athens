# SPDX-License-Identifier: Apache-2.0

LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := UPTsmService
LOCAL_MODULE_CLASS := APPS
LOCAL_MODULE_SUFFIX := $(COMMON_ANDROID_PACKAGE_SUFFIX)
LOCAL_PRODUCT_MODULE := true
LOCAL_MULTILIB := 64
LOCAL_CERTIFICATE := PRESIGNED
LOCAL_DEX_PREOPT := false
LOCAL_OPTIONAL_USES_LIBRARIES := org.apache.http.legacy

athens_uptsm_dir := vendor/xiaomi/athens/proprietary/product/app/UPTsmService
LOCAL_PREBUILT_MODULE_FILE := $(athens_uptsm_dir)/UPTsmService.apk
# Preserve the APK's v2 signature and install its compressed JNI separately, as on stock.
LOCAL_REPLACE_PREBUILT_APK_INSTALLED := $(LOCAL_PREBUILT_MODULE_FILE)
LOCAL_PREBUILT_JNI_LIBS_arm64 := $(addprefix ../../../../$(athens_uptsm_dir)/lib/arm64/, \
    libDeepNetV2.so \
    libcwlive.so \
    libenlic.so \
    libentryexpro.so \
    libupbio_net.so \
    libupliveness.so \
    libuptsmaddonmi.so \
    libuptsmservice.so \
    libxdjacrypto.so)
include $(BUILD_PREBUILT)

athens_uptsm_dir :=

include $(CLEAR_VARS)
LOCAL_MODULE := MINextpay
LOCAL_MODULE_CLASS := APPS
LOCAL_MODULE_SUFFIX := $(COMMON_ANDROID_PACKAGE_SUFFIX)
LOCAL_PRODUCT_MODULE := true
LOCAL_MULTILIB := 64
LOCAL_CERTIFICATE := PRESIGNED
LOCAL_DEX_PREOPT := false
LOCAL_ENFORCE_USES_LIBRARIES := false
LOCAL_REQUIRED_MODULES := RtMiCloudSDK
LOCAL_PREBUILT_MODULE_FILE := vendor/xiaomi/athens/proprietary/product/app/MINextpay/MINextpay.apk
# The original APK already contains page-aligned arm64 JNI libraries.
LOCAL_REPLACE_PREBUILT_APK_INSTALLED := $(LOCAL_PREBUILT_MODULE_FILE)
include $(BUILD_PREBUILT)
