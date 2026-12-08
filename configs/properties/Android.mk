# SPDX-License-Identifier: Apache-2.0

LOCAL_PATH := $(call my-dir)

ifeq ($(TARGET_PRODUCT),infinity_athens)
include $(CLEAR_VARS)
LOCAL_MODULE := athens_platform_config
LOCAL_MODULE_CLASS := ETC
LOCAL_MODULE_STEM := platform-config.prop
LOCAL_PRODUCT_MODULE := true
include $(BUILD_SYSTEM)/base_rules.mk

# Keep the release fields consumed by Settings, SystemUI and Updater.
$(LOCAL_BUILT_MODULE): PRIVATE_DEVICE := $(INFINITY_BUILD)
$(LOCAL_BUILT_MODULE): PRIVATE_BUILD := $(INFINITY_VERSION)
$(LOCAL_BUILT_MODULE): PRIVATE_VERSION := $(INFINITYVERSION)
$(LOCAL_BUILT_MODULE): PRIVATE_TYPE := $(INFINITY_BUILD_TYPE)
$(LOCAL_BUILT_MODULE): PRIVATE_MAINTAINER := $(INFINITY_MAINTAINER)
$(LOCAL_BUILT_MODULE): PRIVATE_THERMAL := $(filter true,$(ATHENS_SCONFIG_SINGLE_WRITER_TEST_BUILD))
$(LOCAL_BUILT_MODULE): PRIVATE_FREEFORM := $(filter true,$(ATHENS_FREEFORM_BUILD))
$(LOCAL_BUILT_MODULE):
	@mkdir -p $(dir $@)
	$(hide) printf '%s\n' \
	    'ro.infinity.device=$(PRIVATE_DEVICE)' \
	    'ro.modversion=$(PRIVATE_BUILD)' \
	    'ro.infinity.version=$(PRIVATE_VERSION)' \
	    'ro.infinity.buildtype=$(PRIVATE_TYPE)' \
	    'ro.infinity.maintainer=$(subst ','"'"',$(PRIVATE_MAINTAINER))' \
	    $(if $(PRIVATE_THERMAL),'ro.config.infinity.athens_thermal_scene=true') \
	    $(if $(PRIVATE_FREEFORM),'ro.config.infinity.athens_freeform=true') > $@
endif
