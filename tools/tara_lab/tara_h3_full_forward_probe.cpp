// Full native H3 transformer forward regression using synthetic weights.
// This is intentionally not a trained-model or real-video inference test.
#include "model/common/ggml_block.hpp"
#include "model/diffusion/minimax_h3.hpp"
#include "ggml-alloc.h"
#include "ggml-cpu.h"
#include <random>
#include <stdexcept>
#include <iostream>
using namespace MiniMaxH3;
struct Result { std::vector<float> video,audio; };
enum class Change { None, PictureOne, PictureTwo, SwapPictures, Guide, DisableTemporal };
static Result forward(bool compact, Change change = Change::None, bool native_mask = false) {
    Config cfg;
    cfg.hidden_size=128;cfg.num_layers=2;cfg.token_refiner_num_layers=1;
    cfg.num_attention_heads=1;cfg.attention_head_dim=128;cfg.ffn_hidden_size=256;
    cfg.video_latent_channels=4;cfg.audio_latent_channels=4;cfg.text_dim=64;
    cfg.timestep_input_dim=16;cfg.time_embed_hidden_size=128;cfg.time_embed_dim=64;
    cfg.rope_inv_freq_len=16;
    constexpr int F=6,T=4;
    auto backend=ggml_backend_cpu_init();
    if(!backend)throw std::runtime_error("CPU backend unavailable");
    auto c=ggml_init({32*1024*1024,nullptr,true});
    if(!c)throw std::runtime_error("context failed");
    MiniMaxH3Transformer3DModel model(cfg);
    model.init(c,{},"fixture");
    std::map<std::string,ggml_tensor*> params;
    model.get_param_tensors(params,"fixture");
    std::vector<sd::Tensor<float>> refs;
    refs.emplace_back(std::vector<int64_t>{2,2,1,4,1});
    refs.emplace_back(std::vector<int64_t>{2,2,F,4,1});
    refs.emplace_back(std::vector<int64_t>{2,2,1,4,1});
    std::vector<MiniMaxH3ReferenceBlock> blocks{
        {MiniMaxH3ReferenceKind::IMAGE,0,-1},
        {MiniMaxH3ReferenceKind::VIDEO,1,-1},
        {MiniMaxH3ReferenceKind::IMAGE,2,-1}};
    auto layout=build_layout(8,F,4,4,T,refs,{},{},blocks,{},.5f,.5f);
    auto aligned = layout;
    auto dense = tara_prepare(aligned, blocks, refs, F, true);
    if (change != Change::DisableTemporal) layout = aligned;
    auto factors=tara_factor(layout,1,F,cfg.attention_head_dim);
    std::vector<std::pair<ggml_tensor*,std::vector<float>>> inputs;
    std::mt19937 rng(77);
    std::normal_distribution<float> random(0.f,.12f);
    auto add=[&](ggml_tensor* t,const std::vector<float>& values=std::vector<float>{}){
        std::vector<float> v=values;
        if(v.empty()){v.resize(ggml_nelements(t));for(auto& x:v)x=random(rng);}
        if(v.size()!=size_t(ggml_nelements(t)))throw std::runtime_error("fixture shape mismatch");
        inputs.emplace_back(t,std::move(v));return t;
    };
    for(auto& [name,t]:params) {
        if(t->type!=GGML_TYPE_F32)throw std::runtime_error("unexpected synthetic weight type");
        std::vector<float> data(ggml_nelements(t));
        for(size_t i=0;i<data.size();++i){
            if(name.find("rope.inv_freq")!=std::string::npos)data[i]=std::pow(10000.f,-float(i)/16.f);
            else if(name.find("norm")!=std::string::npos && name.find("weight")!=std::string::npos)data[i]=1.f;
            else data[i]=random(rng)*.35f;
        }
        add(t,data);
    }
    auto video=add(ggml_new_tensor_4d(c,GGML_TYPE_F32,4,4,F,4));
    auto audio=add(ggml_new_tensor_4d(c,GGML_TYPE_F32,T,2,4,1));
    auto text=add(ggml_new_tensor_2d(c,GGML_TYPE_F32,64,8));
    auto positions=add(ggml_new_tensor_2d(c,GGML_TYPE_F32,3,factors.tokens),layout.positions);
    auto timestep=add(ggml_new_tensor_2d(c,GGML_TYPE_F32,cfg.timestep_input_dim,layout.timesteps.size()));
    std::vector<ggml_tensor*> condition;
    for(const auto& ref:refs)condition.push_back(add(ggml_new_tensor_4d(c,GGML_TYPE_F32,ref.shape()[0],ref.shape()[1],ref.shape()[2],4)));
    // All fixture inputs use the same RNG stream. Only the selected
    // independent reference or the temporal attention policy changes.
    if (change == Change::SwapPictures) {
        std::swap(condition[0], condition[2]);
    } else if (change != Change::None && change != Change::DisableTemporal) {
        const auto index = change == Change::PictureOne ? 0 : change == Change::PictureTwo ? 2 : 1;
        for (auto& [tensor, values] : inputs) {
            if (tensor == condition[index]) {
                for (auto& value : values) value = -2.0f * value;
            }
        }
    }
    TaraAttentionInputs tara;
    if (native_mask) {
        tara.native_mask = ggml_new_tensor_2d(c, GGML_TYPE_F16, factors.tokens, factors.tokens);
        ggml_set_input(tara.native_mask);
        // Written after allocation below, alongside the F32 input tensors.
    }
    if(compact){
        tara.query=add(ggml_new_tensor_2d(c,GGML_TYPE_F32,factors.rank,factors.tokens),factors.query);
        tara.key=add(ggml_new_tensor_2d(c,GGML_TYPE_F32,factors.rank,factors.tokens),factors.key);
    } else tara.dense=add(ggml_new_tensor_2d(c,GGML_TYPE_F32,factors.tokens,factors.tokens),dense);
    GGMLRunnerContext ctx;ctx.backend=backend;ctx.ggml_ctx=c;ctx.flash_attn_enabled=true;
    auto out=model.forward(&ctx,video,audio,text,condition,{},positions,timestep,nullptr,nullptr,nullptr,
        layout.segments,layout.sequence_segments,layout.video_segment,layout.audio_segment,
        change == Change::DisableTemporal ? nullptr : &tara);
    auto graph=ggml_new_graph_custom(c,32768,false);
    ggml_build_forward_expand(graph,out.first);ggml_build_forward_expand(graph,out.second);
    auto buf=ggml_backend_alloc_ctx_tensors(c,backend);
    if(!buf)throw std::runtime_error("synthetic graph allocation failed");
    if (native_mask) {
        int masked_blocks = 0;
        for (int i = 0; i < ggml_graph_n_nodes(graph); ++i) {
            auto node = ggml_graph_node(graph, i);
            if (node->op == GGML_OP_FLASH_ATTN_EXT && node->src[3] == tara.native_mask && node->src[0]->ne[0] == 128)
                ++masked_blocks;
        }
        if (masked_blocks != cfg.num_layers)
            throw std::runtime_error("native mask path was not selected");
        const auto values = tara_attention_mask(factors, cfg.attention_head_dim);
        ggml_backend_tensor_set(tara.native_mask, values.data(), 0, values.size() * sizeof(ggml_fp16_t));
    }
    for(auto& [t,v]:inputs)ggml_backend_tensor_set(t,v.data(),0,v.size()*sizeof(float));
    if(ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS)throw std::runtime_error("synthetic forward failed");
    if(out.first->type!=GGML_TYPE_F32||out.second->type!=GGML_TYPE_F32||
       ggml_nelements(out.first)!=4*4*F*4||ggml_nelements(out.second)!=T*2*4)
        throw std::runtime_error("wrong audio/video output dimensions");
    Result result;result.video.resize(ggml_nelements(out.first));result.audio.resize(ggml_nelements(out.second));
    ggml_backend_tensor_get(out.first,result.video.data(),0,result.video.size()*sizeof(float));
    ggml_backend_tensor_get(out.second,result.audio.data(),0,result.audio.size()*sizeof(float));
    ggml_backend_buffer_free(buf);ggml_free(c);ggml_backend_free(backend);return result;
}
static float parity(const std::vector<float>& a,const std::vector<float>& b) {
    if(a.size()!=b.size())throw std::runtime_error("shape mismatch");
    float err=0.f;for(size_t i=0;i<a.size();++i){
        if(!std::isfinite(a[i])||!std::isfinite(b[i]))throw std::runtime_error("nonfinite output");
        err=std::max(err,std::abs(a[i]-b[i]));
    }return err;
}
int main(){
    auto a=forward(false),b=forward(true);
    float ve=parity(a.video,b.video),ae=parity(a.audio,b.audio);
    std::cout<<"Synthetic full H3 forward: 2 transformer blocks, 1 text refiner, 2 identity images, 1 motion guide. Video error "<<ve<<", audio error "<<ae<<std::endl;
    if (ve >= .003f || ae >= .003f) return 1;
    const auto native = forward(true, Change::None, true);
    const float native_ve = parity(a.video, native.video), native_ae = parity(a.audio, native.audio);
    std::cout << "Native 128-wide mask vs dense oracle: video error " << native_ve
              << ", audio error " << native_ae << std::endl;
    if (native_ve >= .003f || native_ae >= .003f) return 1;
    for (auto [label, change] : {
             std::pair{"Picture 1 only", Change::PictureOne},
             std::pair{"Picture 2 only", Change::PictureTwo},
             std::pair{"picture order", Change::SwapPictures},
             std::pair{"guide only", Change::Guide},
             std::pair{"temporal motion attention disabled", Change::DisableTemporal},
         }) {
        const auto changed = forward(true, change);
        const auto delta = parity(b.video, changed.video);
        std::cout << "Synthetic video output delta for " << label << ": " << delta << std::endl;
        if (delta <= 1e-5f) return 1;
    }
    return 0;
}
