"""Experimental standalone A/B tree only. Run after h3_guides and h3_encoder_cache."""
from pathlib import Path
import sys

def once(s,a,b):
    if s.count(a)!=1: raise ValueError('Unexpected native source: '+a)
    return s.replace(a,b)

def patch(c,v):
    c=once(c,'using H3VisionCache =', '''#include "identity.hpp"
using H3VisionCache =''')
    c=once(c,'    H3VisionCache* h3_vision_cache = nullptr;', '''    H3VisionCache* h3_vision_cache = nullptr;
    H3Rgb identity_rgb[2];
    std::string identity_key;
    size_t identity_budget = 0;''')
    c=once(c,'struct LLMEmbedder : public Conditioner {','''struct LLMEmbedder : public Conditioner {
    H3Identity<sd::Tensor<float>> identities;
    std::vector<ggml_backend_t> identity_backends;''')
    c=once(c,'        llm->set_runtime_backends(backends);\n        if (byt5)', '''        if (identity_backends != backends) {
            identities.clear();
            identity_backends = backends;
        }
        llm->set_runtime_backends(backends);
        if (byt5)''')
    c=once(c,'        LLM::DeepStackImageEmbeds deepstack_image_embeds;', '''        identities.configure(conditioner_params.identity_key, conditioner_params.identity_budget);
        LLM::DeepStackImageEmbeds deepstack_image_embeds;''')
    c=once(c,'''                            auto outputs = hit ? std::move(*slot)
                                : llm->encode_image_outputs(n_threads, resized, false);''','''                            bool reused = false;
                            auto outputs = hit ? std::move(*slot)
                                : identities.run(picture_index, picture_index >= 1 && picture_index <= 2 ? conditioner_params.identity_rgb[picture_index-1] : H3Rgb{}, resized, [&] {
                                    return llm->encode_image_outputs(n_threads, resized, false);
                                  }, reused);
                            if (reused) LOG_INFO("H3 identity vision hit picture=%d", picture_index);''')
    # Replace, never stack, the single full-prompt cache in this isolated tree.
    v=once(v,'    static size_t nm_condition_bytes','    [[maybe_unused]] static size_t nm_condition_bytes')
    a=v.index('        using Cache = nm::CondCache<SDCondition>;')
    b=v.index('        return value;',a)+len('        return value;')
    v=once(v,v[a:b],'''        sd->h3_cache.reset();
        if (cp.h3_vision_cache || !sd->runtime_lora_models.empty() ||
            p->ref_images_count < 2) return encode();
        for (int i=0; i<2; ++i) {
            const auto& image = p->ref_images[i];
            if (!image.data || image.channel!=3 || image.width>1024 || image.height>1024 ||
                (*cp.minimax_h3_references)[i].kind != MiniMaxH3PresentationKind::IMAGE) return encode();
        }
        auto fresh = cp;
        for (int i=0;i<2;++i) {
            const auto& image = p->ref_images[i];
            fresh.identity_rgb[i] = H3Rgb{image.data,static_cast<int>(image.width),static_cast<int>(image.height)};
        }
        fresh.identity_budget = cfg.max_bytes;
        fresh.identity_key = std::to_string(sd->model_manager->loader().revision()) + "/" +
            std::to_string(static_cast<int>(sd->version)) + "/" + std::to_string(sd->n_threads) +
            "/" + std::to_string(p->width) + "/" + std::to_string(p->height) +
            "/" + std::to_string(static_cast<int>(cp.ref_image_params.vlm_resize_mode));
        return sd->cond_stage_model->get_learned_condition(sd->n_threads, fresh);''')
    return c,v

if __name__=='__main__':
    root=Path(sys.argv[1])/'src'
    cond=root/'conditioning/conditioner.hpp'
    video=root/'pipeline/video.cpp'
    c,v=patch(cond.read_text(),video.read_text())
    dest=cond.with_name('identity.hpp')
    if dest.exists(): raise FileExistsError(dest)
    dest.write_bytes(Path(__file__).with_name('identity.hpp').read_bytes())
    cond.write_text(c)
    video.write_text(v)
