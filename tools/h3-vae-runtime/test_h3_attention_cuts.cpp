// Host-only actual H3 transformer math and cut-plan comparison, using tiny
// deterministic F32 weights. This is not a full-model memory benchmark.
#include "model/common/ggml_block.hpp"
#include "model/diffusion/minimax_h3.hpp"
#include "ggml-alloc.h"
#include "ggml-cpu.h"
#include <cmath>
#include <cstdio>
#include <stdexcept>
#include <vector>

static void require(bool value,const char* message) {
    if(!value) throw std::runtime_error(message);
}
struct Result { std::vector<float> data; size_t cuts; size_t largest; };

static Result run(bool fine) {
    auto ctx=ggml_init({64*1024*1024,nullptr,true});
    auto backend=ggml_backend_cpu_init();
    require(ctx && backend,"CPU setup");
    MiniMaxH3::Config config;
    config.hidden_size=128;
    config.num_attention_heads=1;
    config.attention_head_dim=128;
    config.ffn_hidden_size=256;
    config.time_embed_dim=32;
    MiniMaxH3::TransformerBlock block(config);
    block.init(ctx);
    std::map<std::string,ggml_tensor*> params;
    block.get_param_tensors(params,"block");
    std::unordered_set<const ggml_tensor*> param_set;
    for (const auto& [name,p]:params) {
        param_set.insert(p);
        require(p->type==GGML_TYPE_F32,"test parameter precision");
        (void)name;
    }
    auto x=ggml_new_tensor_2d(ctx,GGML_TYPE_F32,128,4);
    auto t=ggml_new_tensor_2d(ctx,GGML_TYPE_F32,32,1);
    GGMLRunnerContext runner;
    runner.backend=backend; runner.ggml_ctx=ctx;
    const std::vector<MiniMaxH3::TokenModulationSpan> spans{{0,2,0},{2,4,1}};
    auto out=block.forward(&runner,x,t,spans,nullptr,fine?"block.attention":"");
    auto result=ggml_add(ctx,out,x);
    ggml_set_name(result,"ggml_runner_final_result_tensor");
    sd::ggml_graph_cut::mark_graph_cut(out,"block","hidden_states");
    auto graph=ggml_new_graph_custom(ctx,8192,false);
    ggml_build_forward_expand(graph,result);
    auto plan=sd::ggml_graph_cut::build_plan(backend,graph,param_set,"H3 tiny block");
    require(plan.valid && plan.has_cuts,"invalid graph plan");
    require(plan.segments.size()==(fine?3:2),"unexpected number of graph cuts");
    size_t largest=0;
    for(const auto& cut:plan.segments)largest=std::max(largest,cut.compute_buffer_size);
    require(largest>0,"workspace measurement must precede allocation");
    // Allocate all test tensors for numerical comparison only. The above
    // estimates are planner measurements, not process or device peak RAM.
    auto buffer=ggml_backend_alloc_ctx_tensors(ctx,backend);
    require(buffer!=nullptr,"CPU test tensor allocation");
    for(const auto& [name,p]:params)
        for(int i=0;i<ggml_nelements(p);++i)
            ggml_set_f32_1d(p,i,name.find("norm")!=std::string::npos
                ? 0.9f+0.01f*(i%7) : 0.002f*((i%17)-8));
    for(int i=0;i<ggml_nelements(x);++i)ggml_set_f32_1d(x,i,0.02f*((i%29)-14));
    for(int i=0;i<ggml_nelements(t);++i)ggml_set_f32_1d(t,i,0.03f*((i%13)-6));
    for(const auto& cut:plan.segments) {
        if(fine) {
            ggml_context* segment_ctx=nullptr;
            auto segment=sd::ggml_graph_cut::build_segment_graph(graph,cut,&segment_ctx);
            require(ggml_backend_graph_compute(backend,segment)==GGML_STATUS_SUCCESS,"cut compute");
            ggml_free(segment_ctx);
        }
    }
    if(!fine)require(ggml_backend_graph_compute(backend,graph)==GGML_STATUS_SUCCESS,"full compute");
    Result r{{},plan.segments.size(),largest};
    for(int i=0;i<ggml_nelements(result);++i)r.data.push_back(ggml_get_f32_1d(result,i));
    ggml_backend_buffer_free(buffer);
    ggml_free(ctx);
    ggml_backend_free(backend);
    return r;
}
int main() {
    try {
        const auto full=run(false),fine=run(true);
        require(full.data.size()==fine.data.size(),"output shape");
        for(size_t i=0;i<full.data.size();++i)
            require(std::isfinite(full.data[i]) && std::isfinite(fine.data[i]) &&
                    std::abs(full.data[i]-fine.data[i])<=1e-5f,"cut numerical mismatch");
        std::printf("H3 tiny-block output matches; graph cuts %zu -> %zu; estimated largest workspace %zu -> %zu bytes\n",
                    full.cuts,fine.cuts,full.largest,fine.largest);
        return 0;
    } catch(const std::exception& e) {
        std::fprintf(stderr,"%s\n",e.what());
        return 1;
    }
}
