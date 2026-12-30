#include "pipeline/nm_held_latents.hpp"
#include <cassert>
#include <cstdlib>
#include <unistd.h>

static sd::Tensor<float> packed(int frames, float base) {
    int n = NmHeldLatents::steps_of(frames), audio = NmHeldLatents::audio_at(frames,24);
    int area = 4*n;
    sd::Tensor<float> t({2,2,n,24+(64*audio+area-1)/area});
    for (int64_t i=0;i<t.numel();++i) t.data()[i]=base+float(i);
    return t;
}
int main() {
    char dir[]="/tmp/studio-h3-latents-XXXXXX"; assert(::mkdtemp(dir));
    auto path=std::string(dir)+"/tail";
    auto a=packed(56,1); NmHeldLatents tail, loaded; std::string why;
    const int audio=NmHeldLatents::audio_at(56,24), steps=NmHeldLatents::steps_of(56);
    assert(tail.take(a,24,audio,56,24,&why));
    assert(tail.save(path,&why) && loaded.load(path,&why));
    for (int count : {5,22}) {
        auto b=packed(39,-100000); auto before=b;
        sd::Tensor<float> mask; int v=0,s=0;
        const int next_audio=NmHeldLatents::audio_at(39,24), next_steps=NmHeldLatents::steps_of(39);
        assert(loaded.hold(count,24,24,next_audio,&b,&mask,&v,&s,&why));
        assert(v==NmHeldLatents::steps_of(count) && s>0);
        for (int c=0;c<24;++c) for(int t=0;t<next_steps;++t) for (int px=0;px<4;++px) {
            int ix=4*(c*next_steps+t)+px;
            assert(mask.data()[ix]==(t<v?0.f:1.f));
            assert(b.data()[ix]==(t<v?a.data()[4*(c*steps+steps-v+t)+px]:before.data()[ix]));
        }
        const int first=NmHeldLatents::audio_at(56-count,24);
        for(int ch=0;ch<64;++ch) for(int t=0;t<next_audio;++t) {
            int ix=4*next_steps*24+ch*next_audio+t;
            assert(mask.data()[ix]==(t<s?0.f:1.f));
            assert(b.data()[ix]==(t<s?a.data()[4*steps*24+ch*audio+first+t]:before.data()[ix]));
        }
        assert(!loaded.hold(6,24,24,next_audio,&b,&mask,&v,&s,&why));
    }
    // Invalid file length rejected before allocation.
    assert(::truncate(path.c_str(),36)==0);
    assert(!loaded.load(path,&why));
    std::remove(path.c_str()); assert(::rmdir(dir)==0);
    std::puts("ABI115 packed A/V checkpoint roundtrip and 5/22-frame masks passed");
}
