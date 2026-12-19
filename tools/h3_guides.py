"""Stage the paired ABI 114 edits only on the exact, already patched ABI 113 trees."""
from pathlib import Path
import sys
mode, root = sys.argv[1:]
root = Path(root)
def edit(path, old, new):
    data = path.read_bytes()
    eol = b'\r\n' if b'\r\n' in data else b'\n'
    def enc(x): return x.encode().replace(b'\n', eol)
    assert data.count(enc(old)) == 1, (path,old)
    path.write_bytes(data.replace(enc(old),enc(new)))

if mode in ('engine','core'):
    header = root/('include/DitEngine.h' if mode=='engine' else 'backend/src/DitEngine.h')
    edit(header,'#define DIT_ENGINE_ABI_VERSION 113','#define DIT_ENGINE_ABI_VERSION 114')
    edit(header,'  int av_reference_count;', '''  int av_reference_count;
  // -1000 denotes independent identity/scene images. Other offsets address decoded frames.
  const int *av_frame_indices;''')

if mode=='core':
    endpoint=root/'backend/src/VideoEndpoint.hpp'
    pipeline=root/'backend/src/PipelineDit.hpp'
    edit(endpoint,'refs.size() > 4','refs.size() > 8')
    edit(endpoint,'VideoRequest::AvReference ref;', '''VideoRequest::AvReference ref;
          ref.frame = entry.value("frame_index", -1000);''')
    edit(endpoint,'pixels > 1024u * 1024u','pixels > 2u * 1024u * 1024u')
    edit(endpoint,'const auto raw = base64_decode(encoded);','auto raw = base64_decode(encoded);') if endpoint.read_text().count('const auto raw = base64_decode(encoded);')==1 else None
    edit(pipeline,'struct AvReference {','struct AvReference {\n    int frame = -1000;')
    edit(pipeline,'if (!req.av_references.empty()) {','''std::vector<int> av_indices;
    if (!req.av_references.empty()) {''')
    edit(pipeline,'req.av_references.size() > 4','req.av_references.size() > 8')
    edit(pipeline,'av_ptrs.push_back(ref.rgb.data());','''av_indices.push_back(ref.frame);
        av_ptrs.push_back(ref.rgb.data());''')
    edit(pipeline,'params.av_reference_rgb = av_ptrs.data();','''params.av_frame_indices = av_indices.data();
      params.av_reference_rgb = av_ptrs.data();''')

if mode=='engine':
    engine=root/'dit/DitEngine.cpp'
    sd=root/'3rdparty/stable-diffusion.cpp'
    edit(engine,'std::vector<sd_image_t> av_refs;', '''std::vector<sd_image_t> av_refs, guides;
  std::vector<int> guide_frames;''')
    edit(engine,'params->av_reference_count > 4','params->av_reference_count > 8 || !params->av_frame_indices')
    edit(engine,'(pixels += uint64_t(w) * uint64_t(h)) > 1024u * 1024u','(pixels += uint64_t(w) * uint64_t(h)) > 2u * 1024u * 1024u')
    edit(engine,'      av_refs.push_back(image);','''      const int frame = params->av_frame_indices[i];
      if (frame == -1000) {
        if (av_refs.size() >= 4 || !guides.empty()) {
          ctx->last_error = "Invalid independent H3 reference order";
          return false;
        }
        av_refs.push_back(image);
      } else {
        if (av_refs.empty() || guides.size() >= 4 ||
            (frame < 0 && (frame != -2 && frame != -1)) ||
            (frame <= 0 && params->start_image_rgb && frame == 0) ||
            (frame < 0 && !params->start_image_rgb) || frame >= gen.video_frames ||
            (!guide_frames.empty() && frame <= guide_frames.back())) {
          ctx->last_error = "Invalid H3 guide offset, order or count";
          return false;
        }
        guides.push_back(image);
        guide_frames.push_back(frame);
      }''')
    edit(engine,'    gen.ref_images = av_refs.data();','''    gen.studio_guides = guides.data();
    gen.studio_frames = guide_frames.data();
    gen.studio_count = static_cast<int>(guides.size());
    gen.ref_images = av_refs.data();''')
    edit(sd/'include/stable-diffusion.h','} sd_vid_gen_params_t;', '''    const sd_image_t* studio_guides;
    const int* studio_frames;
    int studio_count;
} sd_vid_gen_params_t;''')
    video=sd/'src/pipeline/video.cpp'
    edit(video,'            // Keyframes are appended after all reference latents.', '''            // Only the independent images enter the vision-language reference block list.
            if (sd_vid_gen_params->studio_count) {
                if (!has_references || !sd_vid_gen_params->studio_guides ||
                    !sd_vid_gen_params->studio_frames || sd_vid_gen_params->studio_count < 1 ||
                    sd_vid_gen_params->studio_count > 4) return std::nullopt;
                for (int i = 0; i < sd_vid_gen_params->studio_count; ++i) {
                    const int frame = sd_vid_gen_params->studio_frames[i];
                    const auto& source = sd_vid_gen_params->studio_guides[i];
                    if (frame < -2 || frame >= request->frames || !source.data ||
                        source.channel != 3 || source.width < 32 || source.height < 32 ||
                        source.width > 1024 || source.height > 1024) return std::nullopt;
                    auto pixels = sd_image_to_tensor(source, request->width, request->height);
                    if (pixels.empty() || !add_keyframe(pixels, frame, "timed guide")) return std::nullopt;
                }
            }
            // Keyframes are appended after all reference latents.''')
    model=sd/'src/model/diffusion/minimax_h3.hpp'
    edit(model,'''                GGML_ASSERT(count_keys == 1 && count_keys <= condition_videos.size());
                const size_t index = condition_videos.size() - count_keys;
                GGML_ASSERT(keyframe_indices[0] == 0);''','''                GGML_ASSERT(count_keys <= 5 && count_keys <= condition_videos.size());
                const size_t first_key = condition_videos.size() - count_keys;''')
    edit(model,'static_cast<size_t>(block.video_index) < index);','static_cast<size_t>(block.video_index) < first_key);')
    data=model.read_text()
    start=data.index('                const auto& condition = condition_videos[index];',data.index('const size_t first_key'))
    block=data[start:data.index('            }\n        }\n\n        if (audio_t',start)]
    edit(model,block,'''                for (size_t k = 0; k < count_keys; ++k) {
                    const size_t index = first_key + k;
                    const float position = cursor + FRAME_RESCALE * keyframe_indices[static_cast<int64_t>(k)];
'''+''.join('    '+line for line in block.replace('append_position(cursor,','append_position(position,').splitlines(True))+'''                }
''')
    # Request-local only. Identical immutable media and encoder for both CFG passes.
    cond=sd/'src/conditioning/conditioner.hpp'
    edit(cond,'struct ConditionerParams {','''using H3VisionCache = std::vector<std::vector<sd::Tensor<float>>>;
struct ConditionerParams {''')
    edit(cond,'    RefImageParams ref_image_params;','''    RefImageParams ref_image_params;
    H3VisionCache* h3_vision_cache = nullptr;''')
    edit(video,'        condition_params.minimax_h3_references = &latents.minimax_presentation_refs;','''        condition_params.minimax_h3_references = &latents.minimax_presentation_refs;
        H3VisionCache vision;
        if (request.use_uncond && sd_version_is_minimax_h3(sd->version)) {
            vision.resize(4);
            condition_params.h3_vision_cache = &vision;
        }''')
    edit(cond,'''                            add_vision_outputs(llm->encode_image_outputs(n_threads,
                                                                         resized,
                                                                         false),''','''                            auto* cache = conditioner_params.h3_vision_cache;
                            auto* slot = cache && picture_index <= static_cast<int>(cache->size())
                                ? &(*cache)[picture_index - 1] : nullptr;
                            const bool hit = slot && !slot->empty();
                            auto outputs = hit ? std::move(*slot)
                                : llm->encode_image_outputs(n_threads, resized, false);
                            if (!hit && slot && outputs.size() == 4) {
                                int64_t elements = 0;
                                for (const auto& x : outputs) elements += x.numel();
                                if (elements <= 1024 * 1024) *slot = outputs;
                            }
                            add_vision_outputs(std::move(outputs),''')
    edit(sd/'src/tokenizers/qwen2_tokenizer.cpp','    return qwen2_token_split(text);','''    // Pure pretokenization only. Never reuse prompt embeddings across model or media changes.
    static thread_local std::string previous;
    static thread_local std::vector<std::string> pieces;
    if (text.empty() || text.size() > 8192) return qwen2_token_split(text);
    if (text != previous) {
        auto next = qwen2_token_split(text);
        previous = text;
        pieces = std::move(next);
    }
    return pieces;''')
