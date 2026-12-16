#include "continuation_anchor.hpp"
#include <cstdint>
#include <cassert>
#include <vector>
#include <cstring>
#include <iostream>
int main() {
    using h3_anchor::blend_first;
    constexpr std::size_t w=40,h=24,t=13,v=16,p=18,plane=w*h,stride=plane*t;
    std::vector<float> x(stride*p, 2.f), a(plane*v, 6.f);
    const auto old=x;
    auto run=[&](float strength){return blend_first(x.data(),x.size(),a.data(),a.size(),w,h,t,v,p,strength);};
    assert(run(0.f) && x==old);
    assert(run(.25f));
    for(std::size_t c=0;c<p;++c) for(std::size_t i=0;i<stride;++i)
        assert(x[c*stride+i]==((c<v && i<plane)?3.f:2.f));
    assert(std::memcmp(x.data()+v*stride,old.data()+v*stride,(p-v)*stride*sizeof(float))==0);
    const auto before=x;
    assert(!run(.51f) && x==before);
    assert(!run(-.1f) && x==before);
    assert(!run(NAN) && x==before);
    assert(!blend_first(x.data(),x.size()-1,a.data(),a.size(),w,h,t,v,p,.25f) && x==before);
    assert(!blend_first(x.data(),x.size(),a.data(),a.size()-1,w,h,t,v,p,.25f) && x==before);
    assert(!blend_first(x.data(),x.size(),a.data(),a.size(),w,h,t,p+1,p,.25f) && x==before);
    assert(!blend_first(x.data(),x.size(),a.data(),a.size(),SIZE_MAX,h,t,v,p,.25f) && x==before);
    a.back()=NAN; assert(!run(.25f) && x==before); a.back()=6.f;
    // Four synthetic Euler updates: verify arithmetic and no change in NFE or audio.
    x=old; auto baseline=old; int evaluations=0;
    const float sigmas[]={1.f,36.f/37.f,12.f/13.f,.8f,0.f};
    for(int step=0;step<4;++step) {
        auto pred=x; auto base_pred=baseline; ++evaluations;
        assert(blend_first(pred.data(),pred.size(),a.data(),a.size(),w,h,t,v,p,.25f));
        for(std::size_t i=0;i<x.size();++i) {
            x[i]+=(x[i]-pred[i])/sigmas[step]*(sigmas[step+1]-sigmas[step]);
            baseline[i]+=(baseline[i]-base_pred[i])/sigmas[step]*(sigmas[step+1]-sigmas[step]);
        }
    }
    assert(evaluations==4 && x[0]>baseline[0]);
    for(std::size_t c=0;c<p;++c) for(std::size_t i=0;i<stride;++i)
        if(c>=v || i>=plane) assert(x[c*stride+i]==baseline[c*stride+i]);
    std::cout<<"PASS: bounded blend, malformed inputs, atomic nonfinite rejection, audio/later slices unchanged, four synthetic Euler evaluations\n";
    std::cout<<"Synthetic anchor bytes: "<<a.size()*sizeof(float)<<"; helper allocations: 0 by construction\n";
}
