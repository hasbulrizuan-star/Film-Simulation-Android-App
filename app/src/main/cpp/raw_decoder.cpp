#include <string>
#include <vector>

#ifdef FILMSIM_HAS_LIBRAW
#include "libraw/libraw.h"
#endif

namespace filmsim {

/**
 * Decodes RAW sensor files (.dng, .arw, .cr2, .cr3, .nef, .raf, .rw2, .orf, .pef)
 * directly into linear floating-point RGB buffers with zero 8-bit JPEG intermediates.
 */
std::vector<float> decodeRawToLinearFloat(const std::string& path, bool fullSensor) {
#ifdef FILMSIM_HAS_LIBRAW
    LibRaw processor;
    if (processor.open_file(path.c_str()) != LIBRAW_SUCCESS) return {};
    if (fullSensor) {
        processor.imgdata.params.output_bps = 16;
        processor.imgdata.params.gamm[0] = 1.0; // strictly linear gamma
        processor.imgdata.params.gamm[1] = 1.0;
        processor.imgdata.params.no_auto_bright = 1;
        processor.imgdata.params.use_camera_wb = 1;
        processor.imgdata.params.output_color = 1; // sRGB primaries, linear TRC
        if (processor.unpack() != LIBRAW_SUCCESS) return {};
        if (processor.dcraw_process() != LIBRAW_SUCCESS) return {};
    }
    int w = 0, h = 0, colors = 0, bps = 0;
    processor.get_mem_image_format(&w, &h, &colors, &bps);
    if (w <= 0 || h <= 0) return {};
    std::vector<unsigned short> raw16(static_cast<size_t>(w) * h * colors);
    processor.copy_mem_image(raw16.data(), w * colors * sizeof(unsigned short), 0);
    std::vector<float> linear(static_cast<size_t>(w) * h * 3);
    for (int i = 0; i < w * h; ++i) {
        linear[i * 3] = raw16[i * colors] / 65535.0f;
        linear[i * 3 + 1] = raw16[i * colors + 1] / 65535.0f;
        linear[i * 3 + 2] = raw16[i * colors + 2] / 65535.0f;
    }
    processor.recycle();
    return linear;
#else
    (void)path;
    (void)fullSensor;
    return {};
#endif
}

} // namespace filmsim
