#
# Copyright (C) 2026 The LineageOS Project
#
# SPDX-License-Identifier: Apache-2.0
#

# Device paths
DEVICE_PATH := device/xiaomi/athens
KERNEL_PATH := $(DEVICE_PATH)-kernel

# Kernel module directory name
KERNEL_RELEASE := 6.12.69-android16-6-g0a1dc0413ec7-ab16271006-4k

# Common configuration
SM8850_VBMETA_FLAGS := 1
include device/xiaomi/sm8850-common/BoardConfigCommon.mk

# Keep the installed pvmfw while AVF is disabled.
AB_OTA_PARTITIONS := $(filter-out pvmfw,$(AB_OTA_PARTITIONS))
BOARD_AVB_VBMETA_SYSTEM := $(filter-out pvmfw,$(BOARD_AVB_VBMETA_SYSTEM))
BOARD_BOOTCONFIG := $(filter-out androidboot.hypervisor.protected_vm.supported=true,$(BOARD_BOOTCONFIG))
BOARD_BOOTCONFIG += androidboot.hypervisor.protected_vm.supported=false

# ABL requires the stock OS4.0.6.0.XPICNXM descriptors for pvmfw and countrycode.
BOARD_AVB_MAKE_VBMETA_IMAGE_ARGS += --include_descriptors_from_image $(DEVICE_PATH)/avb/oem_boot_descriptors.img

# GKI v4 reads OS and patch levels from AVB properties.
BOARD_MKBOOTIMG_ARGS += --os_version 0 --os_patch_level 0
BOARD_MKBOOTIMG_INIT_ARGS += --os_version 0 --os_patch_level 0

# NFC; the common manifest already declares the secure element.
ODM_MANIFEST_FILES := \
    $(DEVICE_PATH)/configs/vintf/nfc-service-nxp.xml

# Device-specific vendor HALs
DEVICE_FRAMEWORK_COMPATIBILITY_MATRIX_FILE += \
    $(DEVICE_PATH)/configs/vintf/compatibility_matrix.athens.xml

ifeq ($(TARGET_PRODUCT):$(ATHENS_APTX_ADAPTIVE_TEST_BUILD),infinity_athens:true)
DEVICE_FRAMEWORK_COMPATIBILITY_MATRIX_FILE += \
    $(DEVICE_PATH)/compat/aptx_adaptive_stock/compatibility_matrix.aptx_adaptive.xml
endif

ifeq ($(TARGET_PRODUCT):$(ATHENS_WLAN_READBACK_TEST_BUILD),infinity_athens:true)
DEVICE_FRAMEWORK_COMPATIBILITY_MATRIX_FILE += \
    $(DEVICE_PATH)/compat/wlan_readback/compatibility_matrix.wlan_readback.xml
BOARD_VENDOR_SEPOLICY_DIRS += $(DEVICE_PATH)/compat/wlan_readback/sepolicy/vendor
BOARD_SEPOLICY_M4DEFS += target_athens_wlan_readback=true
endif

# SELinux policy
BOARD_VENDOR_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/vendor
ifeq ($(TARGET_PRODUCT):$(ATHENS_SCONFIG_SINGLE_WRITER_TEST_BUILD),infinity_athens:true)
BOARD_VENDOR_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/sconfig/vendor
BOARD_SEPOLICY_M4DEFS += athens_sconfig_single_writer=true
DEVICE_FRAMEWORK_COMPATIBILITY_MATRIX_FILE += \
    $(DEVICE_PATH)/compat/thermal-mode/compatibility_matrix.xml
endif
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/private
ifeq ($(TARGET_PRODUCT),infinity_athens)
ATHENS_STOCK_NFC_BUILD ?= true
BOARD_VENDOR_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/infinity/vendor
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/infinity/private
endif
ifeq ($(TARGET_PRODUCT):$(ATHENS_STOCK_NFC_BUILD),infinity_athens:true)
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/stock-nfc/private
BOARD_VENDOR_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/stock-nfc/vendor
endif
ifneq ($(filter custom_athens lineage_athens,$(TARGET_PRODUCT)),)
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/rom-version/private
endif

# Display
TARGET_SCREEN_DENSITY := 480

# Prebuilt kernel
BOARD_PREBUILT_DTBOIMAGE := $(KERNEL_PATH)/dtbo.img
BOARD_PREBUILT_DTBIMAGE_DIR := $(KERNEL_PATH)/dtb

TARGET_NO_KERNEL_OVERRIDE := true

# UAPI headers consumed by the patched Soong configuration.
TARGET_PREBUILT_KERNEL_HEADERS := $(KERNEL_PATH)/kernel-headers.tar.gz
$(call soong_config_set,lineageKernelHeaders,prebuilt_module,//$(KERNEL_PATH):athens_qti_kernel_headers)
PRODUCT_COPY_FILES += \
    $(KERNEL_PATH)/kernel:kernel

# Kernel modules
BOARD_VENDOR_RAMDISK_KERNEL_MODULES_LOAD := $(strip $(shell cat $(KERNEL_PATH)/vendor_ramdisk/modules.load))
BOARD_VENDOR_RAMDISK_RECOVERY_KERNEL_MODULES_LOAD := $(strip $(shell cat $(KERNEL_PATH)/vendor_ramdisk/modules.load.recovery))
BOARD_VENDOR_KERNEL_MODULES_LOAD := $(strip $(shell cat $(KERNEL_PATH)/vendor_dlkm/modules.load))

PRODUCT_COPY_FILES += \
    $(call find-copy-subdir-files,*,$(KERNEL_PATH)/vendor_dlkm/,$(TARGET_COPY_OUT_VENDOR_DLKM)/lib/modules) \
    $(call find-copy-subdir-files,*,$(KERNEL_PATH)/vendor_ramdisk/,$(TARGET_COPY_OUT_VENDOR_RAMDISK)/lib/modules) \
    $(call find-copy-subdir-files,*,$(KERNEL_PATH)/system_dlkm_flatten/,$(TARGET_COPY_OUT_SYSTEM_DLKM)/flatten/lib/modules) \
    $(call find-copy-subdir-files,*,$(KERNEL_PATH)/system_dlkm/,$(TARGET_COPY_OUT_SYSTEM_DLKM)/lib/modules/$(KERNEL_RELEASE))

# Device properties
TARGET_ODM_PROP += $(DEVICE_PATH)/configs/properties/odm.prop

ifeq ($(TARGET_PRODUCT),infinity_athens)
ATHENS_406_PROPS := $(DEVICE_PATH)/configs/properties/stock-406
TARGET_FS_CONFIG_GEN += $(DEVICE_PATH)/configs/properties/config.fs
TARGET_PRODUCT_PROP += $(DEVICE_PATH)/configs/properties/platform-config-import.prop
TARGET_SYSTEM_PROP += $(ATHENS_406_PROPS)/system.prop
TARGET_SYSTEM_EXT_PROP += $(ATHENS_406_PROPS)/system_ext.prop
TARGET_PRODUCT_PROP += $(ATHENS_406_PROPS)/product.prop
TARGET_VENDOR_PROP += $(ATHENS_406_PROPS)/vendor.prop
TARGET_ODM_PROP += $(ATHENS_406_PROPS)/odm.prop
TARGET_SYSTEM_DLKM_PROP += $(ATHENS_406_PROPS)/system_dlkm.prop
TARGET_VENDOR_DLKM_PROP += $(ATHENS_406_PROPS)/vendor_dlkm.prop
TARGET_ODM_DLKM_PROP += $(ATHENS_406_PROPS)/odm_dlkm.prop
endif

# Partition sizes
BOARD_SUPER_PARTITION_SIZE := 16106127360
BOARD_QTI_DYNAMIC_PARTITIONS_SIZE := 16095641600

# Use the physical partition size, not the padded image file size.
BOARD_DTBOIMG_PARTITION_SIZE := 33554432

# Patch levels for the stock OS4.0.6.0.XPICNXM vendor and kernel.
BOOT_SECURITY_PATCH := 2026-10-01
VENDOR_SECURITY_PATCH := $(BOOT_SECURITY_PATCH)

# Keep the installed boot rollback index; use the platform date for system.
BOARD_AVB_BOOT_ROLLBACK_INDEX := 1790812800
BOARD_AVB_VBMETA_SYSTEM_ROLLBACK_INDEX := $(shell if [ $(PLATFORM_SECURITY_PATCH_TIMESTAMP) -gt 1790812800 ]; then echo $(PLATFORM_SECURITY_PATCH_TIMESTAMP); else echo 1790812800; fi)
BOARD_AVB_RECOVERY_ROLLBACK_INDEX := $(BOARD_AVB_VBMETA_SYSTEM_ROLLBACK_INDEX)

# Vendor configuration
-include vendor/xiaomi/athens/BoardConfigVendor.mk
