"""Port upstream 119's bounded condition cache to the custom video context."""
import hashlib, subprocess, sys
from pathlib import Path
sd=Path(sys.argv[1]).resolve()
patch=Path(sys.argv[2]).resolve()
assert hashlib.sha256(patch.read_bytes()).hexdigest()=='b44a662a8a9245897f34f56d6a2bed8dba8506642fbd3e963560a1258ae938a8'
subprocess.run(['git','apply','--include=src/conditioning/nm_cond_cache.hpp',str(patch)],cwd=sd,check=True)
def edit(path,a,b):
    f=sd/'src/pipeline'/path
    s=f.read_text()
    assert s.count(a)==1,a
    f.write_text(s.replace(a,b))
edit('diffusion_engine.h','    std::shared_ptr<Conditioner> cond_stage_model;', '''
    std::shared_ptr<void> h3_cache;
    std::weak_ptr<Conditioner> h3_cache_owner;
    std::shared_ptr<Conditioner> cond_stage_model;''')
# Retain upstream accounting, including every tensor, with no image-model code.
added='\n'.join(line[1:] for line in patch.read_text().splitlines() if line.startswith('+'))
account=added[added.index('    static size_t nm_condition_bytes'):added.index('    // The LoRAs that reach')]
edit('video.cpp','#include "generation.h"','''#include "generation.h"
#include "conditioning/nm_cond_cache.hpp"
#include "extensions/generation_extension.h"''')
helper=r'''    static SDCondition h3_condition(StableDiffusionGGML* sd, const sd_vid_gen_params_t* p,
                                    const ConditionerParams& cp) {
        auto encode = [&]() { return sd->cond_stage_model->get_learned_condition(sd->n_threads, cp); };
        // Cache only outputs before attaching per-shot latents, temporal positions or audio.
        // Only IMAGE and AUDIO presentation markers are supported here. The vision
        // encoder consumes the ordered reference pixels; audio contributes a marker.
        if (!sd_version_is_minimax_h3(sd->version) || !p || sd->apply_lora_immediately ||
            !sd->model_manager || p->ref_videos_count || p->ref_images_count < 1 ||
            p->ref_images_count > 4 || !p->ref_images || !cp.minimax_h3_references ||
            cp.minimax_h3_references->size() != static_cast<size_t>(p->ref_images_count + p->ref_audios_count) ||
            std::getenv("NM_H3_CLIPPROJ") || cp.text.size() > 65536) return encode();
        for (const auto& extension : sd->generation_extensions)
            if (extension && extension->is_enabled()) return encode();
        auto cfg = nm::CondCacheConfig::from_env();
        cfg.max_entries = 1;
        cfg.max_bytes = std::min<size_t>(cfg.max_bytes, 16u * 1024 * 1024);
        if (!cfg.enabled) { sd->h3_cache.reset(); return encode(); }
        using Cache = nm::CondCache<SDCondition>;
        if (!sd->h3_cache || sd->h3_cache_owner.lock() != sd->cond_stage_model) {
            sd->h3_cache_owner = sd->cond_stage_model;
            sd->h3_cache = std::make_shared<Cache>();
        }
        std::vector<nm::CondKeyLora> loras;
        for (const auto& l : sd->runtime_lora_models) {
            loras.push_back({l.spec.path+"#"+std::to_string(l.spec.file_id)+"/"+std::to_string(l.spec.file_revision),
                             l.spec.multiplier,l.spec.is_high_noise,l.spec.tensor_name_prefix_filter});
        }
        auto key = nm::cond_key(static_cast<int>(sd->version),cp.text,cp.clip_skip,p->width,p->height,
                                cp.zero_out_masked,loras);
        nm::cond_key_add(key,std::to_string(sd->model_manager->loader().revision()));
        nm::cond_key_add(key,std::to_string(p->ref_audios_count));
        nm::cond_key_add(key,std::to_string(p->ref_images_count));
        for (int i = 0; i < p->ref_images_count; ++i) {
            const auto& image = p->ref_images[i];
            if (!image.data || image.channel!=3 || image.width>1024 || image.height>1024 ||
                (*cp.minimax_h3_references)[i].kind != MiniMaxH3PresentationKind::IMAGE) return encode();
            nm::cond_key_add(key,std::to_string(image.width)+"x"+std::to_string(image.height));
            key.append(reinterpret_cast<const char*>(image.data),static_cast<size_t>(image.width)*image.height*3);
        }
        auto cache = std::static_pointer_cast<Cache>(sd->h3_cache);
        Cache::Result state;
        auto value = cache->get_or_compute(cfg,key,true,encode,nm_condition_bytes,&state);
        if (value.empty()) cache->clear();
        if (state == Cache::Result::HIT) LOG_INFO("H3 exact encoder cache hit");
        return value;
    }

'''
anchor='    static ImageGenerationEmbeds prepare_video_generation_embeds'
edit('video.cpp',anchor,account+helper+anchor)
edit('video.cpp','''sd->cond_stage_model->get_learned_condition(sd->n_threads,
                                                                               condition_params);''','''h3_condition(sd, sd_vid_gen_params, condition_params);''')

# Custom patch 112 already changed the scalar Q4_0 body. The generic hunk in
# upstream 147 therefore matched Q4_1. Keep Q4_1's distinct minimum and scale.
hexagon=sd/'ggml/src/ggml-hexagon/ggml-hexagon.cpp'
s=hexagon.read_text()
q4=s.index('static void repack_q4_0_tiled(')
q41=s.index('static void repack_q4_1_tiled(')
start=s.index('#if NM_REPACK_NEON',q41)
stop=s.index('#endif',start)+len('#endif\n')
block=s[start:stop]
assert 'const block_q4_0 * b0' in block and s.count('const block_q4_0 * b0')==1
anchor=s.index('                // GGML stores columns',q4,q41)
s=s[:anchor]+block+s[anchor:start]+s[stop:]
for fmt in ['q4_0','q4_1','q8_0','mxfp4']:
    i=s.index('static void repack_'+fmt+'_tiled(')
    function=s[i:s.index('\n}',i)]
    if fmt=='q4_1':
        assert 'NM_REPACK_NEON' not in function and 'unpack_q4_1_quants' in function
    else:
        assert 'const block_'+fmt+' * b0' in function
hexagon.write_text(s)
