from pathlib import Path
import sys
s=Path(sys.argv[1]).read_text()
start=s.index('    static float video_span(int64_t frame)')
end=s.index('    struct MiniMaxH3Runner :',start)
actual=s[start:end]
assert 'static PackedSequenceLayout build_layout(' in actual
header=r"""
#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <cstdio>
#include <csignal>
#include <sys/wait.h>
#include <unistd.h>
#include <utility>
#include <vector>
#define GGML_ASSERT(x) assert(x)
namespace sd {
template<class T> struct Tensor {
    std::vector<int64_t> dims;
    std::vector<T> values;
    Tensor()=default;
    Tensor(std::vector<int64_t> d,std::vector<T> v={}):dims(std::move(d)),values(std::move(v)){}
    bool empty() const {return dims.empty();}
    const std::vector<int64_t>& shape() const {return dims;}
    T operator[](int64_t i) const {return values.at(static_cast<size_t>(i));}
};
}
enum class SequenceKind {TEXT,CONDITION_VIDEO,CONDITION_AUDIO,TARGET_VIDEO,TARGET_AUDIO};
struct SequenceSegment {int64_t start,end;SequenceKind kind;int32_t index=-1;};
struct TokenModulationSpan {int64_t start,end;int timestep;};
enum class MiniMaxH3ReferenceKind {IMAGE,VIDEO,AUDIO,VIDEO_AUDIO};
struct MiniMaxH3ReferenceBlock {
    MiniMaxH3ReferenceKind kind;
    int32_t video_index=-1,audio_index=-1;
};
struct Harness {
    static constexpr float FRAME_RESCALE=5.f/3.f;
    static constexpr float VISUAL_COND_TIMESTEP=1.f;
    struct PackedSequenceLayout {
        std::vector<float> positions;
        std::vector<TokenModulationSpan> segments;
        std::vector<SequenceSegment> sequence_segments;
        TokenModulationSpan video_segment{},audio_segment{};
        std::vector<float> timesteps;
    };
"""
footer=r"""
};
int main() {
    using V=sd::Tensor<float>;
    using I=sd::Tensor<int32_t>;
    std::vector<V> guides={V({4,4,1}),V({4,4,1}),V({4,4,1}),V({4,4,1})};
    // Exercise actual H3 lengths, including a guide on either
    // side of the VAE group boundary and the very last pixel frame.
    for (int frames : {22,39,56,73,90,107,124,243}) {
        int latents=2+5*((frames-5)/17);
        std::vector<int32_t> indices={0,16,17,frames-1};
        auto native=Harness::build_layout(2,latents,4,4,2,guides,{},I({4},indices),{},I{},.5f,.5f);
        for (int i=0;i<4;++i) {
            const auto& seg=native.sequence_segments.at(i+1);
            float expected=2.f+indices[i]*5.f/3.f;
            for (int64_t j=seg.start; j<seg.end; ++j)
                assert(std::abs(native.positions.at(j*3)-expected)<.001f);
        }
    }
    auto layout=Harness::build_layout(2,5,4,4,2,guides,{},I({4},{0,4,12,16}),{},I{},.5f,.5f);
    assert(layout.sequence_segments.size()==7);
    for(int i=0;i<4;++i) {
        const auto& seg=layout.sequence_segments[1+i];
        assert(seg.kind==SequenceKind::CONDITION_VIDEO && seg.index==i);
        assert(seg.end-seg.start==4);
        float t=layout.positions.at(static_cast<size_t>(seg.start)*3);
        assert(std::isfinite(t));
        if(i==0) assert(std::abs(t-2.f)<.0001f);
        if(i==3) assert(std::abs(t-(2.f+(17.f-1.f)*5.f/3.f))<.0001f);
        if(i>0) assert(t>layout.positions.at(static_cast<size_t>(layout.sequence_segments[i].start)*3));
    }
    assert(layout.positions.size()==static_cast<size_t>(layout.video_segment.end)*3);
    std::vector<MiniMaxH3ReferenceBlock> refs={{MiniMaxH3ReferenceKind::IMAGE,0,-1}};
    auto ref=Harness::build_layout(2,5,4,4,2,{V({4,4,1})},{},I{},refs,I{},.5f,.5f);
    assert(ref.sequence_segments.size()==4);
    assert(ref.sequence_segments[1].kind==SequenceKind::CONDITION_VIDEO);
    assert(ref.sequence_segments[1].index==0);
    assert(ref.positions.size()==static_cast<size_t>(ref.video_segment.end)*3);
    // Different spatial dimensions and temporal depths exercise real token accounting.
    auto mixed=Harness::build_layout(3,1,6,4,1,{V({6,4,2}),V({4,6,1})},{},I({2},{0,0}),{},I{},.25f,.75f);
    assert(mixed.sequence_segments.size()==5);
    assert(mixed.sequence_segments[1].end-mixed.sequence_segments[1].start==12);
    assert(mixed.sequence_segments[2].end-mixed.sequence_segments[2].start==6);
    assert(mixed.audio_segment.end-mixed.audio_segment.start==2);
    assert(mixed.video_segment.end-mixed.video_segment.start==6);
    assert(mixed.positions.size()==static_cast<size_t>(mixed.video_segment.end)*3);
    // Empty guide list and one latent frame are valid boundaries.
    auto bare=Harness::build_layout(1,1,4,4,1,{},{},I{}, {},I{},.1f,.2f);
    assert(bare.sequence_segments.size()==3);
    assert(bare.video_segment.end-bare.video_segment.start==4);
    assert(bare.positions.size()==static_cast<size_t>(bare.video_segment.end)*3);
    // Ref2VA audio and video/audio blocks follow reference-block order.
    std::vector<MiniMaxH3ReferenceBlock> combo={
        {MiniMaxH3ReferenceKind::AUDIO,-1,0},
        {MiniMaxH3ReferenceKind::VIDEO_AUDIO,0,0}};
    auto combined=Harness::build_layout(2,2,4,4,1,{V({4,4,2})},{V({3})},
                                         I{},combo,I{},.3f,.6f);
    assert(combined.sequence_segments.size()==6);
    assert(combined.sequence_segments[1].kind==SequenceKind::CONDITION_AUDIO);
    assert(combined.sequence_segments[2].kind==SequenceKind::CONDITION_AUDIO);
    assert(combined.sequence_segments[3].kind==SequenceKind::CONDITION_VIDEO);
    assert(combined.sequence_segments[3].end-combined.sequence_segments[3].start==8);
    assert(combined.positions.size()==static_cast<size_t>(combined.video_segment.end)*3);
    // Malformed keyframe cardinality must not silently map missing indices.
    bool rejected=false;
    try {
        (void)Harness::build_layout(2,2,4,4,1,{V({4,4,1}),V({4,4,1})},{},
                                    I({1},{0}),{},I{},.3f,.6f);
    } catch (const std::out_of_range&) {rejected=true;}
    assert(rejected);
    // Production GGML_ASSERT must abort on missing Ref2VA video/audio indices.
    auto must_abort=[](bool missing_video) {
        pid_t pid=fork();
        assert(pid>=0);
        if(pid==0) {
            (void)freopen("/dev/null","w",stderr);
            std::vector<MiniMaxH3ReferenceBlock> bad={
                missing_video
                    ? MiniMaxH3ReferenceBlock{MiniMaxH3ReferenceKind::IMAGE,1,-1}
                    : MiniMaxH3ReferenceBlock{MiniMaxH3ReferenceKind::AUDIO,-1,1}};
            (void)Harness::build_layout(2,2,4,4,1,{V({4,4,1})},{V({2})},
                                        I{},bad,I{},.3f,.6f);
            _exit(0);
        }
        int status=0;
        assert(waitpid(pid,&status,0)==pid);
        assert(WIFSIGNALED(status) && WTERMSIG(status)==SIGABRT);
    };
    must_abort(true);
    must_abort(false);
}
"""
if len(sys.argv) == 3:
    mixed = r"""
    std::vector<V> inputs = {V({4,4,1}), V({6,4,1})};
    inputs.insert(inputs.end(), guides.begin(), guides.end());
    refs.push_back({MiniMaxH3ReferenceKind::IMAGE,1,-1});
    auto actors = Harness::build_layout(2,5,4,4,2,inputs,{},I({4},{0,4,12,16}),refs,I{},.5f,.5f);
    assert(actors.sequence_segments.size()==9);
    float origin = actors.positions.at(actors.video_segment.start*3);
    assert(origin == 4.f);
    assert(actors.positions.at(actors.audio_segment.start*3)==origin);
    const float expected[] = {2.f,3.f,origin,origin+4*5.f/3,origin+12*5.f/3,origin+16*5.f/3};
    for(int i=0;i<6;++i) {
        const auto& seg=actors.sequence_segments.at(1+i);
        assert(seg.kind==SequenceKind::CONDITION_VIDEO && seg.index==i);
        assert(seg.end-seg.start==(i==1?6:4));
        for(auto j=seg.start;j<seg.end;++j)
            assert(std::abs(actors.positions.at(j*3)-expected[i])<.001f);
    }
    """
    footer = footer.replace('// Different spatial dimensions', mixed+"    // ABI 113: verify all supported identity counts, with identity references\n    // preceding the four timed pose guides. Every pose must retain its\n    // absolute pixel-frame timestamp relative to the target video origin.\n    for (int identity_count=1; identity_count<=4; ++identity_count) {\n        std::vector<V> input;\n        std::vector<MiniMaxH3ReferenceBlock> identity_refs;\n        for (int n=0; n<identity_count; ++n) {\n            input.push_back(V({4+n,4,1}));\n            identity_refs.push_back({MiniMaxH3ReferenceKind::IMAGE,n,-1});\n        }\n        input.insert(input.end(), guides.begin(), guides.end());\n        auto result=Harness::build_layout(2,5,4,4,2,input,{},\n                                         I({4},{0,4,12,16}),identity_refs,I{},.5f,.5f);\n        assert(result.sequence_segments.size()==static_cast<size_t>(identity_count+7));\n        const float origin=result.positions.at(result.video_segment.start*3);\n        assert(result.positions.at(result.audio_segment.start*3)==origin);\n        for (int n=0; n<identity_count; ++n) {\n            const auto& seg=result.sequence_segments.at(1+n);\n            assert(seg.kind==SequenceKind::CONDITION_VIDEO && seg.index==n);\n            assert(result.positions.at(seg.start*3)<origin);\n        }\n        const int frame_numbers[]={0,4,12,16};\n        for (int n=0; n<4; ++n) {\n            const auto& seg=result.sequence_segments.at(1+identity_count+n);\n            assert(seg.kind==SequenceKind::CONDITION_VIDEO &&\n                   seg.index==identity_count+n);\n            assert(std::abs(result.positions.at(seg.start*3) -\n                   (origin+frame_numbers[n]*5.f/3.f))<.001f);\n        }\n    }\n"+'// Different spatial dimensions')
    assert 'auto actors =' in footer
Path(sys.argv[2] if len(sys.argv)==3 else '/tmp/h3_actual_layout.cpp').write_text(header+actual+footer)
