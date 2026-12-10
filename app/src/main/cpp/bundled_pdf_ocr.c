#include <android/bitmap.h>
#include <jni.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include "tesseract_c_api.h"

#define MODEL_BYTES 4113088LL
#define MAX_IMAGE_PIXELS 3000000ULL
#define MAX_OUTPUT_UTF8_BYTES (32768U * 4U)

typedef struct {
    TessBaseAPI *api;
} PdfOcrHandle;

static void throw_java(JNIEnv *env, const char *class_name, const char *message) {
    jclass exception = (*env)->FindClass(env, class_name);
    if (exception != NULL) (*env)->ThrowNew(env, exception, message);
}

static void throw_invalid_argument(JNIEnv *env, const char *message) {
    throw_java(env, "java/lang/IllegalArgumentException", message);
}

static void throw_illegal_state(JNIEnv *env, const char *message) {
    throw_java(env, "java/lang/IllegalStateException", message);
}

static void destroy_api(TessBaseAPI *api) {
    if (api != NULL) TessBaseAPIDelete(api);
}

JNIEXPORT jlong JNICALL
Java_com_galaxyrio_gracelauncher_assistant_BundledPdfOcr_nativeCreate(
        JNIEnv *env, jobject self, jint fd, jlong offset, jlong length) {
    (void)self;
    if (fd < 0 || offset < 0 || length != MODEL_BYTES) {
        throw_invalid_argument(env, "Invalid bundled PDF OCR model window.");
        return 0;
    }

    const int flags = fcntl(fd, F_GETFL);
    struct stat stat_buffer;
    if (flags < 0 || (flags & O_ACCMODE) != O_RDONLY || fstat(fd, &stat_buffer) != 0 ||
        !S_ISREG(stat_buffer.st_mode) || stat_buffer.st_size < 0 ||
        (uint64_t)offset > (uint64_t)stat_buffer.st_size ||
        (uint64_t)length > (uint64_t)stat_buffer.st_size - (uint64_t)offset) {
        throw_invalid_argument(env, "Bundled PDF OCR model descriptor is invalid.");
        return 0;
    }

    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0 || (((unsigned long)page_size & ((unsigned long)page_size - 1UL)) != 0UL)) {
        throw_illegal_state(env, "Unable to map bundled PDF OCR model.");
        return 0;
    }
    const uint64_t page = (uint64_t)page_size;
    const uint64_t model_offset = (uint64_t)offset;
    const uint64_t aligned_offset = model_offset - (model_offset % page);
    const uint64_t delta = model_offset - aligned_offset;
    if (delta > (uint64_t)SIZE_MAX - (uint64_t)length) {
        throw_invalid_argument(env, "Invalid bundled PDF OCR model offset.");
        return 0;
    }
    const size_t map_length = (size_t)(delta + (uint64_t)length);
    void *mapping = mmap(NULL, map_length, PROT_READ, MAP_PRIVATE, fd, (off_t)aligned_offset);
    if (mapping == MAP_FAILED) {
        throw_illegal_state(env, "Unable to map bundled PDF OCR model.");
        return 0;
    }

    TessBaseAPI *api = TessBaseAPICreate();
    if (api == NULL) {
        munmap(mapping, map_length);
        throw_illegal_state(env, "Unable to allocate bundled PDF OCR engine.");
        return 0;
    }
    const char *model = (const char *)mapping + (size_t)delta;
    const int init_result = TessBaseAPIInit5(api, model, (int)length, "eng", OEM_LSTM_ONLY,
                                             NULL, 0, NULL, NULL, 0, 0);
    munmap(mapping, map_length);
    if (init_result != 0) {
        destroy_api(api);
        throw_illegal_state(env, "Unable to initialize bundled PDF OCR model.");
        return 0;
    }

    PdfOcrHandle *handle = (PdfOcrHandle *)calloc(1, sizeof(*handle));
    if (handle == NULL) {
        destroy_api(api);
        throw_java(env, "java/lang/OutOfMemoryError", "Unable to allocate bundled PDF OCR handle.");
        return 0;
    }
    handle->api = api;
    return (jlong)(uintptr_t)handle;
}

JNIEXPORT jbyteArray JNICALL
Java_com_galaxyrio_gracelauncher_assistant_BundledPdfOcr_nativeRecognize(
        JNIEnv *env, jobject self, jlong native_handle, jobject bitmap) {
    (void)self;
    PdfOcrHandle *handle = (PdfOcrHandle *)(uintptr_t)native_handle;
    if (handle == NULL || handle->api == NULL || bitmap == NULL) {
        throw_invalid_argument(env, "Invalid bundled PDF OCR request.");
        return NULL;
    }

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.width == 0 || info.height == 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width > (uint32_t)(INT_MAX / 4) || info.stride > (uint32_t)INT_MAX ||
        info.stride < info.width * 4U ||
        (uint64_t)info.width * (uint64_t)info.height > MAX_IMAGE_PIXELS) {
        throw_invalid_argument(env, "Unsupported or oversized PDF OCR bitmap.");
        return NULL;
    }

    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == NULL) {
        throw_illegal_state(env, "Unable to access PDF OCR bitmap.");
        return NULL;
    }

    jbyteArray result = NULL;
    char *text = NULL;
    TessBaseAPISetPageSegMode(handle->api, PSM_SINGLE_BLOCK);
    TessBaseAPISetImage(handle->api, (const unsigned char *)pixels, (int)info.width,
                        (int)info.height, 4, (int)info.stride);
    text = TessBaseAPIGetUTF8Text(handle->api);
    if (text == NULL) {
        result = (*env)->NewByteArray(env, 0);
    } else {
        size_t text_length = 0;
        while (text_length <= MAX_OUTPUT_UTF8_BYTES && text[text_length] != '\0') text_length++;
        if (text_length <= MAX_OUTPUT_UTF8_BYTES) {
            result = (*env)->NewByteArray(env, (jsize)text_length);
            if (result != NULL && text_length > 0) {
                (*env)->SetByteArrayRegion(env, result, 0, (jsize)text_length, (const jbyte *)text);
            }
        }
    }

    if (text != NULL) TessDeleteText(text);
    AndroidBitmap_unlockPixels(env, bitmap);
    return result;
}

JNIEXPORT void JNICALL
Java_com_galaxyrio_gracelauncher_assistant_BundledPdfOcr_nativeDestroy(
        JNIEnv *env, jobject self, jlong native_handle) {
    (void)env;
    (void)self;
    PdfOcrHandle *handle = (PdfOcrHandle *)(uintptr_t)native_handle;
    if (handle != NULL) {
        destroy_api(handle->api);
        free(handle);
    }
}
