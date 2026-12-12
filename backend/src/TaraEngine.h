#ifndef TARAENGINE_H
#define TARAENGINE_H

#include "DitEngine.h"

// Optional TARA v2 extension. Ordinary generation keeps ABI 111.
typedef struct {
  const uint8_t *second_image_rgb;
  int second_width;
  int second_height;
  const uint8_t *guide_rgb;
  int guide_width;
  int guide_height;
  int guide_frames;
  int guide_fps;
  uint32_t options;
} dit_tara_params;

typedef bool (*dit_generate_tara_fn)(dit_ctx *, const dit_video_params *,
                                    const dit_tara_params *, dit_progress_cb,
                                    dit_preview_cb, dit_frame_cb, void *);

typedef bool (*dit_generate_tara_pair_fn)(dit_ctx *, const dit_video_params *,
                                         const dit_tara_params *, const float *, size_t,
                                         dit_progress_cb, dit_preview_cb, dit_frame_cb, void *);

#endif
