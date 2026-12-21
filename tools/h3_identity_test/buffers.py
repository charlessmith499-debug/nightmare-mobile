"""Isolated AV benchmark. Apply after tools/h3_guides.py engine."""
import sys
from pathlib import Path

MODEL = 'src/model/diffusion/minimax_h3.hpp'
OLD = """            auto split        = split_av_latents(packed, config.audio_latent_channels > 0 ? audio_length : 0);
            video_input_cache = std::move(split.first);
            audio_input_cache = std::move(split.second);"""

NEW = """            if (audio_length > 0 && config.audio_latent_channels > 0) {
                // These runner-owned inputs were replaced at this point on every graph build.
                // Reuse storage only. Every element comes from the current packed latent.
                GGML_ASSERT(packed.dim() == 4 || packed.dim() == 5);
                const auto& shape = packed.shape();
                const int64_t nv = shape[0] * shape[1] * shape[2] * config.video_latent_channels;
                const int64_t na = int64_t(audio_length) * 2 * config.audio_latent_channels;
                GGML_ASSERT(nv > 0 && na > 0 && nv <= packed.numel() && na <= packed.numel() - nv);
                const auto& vs = video_input_cache.shape();
                if (vs.size() != 5 || vs[0] != shape[0] || vs[1] != shape[1] ||
                    vs[2] != shape[2] || vs[3] != config.video_latent_channels || vs[4] != 1) {
                    video_input_cache = sd::Tensor<float>({shape[0], shape[1], shape[2],
                                                          config.video_latent_channels, 1});
                }
                const auto& as = audio_input_cache.shape();
                if (as.size() != 4 || as[0] != audio_length || as[1] != 2 ||
                    as[2] != config.audio_latent_channels || as[3] != 1) {
                    audio_input_cache = sd::Tensor<float>({audio_length, 2, config.audio_latent_channels, 1});
                }
                std::copy_n(packed.data(), static_cast<size_t>(nv), video_input_cache.data());
                std::copy_n(packed.data()+nv, static_cast<size_t>(na), audio_input_cache.data());
            } else {
                auto split = split_av_latents(packed, 0);
                video_input_cache = std::move(split.first);
                audio_input_cache = std::move(split.second);
            }"""

def patch(source):
    if source.count(OLD)!=1 or source.count('split_av_latents(')!=2:
        raise ValueError('Expected one staged MiniMax AV split call')
    return source.replace(OLD,NEW)

if __name__=='__main__':
    path=Path(sys.argv[1])/MODEL
    path.write_text(patch(path.read_text()))
