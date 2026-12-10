/*
 * Subset of Tesseract 5.5.1's public C API, capi.h, pinned via Tesseract4Android
 * 4.9.0 (wrapper commit 15c534717b1cb58261b58d4e4c1200c7f81f668c).
 * Copyright 2012 Google Inc. Licensed under Apache-2.0; see the bundled notices.
 */
#ifndef GRACE_TESSERACT_C_API_H
#define GRACE_TESSERACT_C_API_H

#include <stddef.h>

typedef struct TessBaseAPI TessBaseAPI;

typedef enum TessOcrEngineMode {
    OEM_TESSERACT_ONLY,
    OEM_LSTM_ONLY,
    OEM_TESSERACT_LSTM_COMBINED,
    OEM_DEFAULT
} TessOcrEngineMode;

typedef enum TessPageSegMode {
    PSM_OSD_ONLY,
    PSM_AUTO_OSD,
    PSM_AUTO_ONLY,
    PSM_AUTO,
    PSM_SINGLE_COLUMN,
    PSM_SINGLE_BLOCK_VERT_TEXT,
    PSM_SINGLE_BLOCK,
    PSM_SINGLE_LINE,
    PSM_SINGLE_WORD,
    PSM_CIRCLE_WORD,
    PSM_SINGLE_CHAR,
    PSM_SPARSE_TEXT,
    PSM_SPARSE_TEXT_OSD,
    PSM_RAW_LINE,
    PSM_COUNT
} TessPageSegMode;

TessBaseAPI *TessBaseAPICreate(void);
void TessBaseAPIDelete(TessBaseAPI *handle);
int TessBaseAPIInit5(TessBaseAPI *handle, const char *data, int data_size,
                     const char *language, TessOcrEngineMode mode,
                     char **configs, int configs_size, char **vars_vec,
                     char **vars_values, size_t vars_vec_size,
                     int set_only_non_debug_params);
void TessBaseAPISetPageSegMode(TessBaseAPI *handle, TessPageSegMode mode);
void TessBaseAPISetImage(TessBaseAPI *handle, const unsigned char *image_data,
                         int width, int height, int bytes_per_pixel,
                         int bytes_per_line);
char *TessBaseAPIGetUTF8Text(TessBaseAPI *handle);
void TessDeleteText(const char *text);

#endif
