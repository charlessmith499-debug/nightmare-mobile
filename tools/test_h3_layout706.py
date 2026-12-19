"""Compile the patched MiniMax layout with its real Tensor type, without linking a device driver."""
import subprocess,sys,tempfile
from pathlib import Path
src=Path(sys.argv[1]).resolve()/'src'
model=src/'model/diffusion'
header=(model/'minimax_h3.hpp').read_text()
def between(s,a,b):
    start=s.index(a)
    return s[start:s.index(b,start)]
code='''#include <cassert>
#include <iostream>
#include "core/tensor.hpp"
#define GGML_ASSERT assert
'''
code+=between((model/'model.hpp').read_text(),'enum class MiniMaxH3ReferenceKind','struct MiniMaxH3DiffusionExtra')
code+=between(header,'constexpr float FRAME_RESCALE','inline constexpr std::array')
code+=between(header,'struct TokenModulationSpan','static std::vector<ggml_tensor*> modulation_row')
code+=between(header,'struct PackedSequenceLayout','struct MiniMaxH3Runner')
code+="""
int main() {
  using Kind=MiniMaxH3ReferenceKind;
  for (int shot=1;shot<=85;shot++) {
    std::vector<MiniMaxH3ReferenceBlock> blocks={{Kind::IMAGE,0,-1},{Kind::IMAGE,1,-1},{Kind::AUDIO,-1,0}};
    std::vector<int32_t> offsets=shot==1 ? std::vector<int32_t>{0,24,72} : std::vector<int32_t>{-2,-1,24,72,0};
    std::vector<sd::Tensor<float>> images;
    for(size_t i=0;i<offsets.size()+2;i++) images.emplace_back(std::vector<int64_t>{4,4,1,16});
    const auto count=static_cast<int64_t>(offsets.size());
    auto layout=build_layout(10,22,4,4,120,images,{sd::Tensor<float>({120,2,16})},
        sd::Tensor<int32_t>({count},offsets),blocks,{},0.25f,0.25f);
    auto at=[&](int64_t n){return layout.positions.at(n*3);};
    float start=at(layout.video_segment.start);
    assert(start==at(layout.audio_segment.start));
    int seen=0;
    int64_t cursor=0;
    for(auto s:layout.sequence_segments) {
      assert(s.start==cursor && s.end>s.start);
      cursor=s.end;
      if(s.kind!=SequenceKind::CONDITION_VIDEO) continue;
      assert(s.source_index==seen);
      if(seen<2) assert(at(s.start)<start);
      else assert(std::abs(at(s.start)-start-FRAME_RESCALE*offsets.at(seen-2))<0.0001f);
      ++seen;
    }
    assert(seen==count+2 && cursor*3==static_cast<int64_t>(layout.positions.size()));
  }
  std::cout<<"85 predictor layouts passed: identities, timed guides, history, start, audio and target rows"<<std::endl;
}
"""
with tempfile.TemporaryDirectory() as d:
    binary=d+'/layout'
    subprocess.run(['c++','-std=c++17','-I'+str(src),'-x','c++','-','-o',binary],input=code,text=True,check=True)
    subprocess.run([binary],check=True)
# Exercise the same native buffer partition used by the Android engine before sampling.
cpp=src.parents[2]
bridge=(cpp/'dit/DitEngine.cpp').read_text()
route=between(bridge,'  std::vector<sd_image_t> av_refs, guides;', '  sd_audio_t reference_audio')
program=r'''
#include <cassert>
#include <string>
#include <vector>
#include "DitEngine.h"
#include "stable-diffusion.h"
static_assert(DIT_ENGINE_ABI_VERSION==114);
struct Error { std::string last_error; };
bool accept(dit_video_params *params) {
    Error state; Error *ctx=&state;
    sd_vid_gen_params_t gen{};
    gen.video_frames=73;
''' + route + r'''
    assert(gen.ref_images_count==2);
    for(int i=0;i<2;i++) assert(gen.ref_images[i].data==params->av_reference_rgb[i]);
    assert(gen.studio_count==params->av_reference_count-2);
    for(int i=0;i<gen.studio_count;i++) {
        assert(gen.studio_guides[i].data==params->av_reference_rgb[i+2]);
        assert(gen.studio_frames[i]==params->av_frame_indices[i+2]);
    }
    return true;
}
int main() {
    dit_video_params p{};
    uint8_t data[6][3072]{};
    const uint8_t* buffers[6]={data[0],data[1],data[2],data[3],data[4],data[5]};
    int dims[6]={32,32,32,32,32,32};
    int frames[6]={-1000,-1000,-2,-1,24,72};
    p.av_reference_rgb=buffers; p.av_reference_count=6;
    p.av_reference_height=dims; p.av_reference_width=dims;
    p.av_frame_indices=frames; p.start_image_rgb=data[0];
    assert(accept(&p));
    p.start_image_rgb=nullptr; assert(!accept(&p));
    frames[2]=0; frames[3]=12; assert(accept(&p));
    p.start_image_rgb=data[0]; assert(!accept(&p));
    frames[2]=1; assert(accept(&p));
    frames[5]=73; assert(!accept(&p));
    frames[5]=24; assert(!accept(&p));
    frames[5]=72; dims[3]=31; assert(!accept(&p));
    dims[3]=32; p.av_frame_indices=nullptr; assert(!accept(&p));
    p.av_reference_count=2; p.av_frame_indices=frames; assert(accept(&p));
}
'''
with tempfile.TemporaryDirectory() as d:
    binary=d+'/bridge'
    subprocess.run(['c++','-std=c++17','-I'+str(cpp/'include'),'-I'+str(src.parent/'include'),'-x','c++','-','-o',binary],input=program,text=True,check=True)
    subprocess.run([binary],check=True)
    print('ABI 114 engine buffer routing and rejection cases passed')
