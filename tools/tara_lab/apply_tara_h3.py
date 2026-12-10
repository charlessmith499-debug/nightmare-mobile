"""Opt-in TARA correctness patch for exact standalone H3 pin (not production ABI).
No media or model weights in this script. Do not apply to the installed engine.
"""
from pathlib import Path
import sys
p=Path(sys.argv[1])
s=p.read_text()
def replace(old,new):
    global s
    if s.count(old)!=1: raise RuntimeError(f"Expected exactly one match: {old[:100]!r}, got {s.count(old)}")
    s=s.replace(old,new,1)
replace("#include <cmath>","#include <cmath>\n#include <cstdlib>\n#include <stdexcept>")
replace("ggml_tensor* pe = nullptr) {","ggml_tensor* pe = nullptr,\n                             ggml_tensor* tara_mask = nullptr) {")
replace("static_cast<int>(heads),\n                                              nullptr,","static_cast<int>(heads),\n                                              tara_mask,")
replace("const std::vector<TokenModulationSpan>& segments,\n                             ggml_tensor* pe) {","const std::vector<TokenModulationSpan>& segments,\n                             ggml_tensor* pe, ggml_tensor* tara_mask = nullptr) {")
replace("attn->forward(ctx, h, pe),","attn->forward(ctx, h, pe, tara_mask),")
shipping = "float sigma_next) {\n            auto video_proj" in s
if shipping:
    replace("float sigma_next) {\n            auto video_proj",
            "float sigma_next, ggml_tensor* tara_mask = nullptr) {\n            auto video_proj")
    replace("rot_dim > 0 && !composed)", "rot_dim > 0 && !composed && !tara_mask)")
else:
    replace("const TokenModulationSpan& audio_segment) {\n            auto video_proj","const TokenModulationSpan& audio_segment,\n                                                      ggml_tensor* tara_mask = nullptr) {\n            auto video_proj")
replace("block->forward(ctx, h, t_emb, segments, pe);","block->forward(ctx, h, t_emb, segments, pe, tara_mask);")
replace("    struct MiniMaxH3Runner : public DiffusionModelRunner {",'''    // Experimental layout adapter. Preserve all non-motion coordinates.
    // The caller opts in explicitly, and must supply exactly one native video.
    static std::vector<float> tara_prepare(PackedSequenceLayout& layout,
                  const std::vector<MiniMaxH3ReferenceBlock>& blocks,
                  const std::vector<sd::Tensor<float>>& videos, int64_t target_frames,
                  bool bias_enabled) {
        int idx=-1;
        for (const auto& b : blocks) {
            if (b.kind != MiniMaxH3ReferenceKind::IMAGE && b.kind != MiniMaxH3ReferenceKind::AUDIO) {
                if (idx>=0 || b.video_index<0) throw std::runtime_error("TARA lab requires one explicit motion video");
                idx=b.video_index;
            }
        }
        if (idx<0 || static_cast<size_t>(idx)>=videos.size() || target_frames<=0 ||
            videos[idx].shape()[2]!=target_frames) throw std::runtime_error("TARA: unmatched native video grid");
        const SequenceSegment* guide=nullptr; const SequenceSegment* target=nullptr;
        for (const auto& seg : layout.sequence_segments) {
            if (seg.kind==SequenceKind::CONDITION_VIDEO && seg.source_index==idx) {
                if (guide) throw std::runtime_error("TARA duplicate guide segment");
                guide=&seg;
            }
            if (seg.kind==SequenceKind::TARGET_VIDEO) target=&seg;
        }
        const int64_t n=static_cast<int64_t>(layout.positions.size()/3);
        if (!guide || !target || guide->start<0 || guide->end>n || target->start<0 || target->end>n ||
            guide->end<=guide->start || target->end<=target->start ||
            (guide->end-guide->start)%target_frames || (target->end-target->start)%target_frames)
            throw std::runtime_error("TARA invalid token layout");
        const int64_t gpf=(guide->end-guide->start)/target_frames, qpf=(target->end-target->start)/target_frames;
        const float delta=layout.positions[3*target->start]-layout.positions[3*guide->start];
        // Verify identical temporal cadence before modifying anything.
        for (int64_t f=0; f<target_frames; ++f) {
            const float t=layout.positions[3*(target->start+f*qpf)];
            const float g=layout.positions[3*(guide->start+f*gpf)]+delta;
            if (std::abs(t-g)>1e-3f) throw std::runtime_error("TARA cadence mismatch");
        }
        for (int64_t j=guide->start;j<guide->end;++j) layout.positions[3*j]+=delta;
        if (!bias_enabled) return {};
        // Dense mask is ONLY a tiny numerical reference. Reject real-size sequences
        // rather than silently allocating gigabytes or pretending NPU support.
        if (n>1024) throw std::runtime_error("TARA dense oracle limited to 1024 tokens; compact kernel required");
        std::vector<float> mask(static_cast<size_t>(n*n),0.f);
        // Native clock: 24 fps * FRAME_RESCALE = 40 units/s.
        for(int64_t i=target->start;i<target->end;++i)
            for(int64_t j=guide->start;j<guide->end;++j){
                float dt=std::abs(layout.positions[3*i]-layout.positions[3*j])/40.f;
                float z=std::max(0.f,dt-.20f)/.25f;
                mask[static_cast<size_t>(i*n+j)]=-std::min(6.f,2.f*z*z);
            }
        return mask;
    }

    struct MiniMaxH3Runner : public DiffusionModelRunner {''')
replace("sd::Tensor<float> position_input_cache;","sd::Tensor<float> position_input_cache;\n        sd::Tensor<float> tara_mask_input_cache;")
replace("            position_input_cache = sd::Tensor<float>(","""            ggml_tensor* tara_mask=nullptr;
            const char* tara_mode=std::getenv("NM_H3_TARA_LAB");
            if (tara_mode) {
                const std::string mode(tara_mode);
                if (mode!="rope" && mode!="oracle") throw std::runtime_error("NM_H3_TARA_LAB must be rope or oracle");
                auto values=tara_prepare(layout, reference_blocks, condition_videos, video_input_cache.shape()[2], mode=="oracle");
                if (!values.empty()) {
                    const int64_t n=static_cast<int64_t>(layout.positions.size()/3);
                    tara_mask_input_cache=sd::Tensor<float>({n,n},std::move(values));
                    tara_mask=make_input(tara_mask_input_cache);
                }
            }
            position_input_cache = sd::Tensor<float>(""")
if shipping:
    replace("video_sigma_next);\n            // Convert",
            "video_sigma_next, tara_mask);\n            // Convert")
else:
    replace("layout.audio_segment);\n            // Convert","layout.audio_segment, tara_mask);\n            // Convert")
p.write_text(s)
print("Exact pin H3 layout, temporal RoPE and bounded additive bias patched")
