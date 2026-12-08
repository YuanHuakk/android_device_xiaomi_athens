#
# Copyright (C) 2026 The Android Open Source Project
#
# SPDX-License-Identifier: Apache-2.0
#

TARGET_SCREEN_WIDTH := 1156
TARGET_SCREEN_HEIGHT := 2510
TARGET_HAS_UDFPS := true
WITH_GAPPS ?= true
ATHENS_APTX_ADAPTIVE_TEST_BUILD ?= true
INFINITY_BUILD_TYPE := UNOFFICIAL
INFINITY_MAINTAINER := YuanHuakk
INFINITY_PRIVATE_PRODUCT_CONFIG := true
PRODUCT_CHARACTERISTICS := nosdcard

# Keep the global device identity aligned with the 406 product configuration.
# Each image's own identity comes from PRODUCT_SYSTEM_* and the partition props.
# The partition files supply the descriptions. Init loads the release codename separately.
PRODUCT_BUILD_PROP_OVERRIDES += \
    DeviceProduct=athens \
    BuildFingerprint=Redmi/athens/athens:17/CP2A.260605.016/OS4.0.6.0.XPICNXM:user/release-keys \
    BuildSystemFingerprint=Xiaomi/missi/missi:17/CP2A.260605.016/17OS4.0.261026.214419762.QCPECN.S:user/release-keys \
    BuildNumber=OS4.0.6.0.XPICNXM \
    BuildFlavor=athens-user \
    InfinityDevice= \
    BuildDesc= \
    BuildSystemDesc=

PRODUCT_SYSTEM_BRAND := Xiaomi
PRODUCT_SYSTEM_DEVICE := missi
PRODUCT_SYSTEM_MANUFACTURER := Xiaomi
PRODUCT_SYSTEM_MODEL := missi
PRODUCT_SYSTEM_NAME := missi

ifeq ($(WITH_GAPPS),true)
PRODUCT_GMS_CLIENTID_BASE := android-xiaomi
PRODUCT_PRODUCT_PROPERTIES += \
    ro.com.google.clientidbase.ms=android-xiaomi \
    ro.miui.has_gmscore=1
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/configs/permissions/athens-cn-google.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/cn.google.services.xml
endif

$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)
$(call inherit-product, vendor/infinity/config/common_full_phone.mk)

ATHENS_EARBUDS_BUILD ?= true
ATHENS_STOCK_NFC_BUILD ?= true
$(call inherit-product, device/xiaomi/athens/device.mk)

# Build the service configuration into the two platform resource packages.
PRODUCT_PACKAGE_OVERLAYS += device/xiaomi/athens/overlay-infinity
PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += device/xiaomi/athens/overlay-infinity
PRODUCT_PACKAGES += athens_platform_config

ifeq ($(ATHENS_SCONFIG_SINGLE_WRITER_TEST_BUILD),true)
$(call soong_config_set_bool,athens_thermal_scene,exclusive_sconfig,true)
PRODUCT_PACKAGES += vendor.infinityx.athens.thermal-service
PRODUCT_PACKAGES += athens_thermal_groups_406
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/sepolicy/sconfig/athens-sconfig-state.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/athens-sconfig-state.rc \
    device/xiaomi/athens/sepolicy/sconfig/athens-sconfig-owner.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/athens-sconfig-owner.rc
endif

PRODUCT_PACKAGES += MIUICalculator

ifeq ($(WITH_GAPPS),true)
PRODUCT_PACKAGES += \
    AthensGoogleAppDefaults \
    GoogleDialer \
    Photos \
    PrebuiltBugle \
    TipsPrebuilt \
    com.google.android.dialer.support

PRODUCT_COPY_FILES += \
    vendor/pixel/gms/common/proprietary/product/etc/permissions/com.google.android.dialer.support.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/com.google.android.dialer.support.xml
else
$(call soong_config_set_bool,athens,omit_pixel_tips,true)
endif

# Match the Chinese-market device's default language while keeping all supported locales.
PRODUCT_LOCALES := zh_CN $(filter-out zh_CN,$(PRODUCT_LOCALES))

PRODUCT_PACKAGES += InfinityChargingAthens

# Select the original Athens game-audio engine in the vendor HAL.
PRODUCT_ODM_PROPERTIES += \
    persist.vendor.audio.fpsop.game.effect=true \
    persist.vendor.audio.game.effect.version=3.5

# Preinstall the HyperOS CN push service as a product app.
PRODUCT_PACKAGES += XiaomiServiceFrameworkCN
PRODUCT_PRODUCT_PROPERTIES += ro.product.locale.region=CN
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/mipush/athens-mipush.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/athens-mipush.xml

# Original signed UnionPay TSM service and its application-private JNI libraries.
PRODUCT_PACKAGES += UPTsmService

# Supply Joyose's display policies to the Athens game service.
PRODUCT_COPY_FILES += \
    vendor/xiaomi/athens/proprietary/product/etc/display/athens_joyose_game_profiles.json:$(TARGET_COPY_OUT_PRODUCT)/etc/display/athens_joyose_game_profiles.json

# Enable Vulkan composition when RenderEngine detects support.
PRODUCT_SYSTEM_PROPERTIES += debug.renderengine.vulkan=true

# Coordinate repainting around stock Dual DPU transitions.
$(call soong_config_set_bool,surfaceflinger,athens_framemaster_repaint,true)

ifeq ($(TARGET_PRODUCT):$(ATHENS_WLAN_READBACK_TEST_BUILD),infinity_athens:true)
$(call soong_config_set_bool,athens_wlan_readback,enabled,true)
PRODUCT_PACKAGES += athens_wlan_readback_manifest
endif

ifeq ($(ATHENS_MIVK_TEST_BUILD),true)
$(call soong_config_set_bool,athens_mivk,enabled,true)
PRODUCT_PACKAGES += libathens_mivk_bridge
endif

# Install the 406 Qualcomm Adaptive offload stack.
ifeq ($(ATHENS_APTX_ADAPTIVE_TEST_BUILD),true)
$(call soong_config_set_bool,athens_bluetooth,aptx_adaptive,true)
PRODUCT_PACKAGES += \
    athens_aptx_adaptive_manifest \
    athens_btaudio_offload_if \
    btaudio_offload_if_stock \
    libathens_aptx_adaptive_v6
PRODUCT_SYSTEM_EXT_PROPERTIES += ro.bluetooth.a2dp_aptx_adaptive_offload.supported=true
endif

# Keep authenticated root ADB available in userdebug builds.
ifeq ($(TARGET_BUILD_VARIANT),userdebug)
PRODUCT_NOT_DEBUGGABLE_IN_USERDEBUG := false
endif

# Device identity
PRODUCT_DEVICE := athens
PRODUCT_NAME := infinity_athens
PRODUCT_BRAND := Redmi
PRODUCT_MODEL := M511CD
PRODUCT_MANUFACTURER := Xiaomi
