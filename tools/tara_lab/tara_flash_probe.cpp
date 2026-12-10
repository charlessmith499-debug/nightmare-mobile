// Standalone test using the actual GGML flash attention operation.
#include "ggml.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "ggml-backend-reg.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>
static constexpr int D=128,F=6,L=32,H=2,E=192;
static float penalty(int q,int k) {
    // q 12..29 = six target frames, k 2..13 = six guide frames.
    if(q<12||q>=30||k<2||k>=14)return 0.f;
    float dt=std::abs(float((q-12)/3-(k-2)/2))*0.16666667f;
    float z=std::max(0.f,dt-.20f)/.25f;
    return -std::min(6.f,2.f*z*z);
}
static std::vector<float> run(ggml_backend_t backend,const std::vector<float>& q,
 const std::vector<float>& k,const std::vector<float>& v) {
    ggml_context* c=ggml_init({4*1024*1024,nullptr,true});
    auto Q=ggml_new_tensor_4d(c,GGML_TYPE_F32,E,L,H,1);
    auto K=ggml_new_tensor_4d(c,GGML_TYPE_F16,E,L,H,1);
    auto V=ggml_new_tensor_4d(c,GGML_TYPE_F16,D,L,H,1);
    auto O=ggml_flash_attn_ext(c,Q,K,V,nullptr,1.f/std::sqrt(float(D)),0.f,0.f);
    ggml_flash_attn_ext_set_prec(O,GGML_PREC_F32);
    if(!ggml_backend_supports_op(backend,O))throw std::runtime_error("Selected backend rejects augmented flash attention");
    auto buf=ggml_backend_alloc_ctx_tensors(c,backend);
    if(!buf)throw std::runtime_error("alloc failed");
    std::vector<ggml_fp16_t> kh(k.size()),vh(v.size());
    for(size_t i=0;i<k.size();++i)kh[i]=ggml_fp32_to_fp16(k[i]);
    for(size_t i=0;i<v.size();++i)vh[i]=ggml_fp32_to_fp16(v[i]);
    ggml_backend_tensor_set(Q,q.data(),0,q.size()*sizeof(float));
    ggml_backend_tensor_set(K,kh.data(),0,kh.size()*sizeof(ggml_fp16_t));
    ggml_backend_tensor_set(V,vh.data(),0,vh.size()*sizeof(ggml_fp16_t));
    auto graph=ggml_new_graph(c);ggml_build_forward_expand(graph,O);
    if(ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS)throw std::runtime_error("graph compute failed");
    // GGML flash attention output is [DV, H, L, B].
    if(O->type!=GGML_TYPE_F32||O->ne[0]!=D||O->ne[1]!=H||O->ne[2]!=L)
        throw std::runtime_error("unexpected output layout");
    std::vector<float> out(D*L*H);ggml_backend_tensor_get(O,out.data(),0,out.size()*sizeof(float));
    ggml_backend_buffer_free(buf);ggml_free(c);return out;
}
int main(int argc,char** argv){
    std::string device=argc>1?argv[1]:"CPU";
    ggml_backend_load_all();
    auto backend=ggml_backend_init_by_name(device.c_str(),nullptr);
    if(!backend)throw std::runtime_error("Requested backend unavailable: "+device);
    std::cout<<"Requested "<<device<<" actual "<<ggml_backend_name(backend)<<std::endl;
    std::mt19937 rng(42);std::normal_distribution<float> normal(0.f,.2f);
    std::vector<float> q(E*L*H),k(q.size()),v(D*L*H);
    for(int h=0;h<H;++h)for(int i=0;i<L;++i){
        for(int d=0;d<D;++d){
            q[(h*L+i)*E+d]=normal(rng);k[(h*L+i)*E+d]=normal(rng);v[(h*L+i)*D+d]=normal(rng);
        }
        if(i>=12&&i<30)q[(h*L+i)*E+D+(i-12)/3]=std::sqrt(float(D));
        for(int f=0;f<F;++f)k[(h*L+i)*E+D+f]=penalty(12+3*f,i);
    }
    auto got=run(backend,q,k,v);
    float max_error=0.f;
    for(int h=0;h<H;++h)for(int i=0;i<L;++i){
        float s[L];float maxs=-1e20f;
        for(int j=0;j<L;++j){
            float dot=0;for(int d=0;d<D;++d)dot+=q[(h*L+i)*E+d]*ggml_fp16_to_fp32(ggml_fp32_to_fp16(k[(h*L+j)*E+d]));
            s[j]=dot/std::sqrt(float(D))+penalty(i,j);maxs=std::max(maxs,s[j]);
        }
        float sum=0;for(float& x:s){x=std::exp(x-maxs);sum+=x;}
        for(int d=0;d<D;++d){
            float expected=0;for(int j=0;j<L;++j)expected+=s[j]/sum*ggml_fp16_to_fp32(ggml_fp32_to_fp16(v[(h*L+j)*D+d]));
            float actual=got[(i*H+h)*D+d];
            if(!std::isfinite(actual))throw std::runtime_error("nonfinite result");
            max_error=std::max(max_error,std::abs(expected-actual));
        }
    }
    std::cout<<"Augmented head "<<D<<" -> "<<E<<"; value head unchanged; max abs error "<<max_error<<std::endl;
    ggml_backend_free(backend);
    return max_error<.003f?0:1;
}
