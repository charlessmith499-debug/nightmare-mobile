#ifndef TARAENGINE_H
#define TARAENGINE_H

#include "DitEngine.h"

// Optional TARA extension. Existing engines and callers keep the ABI 111
// parameter layout and use generate_video for ordinary requests.
typedef struct {
  const uint8_t *second_image_rgb;
  int second_width;
  int second_height;
  const uint8_t *guide_rgb;
  int guide_width;
  int guide_height;
  int guide_frames;
  int guide_fps;
} dit_tara_params;

typedef bool (*dit_generate_tara_fn)(dit_ctx *, const dit_video_params *,
                                    const dit_tara_params *, dit_progress_cb,
                                    dit_preview_cb, dit_frame_cb, void *);

#endif
