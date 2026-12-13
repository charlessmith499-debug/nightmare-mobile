#!/usr/bin/env python3
"""Return verified paired frames by file, then deliver using a single RGB buffer.
Apply after native handoff, VAE streaming, and ABI113 engine staging.
Only the paired path changes. Normal native generation still returns an array.
"""
from pathlib import Path
import sys
root=Path(sys.argv[1])
sd=root/"3rdparty/stable-diffusion.cpp"
pending={}
def edit(p,old,new):
    s=pending.get(p,p.read_text())
    if s.count(old)!=1:
        raise RuntimeError(f"{p}: expected one anchor, got {s.count(old)}")
    pending[p]=s.replace(old,new)
video=sd/"src/pipeline/video.cpp"
engine=root/"dit/DitEngine.cpp"
header=sd/"include/studio_nmv_reader.hpp"
if header.exists(): raise RuntimeError("reader already staged")
pending[header]=(Path(__file__).parent/"h3-vae-runtime/studio_nmv_reader.hpp").read_text()
edit(video,"#include <sys/stat.h>",'#include <sys/stat.h>\n#include "../../include/studio_nmv_reader.hpp"')
s=video.read_text()
start=s.index("    static sd_image_t* studio_h3_read_remote_frames(")
end=s.index("    static sd_image_t* studio_h3_try_remote(",start)
edit(video,s[start:end],"")
edit(video,"static sd_image_t* studio_h3_try_remote(","static bool studio_h3_try_remote(")
# Limit pointer-to-bool replacements to the paired helper.
s=pending[video]
start=s.index("    static bool studio_h3_try_remote(")
end=s.index("    // Keep the original H3 float output",start)
old=s[start:end]
new=old.replace("return nullptr;","return false;").replace(
"""                    auto result = studio_h3_read_remote_frames(frames, req, count);
                    if (result && sd->get_cancel_flag() != SD_CANCEL_ALL) {
                        LOG_INFO("Studio H3 paired VAE supplied verified-shape frames");
                        return result;
                    }
                    if (result) free_sd_images(result, req.frames);""",
"""                    studio_nmv::Reader reader;
                    if (reader.open(frames.c_str(),req.width,req.height,req.frames,req.fps) &&
                        sd->get_cancel_flag() != SD_CANCEL_ALL) {
                        if (count) *count=req.frames;
                        LOG_INFO("Studio H3 paired VAE supplied verified-shape frame file");
                        return true;
                    }""")
if "studio_h3_read_remote_frames" in new: raise RuntimeError("paired frame replacement failed")
edit(video,old,new)
edit(video,
"""        if (measure && !local_only) {
            result = studio_h3_try_remote(sd, request, final_latent, studio_handoff_dir, num_frames_out);
        }
        const bool remote_decoded = result != nullptr;""",
"""        const bool remote_decoded = measure && !local_only && frames_out && num_frames_out &&
            studio_h3_try_remote(sd, request, final_latent, studio_handoff_dir, num_frames_out);""")
edit(video,"if (!result && sd->get_cancel_flag() != SD_CANCEL_ALL) {",
           "if (!remote_decoded && !result && sd->get_cancel_flag() != SD_CANCEL_ALL) {")
edit(video,"if (measure && result && sd->get_cancel_flag() != SD_CANCEL_ALL) {",
           "if (measure && (result || remote_decoded) && sd->get_cancel_flag() != SD_CANCEL_ALL) {")
edit(video,
"""        if (result == nullptr) {
            free_sd_audio(generated_audio);
            return false;
        }""",
"""        if ((!result && !remote_decoded) || sd->get_cancel_flag() == SD_CANCEL_ALL) {
            if (result) free_sd_images(result, num_frames_out ? *num_frames_out : 0);
            free_sd_audio(generated_audio);
            return false;
        }""")
# On paired success, the existing end of generate_video sets frames_out=nullptr
# and returns the original audio; the plugin interprets the sentinel only when
# the call explicitly supplied a private handoff directory.
edit(sd/"include/stable-diffusion.h",
     "// Experimental one-shot generation with app-owned local rendezvous.",
     """// Experimental one-shot generation with app-owned local rendezvous.
 // On paired success only, frames==NULL and count>0; read frames.nmv
 // in the rendezvous directory. Audio is returned as usual.""")
edit(engine,'#include "stable-diffusion.h"',
            '#include "stable-diffusion.h"\n#include "../3rdparty/stable-diffusion.cpp/include/studio_nmv_reader.hpp"')
edit(engine,
"""  if (!ok || frame_count < 1 || !frames) {""",
"""  const bool paired_file = ok && !cancelled && frame_count > 0 && !frames &&
      params->studio_handoff_dir && params->studio_handoff_dir[0];
  if (!ok || cancelled || frame_count < 1 || (!frames && !paired_file)) {""")
edit(engine,
"""  bool delivered = true;
  std::vector<uint8_t> rgb;
  for (int i = 0; i < frame_count && delivered; ++i) {""",
"""  if (paired_file) {
    // The original audio callback above has already completed. Keep the same
    // frame indices, count, dimensions and RGB bytes as the array path.
    studio_nmv::Reader reader;
    const std::string path = std::string(params->studio_handoff_dir) + "/frames.nmv";
    if (!reader.open(path.c_str(),gen.width,gen.height,frame_count,gen.fps)) {
      ctx->last_error = "invalid paired video frame file";
      return false;
    }
    std::vector<uint8_t> rgb;
    try {
      for (int i=0;i<frame_count;++i) {
        if (!reader.read(rgb) ||
            !on_frame(i,frame_count,rgb.data(),gen.width,gen.height,user_data)) {
          ctx->last_error = "paired frame delivery stopped";
          return false;
        }
      }
    } catch (...) {
      ctx->last_error = "paired frame buffer allocation or delivery failed";
      return false;
    }
    return true;
  }
  bool delivered = true;
  std::vector<uint8_t> rgb;
  for (int i = 0; i < frame_count && delivered; ++i) {""")
for p,s in pending.items(): p.write_text(s)
print("Staged paired file-backed phone output, preserving normal fallback")
