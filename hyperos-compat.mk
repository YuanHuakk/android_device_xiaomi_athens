# SPDX-License-Identifier: Apache-2.0
# The pinned HyperOS compatibility project supplies the optional device modules.
$(call soong_config_set_bool,athens_hfcl,enabled,true)
ifeq ($(ATHENS_EARBUDS_BUILD),true)
$(call soong_config_set_bool,athens_hfcl,earbuds,true)
PRODUCT_PACKAGES += AthensEarbuds
endif

ATHENS_MIUI_CAMERA_BUILD ?= true
ifeq ($(ATHENS_MIUI_CAMERA_BUILD),true)
PRODUCT_PACKAGES += MiuiCameraAthens AthensTsmConsent
PRODUCT_COPY_FILES += \
    device/xiaomi/athens/permissions/privapp-permissions-athens-camera.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/privapp-permissions-athens-camera.xml
PRODUCT_VENDOR_PROPERTIES += persist.vendor.camera.privapp.list=com.android.camera
endif

ATHENS_MIPUSH_FORWARDING ?= true
ifeq ($(ATHENS_MIPUSH_FORWARDING),true)
PRODUCT_PACKAGE_OVERLAYS += device/xiaomi/athens/overlay-mipush
endif

# Use the stock network location provider on the Chinese Athens product.
ATHENS_METOKNLP_BUILD ?= true
ifeq ($(ATHENS_METOKNLP_BUILD),true)
$(call soong_config_set_bool,athens_hfcl,metoknlp,true)
PRODUCT_SOONG_NAMESPACES += vendor/xiaomi/hyperos_compat/device/location
PRODUCT_PACKAGES += MetokNLP
endif
