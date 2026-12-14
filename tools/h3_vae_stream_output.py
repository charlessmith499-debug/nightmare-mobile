#!/usr/bin/env python3
"""Bounded RGB output for VAE-only decoder. Apply after split/vae/handoff.
Keep H3's original temporal tiling, overlap blend, normalization and retry
logic. The full decoded float tensor still exists; only RGB materialization
is changed. This is not a claim of bounded VAE activation memory.
"""
from pathlib import Path
import sys
root=Path(sys.argv[1])
pending={}
def edit(file,old,new):
    p=root/file
    s=pending.get(p,p.read_text())
    if s.count(old)!=1:
        raise RuntimeError(f"{file}: expected one anchor, got {s.count(old)}")
    pending[p]=s.replace(old,new)

edit("src/pipeline/generation.h",
     "const char* local_path, sd_image_t** frames, int* count);",
     "const char* local_path, sd_image_t** frames, int* count, const char* nmv_path = nullptr);")
edit("src/pipeline/video.cpp",
     "    bool studio_h3_decode(StableDiffusionGGML* sd,",
     """    // Keep the original H3 float output and conversion routine. Emit each
    // RGB frame immediately and free it before allocating the next.
    static bool studio_h3_write_nmv(StableDiffusionGGML* sd, const GenerationRequest& req,
                                     const sd::Tensor<float>& latent, const char* path) {
        // Paired inputs already contain only video channels. The local
        // handoff can still carry packed H3 audio channels. Match the
        // ordinary decode_video_outputs path, without copying a video-only
        // tensor unnecessarily.
        if (latent.empty() || latent.dim() < 4 ||
            latent.shape()[3] < sd->get_latent_channel()) return false;
        auto vid = latent.shape()[3] > sd->get_latent_channel()
            ? sd->decode_first_stage(sd::ops::slice(latent, 3, 0, sd->get_latent_channel()), true)
            : sd->decode_first_stage(latent, true);
        if (vid.empty() || vid.dim() < 4 || vid.shape()[0] != req.width ||
            vid.shape()[1] != req.height || vid.shape()[2] < req.frames ||
            vid.shape()[3] != 3 || sd->get_cancel_flag() == SD_CANCEL_ALL) return false;
        const int64_t stride = int64_t(req.width) * req.height * 3;
        if (stride <= 0 || 20 + stride * req.frames > 512LL * 1024 * 1024) return false;
        // No slice/copy of the full float tensor to crop padding frames.
        const std::string part = std::string(path) + ".writing";
        struct stat st{};
        if (::stat(path,&st)==0) return false;
        FILE* f = std::fopen(part.c_str(), "wbx");
        if (!f) return false;
        bool ok = false;
        try {
            const int32_t header[4] = {req.width,req.height,req.frames,req.fps};
            ok = std::fwrite("NMV1",1,4,f)==4 &&
                std::fwrite(header,sizeof(int32_t),4,f)==4;
            for (int i=0; ok && i<req.frames; ++i) {
                if (sd->get_cancel_flag()==SD_CANCEL_ALL) { ok=false; break; }
                auto image = tensor_to_sd_image(vid,i);
                std::unique_ptr<uint8_t,decltype(&std::free)> pixels(image.data,&std::free);
                ok = pixels && image.width==uint32_t(req.width) &&
                    image.height==uint32_t(req.height) && image.channel==3 &&
                    std::fwrite(pixels.get(),1,size_t(stride),f)==size_t(stride);
            }
        } catch (...) { ok=false; }
        if (std::fclose(f)!=0 || sd->get_cancel_flag()==SD_CANCEL_ALL) ok=false;
        if (ok) ok=std::rename(part.c_str(),path)==0;
        if (!ok) std::remove(part.c_str());
        return ok;
    }

    bool studio_h3_decode(StableDiffusionGGML* sd,""")
edit("src/pipeline/video.cpp",
     "const char* path, sd_image_t** frames, int* count) {\n        if (!path || !frames || !count ||",
     "const char* path, sd_image_t** frames, int* count, const char* nmv_path) {\n        if (!path || (!nmv_path && (!frames || !count)) ||")
edit("src/pipeline/video.cpp",
     "        auto result = decode_video_outputs(sd, request, latent, count);",
     """        if (nmv_path) return studio_h3_write_nmv(sd, request, latent, nmv_path);
        auto result = decode_video_outputs(sd, request, latent, count);""")
edit("include/stable-diffusion.h",
     "SD_API void studio_h3_vae_cancel(studio_h3_vae_ctx_t* ctx);",
     """SD_API bool studio_h3_vae_decode_nmv(studio_h3_vae_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                     const char* latent_path, const char* output_path);
SD_API void studio_h3_vae_cancel(studio_h3_vae_ctx_t* ctx);""")
edit("src/stable-diffusion.cpp",
     "SD_API void studio_h3_vae_cancel(studio_h3_vae_ctx_t* ctx) {",
     """SD_API bool studio_h3_vae_decode_nmv(studio_h3_vae_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                     const char* latent_path, const char* output_path) {
    if (!ctx || !ctx->engine || !params || !latent_path || !output_path) return false;
    auto& engine=*ctx->engine;
    StableDiffusionGGML::ContextOperation operation(engine);
    if (!operation.acquired) return false;
    bool ok=false;
    try {
        ok=sd::pipeline::studio_h3_decode(&engine,params,latent_path,nullptr,nullptr,output_path);
    } catch (...) { ok=false; }
    engine.end_runners();
    return ok;
}

SD_API void studio_h3_vae_cancel(studio_h3_vae_ctx_t* ctx) {""")
for p,s in pending.items(): p.write_text(s)
print("Staged one-frame RGB output; full VAE float tensor remains")
