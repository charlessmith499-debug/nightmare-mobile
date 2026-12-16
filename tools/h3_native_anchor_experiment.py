#!/usr/bin/env python3
"""Stage an opt-in native test hook in a disposable, reconstructed H3 engine.
Not part of the shipping patch series. Default (unset env) is unchanged.
"""
from pathlib import Path
import sys

def once(s, old, new):
    if s.count(old) != 1:
        raise ValueError("native anchor context mismatch: " + old[:120])
    return s.replace(old, new, 1)

def stage(root):
    path = root / "src/pipeline/diffusion_engine.cpp"
    header = path.parent / "nightmare_h3_continuation_anchor.hpp"
    if header.exists():
        raise ValueError("anchor header already present")
    source = path.read_text()
    source = once(source, '#include "diffusion_engine.h"', '#include "diffusion_engine.h"\n#include "nightmare_h3_continuation_anchor.hpp"')
    source = once(source, '    auto denoise = [&](const sd::Tensor<float>& x, float sigma, int step) -> sd::guidance::GuiderOutput {', '''    // Explicit host/engine experiment only. Reuse the existing nearly clean
    // conditioning slice; no re-encoding, extra allocation or extra NFE.
    const sd::Tensor<float>* nm_h3_anchor = nullptr;
    size_t nm_h3_updates = 0;
    bool nm_h3_admitted = false;
    const char* nm_h3_anchor_option = std::getenv("NM_H3_EXPERIMENTAL_CONTINUATION_ANCHOR");
    const bool nm_h3_requested = nm_h3_anchor_option &&
        nm_h3_anchor_option[0] == '1' && nm_h3_anchor_option[1] == '\\0' &&
        sd_version_is_minimax_h3(version);
    if (nm_h3_requested && audio_length > 0 &&
        method == EULER_SAMPLE_METHOD && sigmas.size() == 5 &&
        sigmas.back() == 0.f && cfg_scale == 1.f &&
        !has_skiplayer && !use_apg_guidance && guidance_schedule.empty() &&
        denoise_mask.empty() && (!cache_params || cache_params->mode == SD_CACHE_DISABLED) &&
        !cond.c_reference_blocks.empty() && !cond.c_ref_images.empty() &&
        cond.c_position_ids.numel() == 1 && cond.c_position_ids[0] == 0 &&
        (init_latent.dim() == 4 || (init_latent.dim() == 5 && init_latent.shape()[4] == 1))) {
        const auto* flow = dynamic_cast<const H3AVFlowDenoiser*>(denoiser.get());
        const auto& candidate = cond.c_ref_images.back();
        bool suffix = true;
        const auto key_index = cond.c_ref_images.size() - 1;
        for (const auto& block : cond.c_reference_blocks) {
            if (block.video_index >= 0 && static_cast<size_t>(block.video_index) >= key_index) suffix = false;
        }
        if (flow && suffix && !candidate.empty() &&
            (candidate.dim() == 4 || (candidate.dim() == 5 && candidate.shape()[4] == 1)) &&
            candidate.shape()[0] == init_latent.shape()[0] &&
            candidate.shape()[1] == init_latent.shape()[1] &&
            candidate.shape()[2] == 1 && candidate.shape()[3] == flow->video_channels &&
            init_latent.shape()[2] > 1 && init_latent.shape()[3] > flow->video_channels) {
            nm_h3_anchor = &candidate;
            nm_h3_admitted = true;
            LOG_INFO("Nightmare H3 experimental continuation anchor: enabled, strength 0.25, first video slice only; %zu values", static_cast<size_t>(candidate.numel()));
        }
    }

    auto denoise = [&](const sd::Tensor<float>& x, float sigma, int step) -> sd::guidance::GuiderOutput {''')
    source = once(source, '        denoised = guided.pred * c_out + x * c_skip;', '''        denoised = guided.pred * c_out + x * c_skip;
        if (nm_h3_anchor) {
            const auto& shape = denoised.shape();
            if (shape != init_latent.shape() ||
                !h3_anchor::blend_first(denoised.data(), denoised.numel(),
                                        nm_h3_anchor->data(), nm_h3_anchor->numel(),
                                        shape[0], shape[1], shape[2],
                                        nm_h3_anchor->shape()[3], shape[3], .25f)) {
                LOG_WARN("Nightmare H3 experimental continuation anchor: incompatible prediction, disabling for this sample");
                nm_h3_anchor = nullptr;
            } else {
                ++nm_h3_updates;
            }
        }''')
    source = once(source, '    auto x0_opt = sample_k_diffusion(method, denoise, x_t, sigmas, sampler_rng, eta, is_flow_denoiser, extra_sample_args, denoiser);', '''    auto x0_opt = sample_k_diffusion(method, denoise, x_t, sigmas, sampler_rng, eta, is_flow_denoiser, extra_sample_args, denoiser);
    if (nm_h3_requested) {
        if (nm_h3_admitted && nm_h3_updates == 4 && !x0_opt.empty()) {
            LOG_INFO("Nightmare H3 experimental continuation anchor: valid comparison, updates=4/4");
        } else if (nm_h3_admitted) {
            LOG_WARN("Nightmare H3 experimental continuation anchor: invalid comparison, updates=%zu/4", nm_h3_updates);
        } else {
            LOG_INFO("Nightmare H3 experimental continuation anchor: not applied; eligibility or start-anchor check not met");
        }
    }''')
    header.write_text((Path(__file__).resolve().parent / "framing-regression/native/continuation_anchor.hpp").read_text())
    path.write_text(source)

if __name__ == "__main__":
    stage(Path(sys.argv[1]))
