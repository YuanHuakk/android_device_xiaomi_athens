#
# Copyright (C) 2026 The Android Open Source Project
#
# SPDX-License-Identifier: Apache-2.0
#

# Device configurations must precede common.mk to override its copies.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/perf/perfboostsconfig.xml:$(TARGET_COPY_OUT_VENDOR)/etc/perf/perfboostsconfig.xml \
    $(LOCAL_PATH)/configs/perf/perfboostselection.xml:$(TARGET_COPY_OUT_VENDOR)/etc/perf/perfboostselection.xml \
    $(LOCAL_PATH)/configs/perf/targetresourceconfigs.xml:$(TARGET_COPY_OUT_VENDOR)/etc/perf/targetresourceconfigs.xml \
    $(LOCAL_PATH)/configs/audio/default_volume_tables.xml:$(TARGET_COPY_OUT_VENDOR)/etc/default_volume_tables.xml \
    $(LOCAL_PATH)/configs/audio/audio_policy_volumes.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_volumes.xml \
    hardware/qcom-caf/sm8850/audio/primary-hal/configs/common/bluetooth_qti_hearing_aid_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/bluetooth_qti_hearing_aid_audio_policy_configuration.xml

ifeq ($(TARGET_PRODUCT),infinity_athens)
# Bind-only earbud controls for Settings; no OEM Bluetooth application is started.
PRODUCT_PACKAGES += AthensEarbuds

# Register both stock client ABIs. The legacy JAR uses a separate install path
# from the normal build's NXP alias. Select this XML before inheriting common.mk.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/nfc/stock/inputs/com.nxp.nfc.jar:$(TARGET_COPY_OUT_SYSTEM_EXT)/framework/com.nxp.nfc.jar \
    $(LOCAL_PATH)/nfc/stock/inputs/com.nxp.nfc.nq.jar:$(TARGET_COPY_OUT_SYSTEM_EXT)/framework/athens-stock-nxp-legacy.jar \
    $(LOCAL_PATH)/nfc/stock/inputs/com.nxp.nfc.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/com.nxp.nfc.xml \
    $(LOCAL_PATH)/nfc/stock/com.nxp.nfc.nq.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/com.nxp.nfc.nq.xml \
    $(LOCAL_PATH)/nfc/stock/inputs/athens-stock-xiaomi-nfc.jar:$(TARGET_COPY_OUT_SYSTEM_EXT)/framework/athens-stock-xiaomi-nfc.jar \
    $(LOCAL_PATH)/nfc/stock/com.xiaomi.nfc.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/com.xiaomi.nfc.xml
endif

# Use the source fingerprint HAL with the stock Goodix module.
TARGET_USES_STOCK_FINGERPRINT := false
# Keep the installed pvmfw until AVF support is validated.
TARGET_DISABLE_AVF := true
# Athens uses the primary light sensor and the Goodix/406 board inputs.
TARGET_DISABLE_SM8850_ALSD := true
$(call soong_config_set_bool,sm8850_board,athens_inputs,true)
$(call inherit-product, device/xiaomi/sm8850-common/common.mk)

PRODUCT_AVF_ENABLED := false
PRODUCT_BUILD_PVMFW_IMAGE := false

# The stock PAL backend requires A2DP offload for LE Audio as well.
PRODUCT_VENDOR_PROPERTIES += persist.bluetooth.a2dp_offload.disabled=false

# Expose the stock spatializer and leave spatial processing off by default.
PRODUCT_VENDOR_PROPERTIES += \
    ro.audio.spatializer_enabled=true \
    ro.audio.spatializer_binaural_enabled_default=false \
    ro.audio.spatializer_transaural_enabled_default=false

# Restore super-wideband calling for compatible Bluetooth headsets.
PRODUCT_SYSTEM_EXT_PROPERTIES += bluetooth.hfp.codec_aptx_voice.enabled=true

# Restore the Athens HyperOS 4 aptX Adaptive R2.2 capability.
PRODUCT_VENDOR_PROPERTIES += persist.vendor.qcom.bluetooth.aptxadaptiver2_2_support=true

# Match the radio region of the stock HyperOS 4 China build.
PRODUCT_VENDOR_PROPERTIES += ro.vendor.radio.build_region=cn

# Vendor files
$(call inherit-product, vendor/xiaomi/athens/athens-vendor.mk)

# libhardware loads the stock Goodix module through a .default.so alias.
PRODUCT_PACKAGES += fingerprint.goodix_us2.default_symlink

# Turbo uses the Tips provider to update thermal warning settings.
PRODUCT_PACKAGES += TipsPrebuilt

# Camera
PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator-V1-ndk.vendor \
    vendor.qti.hardware.camera.offlinecamera-V2-ndk.vendor

# Display calibration
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/display/display_id_4630946928389601939.xml:$(TARGET_COPY_OUT_VENDOR)/etc/displayconfig/display_id_4630946928389601939.xml

# Use the stock app categories for rhythmic eye care.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/display/rhythmic_app_category_list_backup.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/displayconfig/rhythmic_app_category_list_backup.xml

# Sensor capabilities exposed by the Athens HAL.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/sensors/athens-sensor-features.xml:$(TARGET_COPY_OUT_ODM)/etc/permissions/athens-sensor-features.xml

# Composer interface required by the stock service.
PRODUCT_PACKAGES += \
    vendor.qti.hardware.display.composer3-V4-ndk.vendor

# Init
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/init/init.athens.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.athens.rc \
    $(LOCAL_PATH)/configs/init/vendor.novatek.hardware.visdisplaysrv-service.rc:$(TARGET_COPY_OUT_ODM)/etc/init/vendor.novatek.hardware.visdisplaysrv-service.rc

# Soong namespaces
PRODUCT_SOONG_NAMESPACES += \
    $(LOCAL_PATH)

# Resource overlays
PRODUCT_PACKAGES += \
    FrameworksResAthens \
    SystemUIResAthens

# Boot diagnostics
ifneq (,$(filter eng userdebug,$(TARGET_BUILD_VARIANT)))
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/configs/bringup/init.athens-diagnostics.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/init.athens-diagnostics.rc \
    device/xiaomi/athens/configs/bringup/collect.sh:$(TARGET_COPY_OUT_SYSTEM)/bin/athens-collect.sh
endif

# IFAA
PRODUCT_PACKAGES += IFAAService
PRODUCT_VENDOR_PROPERTIES += persist.vendor.sys.pay.ifaa=1

# Xiaomi Camera
PRODUCT_PACKAGES += MiuiCameraAthens
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/permissions/privapp-permissions-athens-camera.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/privapp-permissions-athens-camera.xml
# MIVI may enlarge JPEG output for watermark layouts. Keep its requested size.
PRODUCT_VENDOR_PROPERTIES += persist.vendor.camera.privapp.list=com.android.camera

# Xiaomi NFC / TSM stack.
PRODUCT_PACKAGES += RtMiCloudSDK MIUIXiaomiAccount XMSFKeeperCN MIpay \
    athens-xiaomi-account-compat AthensTsmConsent
ifeq ($(TARGET_PRODUCT),infinity_athens)
$(call soong_config_set_bool,athens_stock_nfc,enabled,true)
# Identify Athens's embedded NXP chip to the 406 SecureElement service.
PRODUCT_ODM_PROPERTIES += ro.vendor.se.chip.model=SN220T
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/nfc/stock/privapp-permissions-athens-stock-tsm.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/privapp-permissions-athens-stock-tsm.xml
PRODUCT_PACKAGES += \
    AthensStockMITSMClient \
    AthensNfcUiOverlay \
    AthensTsmTapUiOverlay \
    MINextpay \
    athens-stock-nfc-miui-framework \
    athens-stock-nfc-callback-abi \
    athens-stock-nfc-raw-cleanup
else
PRODUCT_PACKAGES += AthensMITSMClient AthensNfcCompat
endif
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/permissions/privapp-permissions-athens-nfc.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/privapp-permissions-athens-nfc.xml \
    device/xiaomi/athens/permissions/privapp-permissions-athens-nfc-sysext.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/privapp-permissions-athens-nfc-sysext.xml
