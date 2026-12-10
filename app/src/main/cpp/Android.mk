LOCAL_PATH := $(call my-dir)
OCR_NATIVE_LIBS := $(TESSERACT_NATIVE_LIBS)

include $(CLEAR_VARS)
LOCAL_MODULE := grace_pdf_ocr
LOCAL_SRC_FILES := bundled_pdf_ocr.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/include
LOCAL_CFLAGS := -std=c11 -Wall -Wextra -Werror -D_FILE_OFFSET_BITS=64
LOCAL_LDLIBS := -L$(OCR_NATIVE_LIBS)/$(TARGET_ARCH_ABI) -ltesseract -landroid -ljnigraphics
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384 -Wl,--no-undefined
include $(BUILD_SHARED_LIBRARY)
