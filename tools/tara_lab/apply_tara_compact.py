"""Extend the validated H3 lab patch with factorized, strict flash attention.
Apply only after apply_tara_h3.py on the exact pinned standalone engine.
"""
from pathlib import Path
import sys
p=Path(sys.argv[1])
s=p.read_text()
def replace(old,new,count=1):
    global s
    if s.count(old)!=count:
        raise RuntimeError(f"Expected {count} matches, got {s.count(old)}: {old[:120]!r}")
    s=s.replace(old,new)
replace("    struct Attention : public GGMLBlock {",'''    struct TaraAttentionInputs {
        ggml_tensor* dense = nullptr;
        ggml_tensor* native_mask = nullptr;
        ggml_tensor* query = nullptr;
        ggml_tensor* key = nullptr;
    };

    // Q and K have already undergone QK normalization and RoPE.
    // Keep the scale and value width of the original 128-channel attention.
    // In contrast to ggml_ext_attention_ext, never silently fall back to a
    // quadratic score matrix when flash attention is unsupported.
    static ggml_tensor* tara_flash(ggml_context* c, ggml_backend_t backend,
                                  ggml_tensor* q, ggml_tensor* k, ggml_tensor* v,
                                  ggml_tensor* qf, ggml_tensor* kf,
                                  ggml_tensor* native_mask) {
        const int64_t d=v->ne[0], heads=v->ne[1], n=v->ne[2], b=v->ne[3];
        if (!qf || !kf || q->ne[0]!=d || k->ne[0]!=d ||
            q->ne[1]!=n || k->ne[1]!=n || q->ne[2]!=heads*b ||
            k->ne[2]!=heads*b || qf->ne[1]!=n || kf->ne[1]!=n ||
            qf->ne[0]!=kf->ne[0] || qf->ne[2]!=1 || kf->ne[2]!=1 || b!=1)
            throw std::runtime_error("TARA compact attention shape mismatch");
        auto expand=[&](ggml_tensor* feature,ggml_tensor* like) {
            auto f=ggml_cast(c,feature,like->type);
            return ggml_repeat(c,f,ggml_new_tensor_3d(c,like->type,f->ne[0],n,heads*b));
        };
        constexpr float kv_scale=1.f/128.f;
        const auto scale = 1.f/(std::sqrt(float(d))*kv_scale);
        auto base_key = ggml_cast(c,ggml_ext_scale(c,k,kv_scale),GGML_TYPE_F16);
        v=ggml_cont(c,ggml_permute(c,v,0,2,1,3));
        v=ggml_reshape_3d(c,v,d,n,heads*b);
        v=ggml_cast(c,ggml_ext_scale(c,v,kv_scale),GGML_TYPE_F16);
        ggml_tensor* out = nullptr;
        if (native_mask) {
            auto candidate = ggml_flash_attn_ext(c,q,base_key,v,native_mask,scale,0.f,0.f);
            if (backend && ggml_backend_supports_op(backend,candidate)) out = candidate;
        }
        if (!out) {
            q=ggml_concat(c,q,expand(qf,q),0);
        // Scale at the original precision, then widen the key in FP16.
        // Widening first creates a full temporary FP32 key and repeats the
        // feature for every head before the FP16 conversion.
            auto key_feature=ggml_cast(c,kf,k->type);
            key_feature=ggml_cast(c,ggml_ext_scale(c,key_feature,kv_scale),GGML_TYPE_F16);
            k=ggml_concat(c,base_key,expand(key_feature,base_key),0);
            out=ggml_flash_attn_ext(c,q,k,v,nullptr,scale,0.f,0.f);
        }
        if (!backend || !ggml_backend_supports_op(backend,out))
            throw std::runtime_error("TARA compact flash attention unsupported on selected backend");
        ggml_flash_attn_ext_set_prec(out,GGML_PREC_F32);
        out=ggml_ext_scale(c,out,1.f/kv_scale);
        out=ggml_view_4d(c,out,d,heads,n,b,out->nb[1],out->nb[2],out->nb[1]*heads,0);
        return ggml_reshape_3d(c,ggml_cont(c,out),d*heads,n,b);
    }

    struct Attention : public GGMLBlock {''')
replace("ggml_tensor* tara_mask = nullptr", "const TaraAttentionInputs* tara = nullptr",3)
replace("            auto out = ggml_ext_attention_ext(ctx->ggml_ctx,\n",'''            if (tara && tara->query) {
                if (!ctx->flash_attn_enabled) throw std::runtime_error("TARA compact requires flash attention");
                return out_proj->forward(ctx,tara_flash(ctx->ggml_ctx,ctx->backend,q,k,v,tara->query,tara->key,tara->native_mask));
            }
            auto out = ggml_ext_attention_ext(ctx->ggml_ctx,
''')
if "&& !tara_mask)" in s:
    replace("&& !tara_mask)", "&& !tara)")
replace("                                              tara_mask,","                                              tara ? tara->dense : nullptr,")
replace("attn->forward(ctx, h, pe, tara_mask)","attn->forward(ctx, h, pe, tara)")
replace("block->forward(ctx, h, t_emb, segments, pe, tara_mask)","block->forward(ctx, h, t_emb, segments, pe, tara)")
replace("    struct MiniMaxH3Runner : public DiffusionModelRunner {",'''    struct TaraFactors {
        int64_t rank=0, tokens=0;
        std::vector<float> query, key;
    };
    // The positions were already aligned by tara_prepare. Use the same
    // exact native time coordinates, not a uniform frame-number approximation.
    static TaraFactors tara_factor(const PackedSequenceLayout& layout,
                                    int guide_index,int64_t frames,int64_t head_dim) {
        const SequenceSegment* g=nullptr;const SequenceSegment* t=nullptr;
        for(const auto& seg:layout.sequence_segments) {
            if(seg.kind==SequenceKind::CONDITION_VIDEO && seg.source_index==guide_index)g=&seg;
            if(seg.kind==SequenceKind::TARGET_VIDEO)t=&seg;
        }
        if(!g||!t||frames<=0||frames>64||head_dim!=128)
            throw std::runtime_error("TARA compact expects H3 head128 and up to 64 latent frames");
        const int64_t n=layout.positions.size()/3, r=((frames+63)/64)*64;
        if(g->start<0||t->start<0||g->end>n||t->end>n||
           g->end<=g->start||t->end<=t->start||
           (g->end-g->start)%frames||(t->end-t->start)%frames||
           n<=0||n>131072)
            throw std::runtime_error("TARA compact invalid token span");
        const int64_t gp=(g->end-g->start)/frames,tp=(t->end-t->start)/frames;
        TaraFactors f;f.rank=r;f.tokens=n;
        f.query.resize(size_t(r*n),0.f);f.key.resize(size_t(r*n),0.f);
        for(int64_t i=t->start;i<t->end;++i)
            f.query[size_t(i*r+(i-t->start)/tp)]=std::sqrt(float(head_dim));
        for(int64_t j=g->start;j<g->end;++j)for(int64_t i=0;i<frames;++i){
            const float dt=std::abs(layout.positions[3*(t->start+i*tp)]-layout.positions[3*j])/40.f;
            const float z=std::max(0.f,dt-.20f)/.25f;
            f.key[size_t(j*r+i)]=-std::min(6.f,2.f*z*z);
        }
        return f;
    }

    // Assign two unused columns of the existing compact factor to the picture
    // tokens. The head width and guide-time factors stay the same.
    static std::array<size_t, 2> tara_bind_subjects(TaraFactors& f,
            const PackedSequenceLayout& layout, const std::vector<int>& pictures,
            int64_t width, int64_t height, int64_t frames, int64_t head_dim,
            const float* boxes, int source_frames) {
        std::array<size_t, 2> covered{};
        if (pictures.size() != 2 || pictures[0] == pictures[1] || width <= 0 || height <= 0 ||
            frames <= 0 || frames + 2 > f.rank || !boxes || source_frames <= 0)
            return covered;
        const SequenceSegment *target = nullptr;
        std::array<const SequenceSegment*, 2> reference{};
        for (const auto& segment : layout.sequence_segments) {
            if (segment.kind == SequenceKind::TARGET_VIDEO) target = &segment;
            if (segment.kind == SequenceKind::CONDITION_VIDEO) {
                for (size_t i = 0; i < reference.size(); ++i)
                    if (segment.source_index == pictures[i]) reference[i] = &segment;
            }
        }
        if (!target || !reference[0] || !reference[1] ||
            target->end - target->start != width * height * frames) return covered;

        constexpr float boost = 1.6f;
        constexpr float suppress = 1.0f;
        const float scale = std::sqrt(static_cast<float>(head_dim));
        for (int64_t t = 0; t < frames; ++t) {
            // H3 restarts each chunk after 17 source frames (5 latents).
            const auto source = (t / 5) * 17 + (t % 5) * 4;
            if (source >= source_frames) break;
            const auto* first = boxes + source * 8;
            const auto* second = first + 4;
            auto influence = [](const float* box, float x, float y) {
                const float width = box[2] - box[0], height = box[3] - box[1];
                if (width <= 0.f || height <= 0.f) return 0.f;
                const float dx = std::abs((x - box[0]) / width - 0.5f) * 2.f;
                const float dy = std::abs((y - box[1]) / height - 0.5f) * 2.f;
                return std::max(0.f, 1.f - std::max(dx, dy));
            };
            for (int64_t y = 0; y < height; ++y) {
                for (int64_t x = 0; x < width; ++x) {
                    const float px = (x + 0.5f) / width, py = (y + 0.5f) / height;
                    const float a = influence(first, px, py), b = influence(second, px, py);
                    if ((a > 0.f) == (b > 0.f)) continue;
                    const auto row = target->start + (t * height + y) * width + x;
                    f.query[row * f.rank + frames] = (boost * a - suppress * b) * scale;
                    f.query[row * f.rank + frames + 1] = (boost * b - suppress * a) * scale;
                    ++covered[a > 0.f ? 0 : 1];
                }
            }
        }
        if (covered[0] == 0 || covered[1] == 0) {
            for (auto row = target->start; row < target->end; ++row) {
                f.query[row * f.rank + frames] = 0.f;
                f.query[row * f.rank + frames + 1] = 0.f;
            }
            return {};
        }
        for (size_t subject = 0; subject < reference.size(); ++subject)
            for (auto key = reference[subject]->start; key < reference[subject]->end; ++key)
                f.key[key * f.rank + frames + subject] = 1.f;
        return covered;
    }

    static std::vector<ggml_fp16_t> tara_attention_mask(const TaraFactors& factors, int64_t head_dim) {
        if (factors.tokens <= 0 || factors.tokens > 4096)
            throw std::runtime_error("TARA native attention mask exceeds 32 MiB");
        const auto n = factors.tokens;
        const auto rank = factors.rank;
        std::vector<ggml_fp16_t> mask(static_cast<size_t>(n*n), ggml_fp32_to_fp16(0.f));
        std::vector<std::pair<int64_t, float>> components;
        components.reserve(3);
        const float scale = 1.f / std::sqrt(static_cast<float>(head_dim));
        for (int64_t row = 0; row < n; ++row) {
            const auto begin = factors.query.data() + row * rank;
            components.clear();
            for (int64_t i = 0; i < rank; ++i)
                if (begin[i] != 0.f) components.emplace_back(i, begin[i] * scale);
            if (components.empty()) continue;
            for (int64_t key = 0; key < n; ++key) {
                float value = 0.f;
                for (auto [component, query_scale] : components)
                    value += query_scale * factors.key[key*rank+component];
                mask[row*n+key] = ggml_fp32_to_fp16(value);
            }
        }
        return mask;
    }

    struct MiniMaxH3Runner : public DiffusionModelRunner {''')
replace("sd::Tensor<float> tara_mask_input_cache;","sd::Tensor<float> tara_mask_input_cache;\n        sd::Tensor<float> tara_query_input_cache, tara_key_input_cache;")
replace("            ggml_tensor* tara_mask=nullptr;", "            TaraAttentionInputs tara_inputs;\n            const TaraAttentionInputs* tara=nullptr;")
replace('if (mode!="rope" && mode!="oracle") throw std::runtime_error("NM_H3_TARA_LAB must be rope or oracle");','if (mode!="rope" && mode!="oracle" && mode!="compact") throw std::runtime_error("NM_H3_TARA_LAB must be rope, oracle or compact");')
replace("                    tara_mask=make_input(tara_mask_input_cache);","                    tara_inputs.dense=make_input(tara_mask_input_cache);\n                    tara=&tara_inputs;")
replace("            }\n            position_input_cache = sd::Tensor<float>(",'''                if (mode=="compact") {
                    int guide=-1;
                    for(const auto& b:reference_blocks)
                        if(b.kind==MiniMaxH3ReferenceKind::VIDEO||b.kind==MiniMaxH3ReferenceKind::VIDEO_AUDIO)guide=b.video_index;
                    auto f=tara_factor(layout,guide,video_input_cache.shape()[2],config.attention_head_dim);
                    // Tensor owns its data vector. Move each factor to avoid staging
                    // a second copy of both buffers before the backend upload.
                    tara_query_input_cache=sd::Tensor<float>({f.rank,f.tokens},std::move(f.query));
                    tara_key_input_cache=sd::Tensor<float>({f.rank,f.tokens},std::move(f.key));
                    tara_inputs.query=make_input(tara_query_input_cache);
                    tara_inputs.key=make_input(tara_key_input_cache);
                    tara=&tara_inputs;
                }
            }
            position_input_cache = sd::Tensor<float>(''')
if "video_sigma_next, tara_mask);" in s:
    replace("video_sigma_next, tara_mask);", "video_sigma_next, tara);")
else:
    replace("layout.audio_segment, tara_mask);","layout.audio_segment, tara);")
# Fix the upstream empty-tag default: tag 1 throughout the text span.
# A -1 sentinel is valid only after the last token, never as a modulation row.
replace("int current_tag   = text_tags.empty() ? 1 : text_tags[0];",
        """if (!text_tags.empty() && text_tags.numel()!=text_len)
            throw std::runtime_error("H3 text tag length mismatch");
        int current_tag   = text_tags.empty() ? 1 : text_tags[0];""")
tag_default = "int tag = i < text_len ? (text_tags.empty() ? 1 : text_tags[i]) : -1;"
if tag_default not in s:
    replace("int tag = i < text_len && !text_tags.empty() ? text_tags[i] : -1;", tag_default)
p.write_text(s)
print("H3 main transformer compact flash-attention graph integrated; strict support check enabled")
