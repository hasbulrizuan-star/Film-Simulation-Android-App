#include <string>
#include <vector>

#ifdef FILMSIM_HAS_LIBRAW
#include "libraw/libraw.h"
#endif

namespace filmsim {

struct DecodedRawImage {
    int width = 0;
    int height = 0;
    std::vector<float> linearRgb;
};

/**
 * Decodes RAW sensor files (.dng, .arw, .cr2, .cr3, .nef, .raf, .rw2, .orf, .pef)
 * ALWAYS at FULL native sensor resolution directly into linear floating-point RGB buffers.
 * Never extracts embedded JPEG previews or half-size thumbnails.
 */
DecodedRawImage decodeRawFullSensorLinear(const std::string& path) {
    DecodedRawImage out;
#ifdef FILMSIM_HAS_LIBRAW
    LibRaw processor;
    if (processor.open_file(path.c_str()) != LIBRAW_SUCCESS) return out;
    processor.imgdata.params.half_size = 0;      // full native sensor resolution
    processor.imgdata.params.output_bps = 16;    // 16-bit linear precision
    processor.imgdata.params.gamm[0] = 1.0;      // strictly linear gamma
    processor.imgdata.params.gamm[1] = 1.0;
    processor.imgdata.params.no_auto_bright = 1;
    processor.imgdata.params.use_camera_wb = 1;
    processor.imgdata.params.use_fuji_rotate = 1;
    processor.imgdata.params.output_color = 1;   // sRGB primaries, linear TRC
    if (processor.unpack() != LIBRAW_SUCCESS) {
        processor.recycle();
        return out;
    }
    if (processor.dcraw_process() != LIBRAW_SUCCESS) {
        processor.recycle();
        return out;
    }
    int w = 0, h = 0, colors = 0, bps = 0;
    processor.get_mem_image_format(&w, &h, &colors, &bps);
    if (w <= 0 || h <= 0 || colors < 3) {
        processor.recycle();
        return out;
    }
    std::vector<unsigned short> raw16(static_cast<size_t>(w) * h * colors);
    processor.copy_mem_image(raw16.data(), w * colors * sizeof(unsigned short), 0);
    out.width = w;
    out.height = h;
    out.linearRgb.resize(static_cast<size_t>(w) * h * 3);
    for (int i = 0; i < w * h; ++i) {
        out.linearRgb[i * 3] = raw16[i * colors] / 65535.0f;
        out.linearRgb[i * 3 + 1] = raw16[i * colors + 1] / 65535.0f;
        out.linearRgb[i * 3 + 2] = raw16[i * colors + 2] / 65535.0f;
    }
    processor.recycle();
    return out;
#else
    (void)path;
    return out;
#endif
}

} // namespace filmsim
