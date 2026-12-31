LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := monaria_codec
LOCAL_SRC_FILES := bridge.cpp qiny/AlacDecoderCore.cpp qiny/ApeDecoderCore.cpp qiny/PcmWriter.cpp
# -fwrapv: the formats count on numbers that wrap round
LOCAL_CPPFLAGS := -std=c++23 -O2 -Wall -Wextra -fwrapv -fno-exceptions -fno-rtti -fvisibility=hidden -ffunction-sections -fdata-sections
LOCAL_LDFLAGS := -Wl,--gc-sections
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := monaria_usb
LOCAL_SRC_FILES := usb_bridge.cpp qiny/UsbIsoStream.cpp
LOCAL_CPPFLAGS := -std=c++20 -O2 -Wall -Wextra -fno-exceptions -fno-rtti -fvisibility=hidden -ffunction-sections -fdata-sections
LOCAL_LDFLAGS := -Wl,--gc-sections
include $(BUILD_SHARED_LIBRARY)
