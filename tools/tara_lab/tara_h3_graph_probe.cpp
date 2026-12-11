// Test the actual patched H3 layout and compact graph helper, without model weights.
#include "model/common/ggml_block.hpp"
#include "model/diffusion/minimax_h3.hpp"
#include "ggml-alloc.h"
#include "ggml-cpu.h"
#include <random>
#include <iostream>
#include <stdexcept>
using namespace MiniMaxH3;

static size_t planned_attention_bytes() {
    constexpr int64_t width = 128, heads = 56, tokens = 40000, rank = 64;
    auto* backend = ggml_backend_cpu_init();
    auto* ctx = ggml_init({2 * 1024 * 1024, nullptr, true});
    auto* q = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, width, tokens, heads);
    auto* k = ggml_new_tensor_3d(ctx, GGML_TYPE_F32, width, tokens, heads);
    auto* v = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, width, heads, tokens, 1);
    auto* qf = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, rank, tokens);
    auto* kf = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, rank, tokens);
    for (auto* input : {q, k, v, qf, kf}) {
        ggml_set_input(input);
    }
    auto* result = tara_flash(ctx, backend, q, k, v, qf, kf, nullptr);
    ggml_set_output(result);
    auto* graph = ggml_new_graph(ctx);
    ggml_build_forward_expand(graph, result);
    auto* allocator = ggml_gallocr_new(ggml_backend_cpu_buffer_type());
    size_t bytes = 0;
    ggml_gallocr_reserve_n_size(allocator, graph, nullptr, nullptr, &bytes);
    ggml_gallocr_free(allocator);
    ggml_free(ctx);
    ggml_backend_free(backend);
    return bytes;
}

int main(){
    constexpr int D=128,H=2,F=6;
    std::vector<sd::Tensor<float>> videos;
    videos.emplace_back(std::vector<int64_t>{2,2,1,24,1});
    videos.emplace_back(std::vector<int64_t>{2,2,F,24,1});
    videos.emplace_back(std::vector<int64_t>{2,2,1,24,1});
    std::vector<MiniMaxH3ReferenceBlock> blocks{
        {MiniMaxH3ReferenceKind::IMAGE,0,-1},
        {MiniMaxH3ReferenceKind::VIDEO,1,-1},
        {MiniMaxH3ReferenceKind::IMAGE,2,-1}
    };
    auto l=build_layout(8,F,4,4,4,videos,{},{},blocks,{},.5f,.5f);
    auto original=l;
    auto dense=tara_prepare(l,blocks,videos,F,true);
    auto f=tara_factor(l,1,F,D);
    const int64_t n=f.tokens;
    for(int64_t i=0;i<n;++i)for(int64_t j=0;j<n;++j){
        double x=0;for(int64_t a=0;a<f.rank;++a)x+=f.query[i*f.rank+a]*f.key[j*f.rank+a];
        if(std::abs(x/std::sqrt(float(D))-dense[i*n+j])>1e-5)
            throw std::runtime_error("native factorization differs from dense layout");
    }
    for(const auto& seg:l.sequence_segments)for(int64_t i=seg.start;i<seg.end;++i)
        for(int a=0;a<3;++a)
            if(!(seg.kind==SequenceKind::CONDITION_VIDEO && seg.source_index==1 && a==0) &&
                l.positions[i*3+a]!=original.positions[i*3+a])
                throw std::runtime_error("unrelated reference coordinate modified");
    ggml_backend_t backend=ggml_backend_cpu_init();
    auto c=ggml_init({16*1024*1024,nullptr,true});
    auto q=ggml_new_tensor_3d(c,GGML_TYPE_F32,D,n,H);
    auto k=ggml_new_tensor_3d(c,GGML_TYPE_F32,D,n,H);
    auto v=ggml_new_tensor_4d(c,GGML_TYPE_F32,D,H,n,1);
    auto qf=ggml_new_tensor_2d(c,GGML_TYPE_F32,f.rank,n);
    auto kf=ggml_new_tensor_2d(c,GGML_TYPE_F32,f.rank,n);
    auto out=tara_flash(c,backend,q,k,v,qf,kf,nullptr);
    auto buffer=ggml_backend_alloc_ctx_tensors(c,backend);
    if(!buffer)throw std::runtime_error("failed allocation");
    std::mt19937 rng(43);std::normal_distribution<float> normal(0.f,.2f);
    std::vector<float> Q(D*n*H),K(Q.size()),V(Q.size());
    for(auto* x:{&Q,&K,&V})for(float& a:*x)a=normal(rng);
    ggml_backend_tensor_set(q,Q.data(),0,Q.size()*sizeof(float));
    ggml_backend_tensor_set(k,K.data(),0,K.size()*sizeof(float));
    ggml_backend_tensor_set(v,V.data(),0,V.size()*sizeof(float));
    ggml_backend_tensor_set(qf,f.query.data(),0,f.query.size()*sizeof(float));
    ggml_backend_tensor_set(kf,f.key.data(),0,f.key.size()*sizeof(float));
    auto graph=ggml_new_graph(c);ggml_build_forward_expand(graph,out);
    if(ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS)throw std::runtime_error("compute failed");
    std::vector<float> got(Q.size());
    ggml_backend_tensor_get(out,got.data(),0,got.size()*sizeof(float));
    float maxerr=0;
    for(int h=0;h<H;++h)for(int64_t i=0;i<n;++i){
        std::vector<double> scores(n);double m=-1e30,den=0;
        for(int64_t j=0;j<n;++j){
            double dot=0;
            for(int d=0;d<D;++d)dot+=Q[(h*n+i)*D+d]*K[(h*n+j)*D+d];
            scores[j]=dot/std::sqrt(float(D))+dense[i*n+j];m=std::max(m,scores[j]);
        }
        for(auto& a:scores){a=std::exp(a-m);den+=a;}
        for(int d=0;d<D;++d){
            double expected=0;for(int64_t j=0;j<n;++j)expected+=scores[j]/den*V[(j*H+h)*D+d];
            float actual=got[(i*H+h)*D+d];
            if(!std::isfinite(actual))throw std::runtime_error("nonfinite");
            maxerr=std::max(maxerr,float(std::abs(actual-expected)));
        }
    }
    std::cout<<"Native H3 compact helper parity: tokens "<<n<<" rank "<<f.rank<<" error "<<maxerr<<std::endl;
    std::cout << "CPU attention planner bytes (40000 tokens, 56 heads): "
              << planned_attention_bytes() << std::endl;
    ggml_backend_buffer_free(buffer);ggml_free(c);ggml_backend_free(backend);
    return maxerr<.003f?0:1;
}
