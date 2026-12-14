// Host-only integration client for the staged Studio CPU worker.
// Use a private Unix socket in a disposable directory, never a TCP endpoint.
#include "ggml.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-rpc.h"
#include <cstdio>
#include <string>
#include <vector>
#include <algorithm>

// Exercise nonzero offsets, multiple chunks, a short tail, and both dispatch
// paths. Reuse one client array to expose any per-message payload copies.
static bool transfer(ggml_backend_t backend, ggml_tensor * tensor) {
    std::vector<uint8_t> data(ggml_nbytes(tensor));
    const auto value=[](size_t i,int pass) { return uint8_t((i*31+i/257+pass*73)%251); };
    for (int pass=0;pass<2;++pass) {
        const size_t offset=pass?17:0, end=pass?data.size()-13:data.size();
        for (size_t i=offset;i<end;++i) data[i]=value(i,pass);
        if (pass) {
            ggml_backend_tensor_set_async(backend,tensor,data.data()+offset,offset,end-offset);
            ggml_backend_synchronize(backend);
        } else ggml_backend_tensor_set(tensor,data.data(),0,data.size());
        std::fill(data.begin(),data.end(),255);
        if (pass) {
            ggml_backend_tensor_get_async(backend,tensor,data.data()+offset,offset,end-offset);
            ggml_backend_synchronize(backend);
            ggml_backend_tensor_get(tensor,data.data(),0,offset);
            ggml_backend_tensor_get(tensor,data.data()+end,end,data.size()-end);
        } else ggml_backend_tensor_get(tensor,data.data(),0,data.size());
        for (size_t i=0;i<data.size();++i) {
            if (data[i]!=value(i,(i>=offset && i<end)?pass:0)) return false;
        }
    }
    std::puts("32 MiB + 113 bytes round-tripped with full and partial transfers");
    return true;
}

int main(int argc,char** argv) {
    const bool large=argc==3 && std::string(argv[2])=="--transfer";
    const bool budget=argc==3 && std::string(argv[2])=="--budget";
    if ((!large && !budget && argc!=2) || argv[1][0]!='/') return 2;
    const auto endpoint=std::string("unix:")+argv[1];
    // Match the phone: discovery probes finish before backend initialization.
    // The worker accepts one stream only; weak dispatcher ownership would
    // close that stream and the next initialization would fail.
    size_t free_bytes=0,total_bytes=0;
    ggml_backend_rpc_get_device_memory(endpoint.c_str(),0,&free_bytes,&total_bytes);
    ggml_backend_rpc_get_device_memory(endpoint.c_str(),0,&free_bytes,&total_bytes);
    std::puts("Two discovery probes completed before initializing the RPC backend");
    auto backend=ggml_backend_rpc_init(endpoint.c_str(),0);
    if (!backend) return 3;
    if (budget) {
        constexpr size_t MiB=1024*1024;
        auto buft=ggml_backend_get_default_buffer_type(backend);
        auto a=ggml_backend_buft_alloc_buffer(buft,5*MiB);
        if (!a) return 8;
        auto b=ggml_backend_buft_alloc_buffer(buft,4*MiB);
        if (b) { ggml_backend_buffer_free(b); ggml_backend_buffer_free(a); return 9; }
        b=ggml_backend_buft_alloc_buffer(buft,2*MiB);
        if (!b) { ggml_backend_buffer_free(a); return 10; }
        ggml_backend_buffer_free(a);
        a=ggml_backend_buft_alloc_buffer(buft,5*MiB);
        if (!a) { ggml_backend_buffer_free(b); return 11; }
        ggml_backend_buffer_free(a);
        ggml_backend_buffer_free(b);
        ggml_backend_synchronize(backend);
        std::puts("Cumulative ceiling refused oversize allocation, then admitted new buffers after free");
    }
    auto ctx=ggml_init({1024*1024,nullptr,true});
    auto a=ggml_new_tensor_1d(ctx,GGML_TYPE_F32,4);
    auto b=ggml_new_tensor_1d(ctx,GGML_TYPE_F32,4);
    auto out=ggml_add(ctx,a,b);
    auto graph=ggml_new_graph_custom(ctx,32,false);
    ggml_build_forward_expand(graph,out);
    auto weights=large ? ggml_new_tensor_1d(ctx,GGML_TYPE_I8,32*1024*1024+113) : nullptr;
    if(weights)ggml_set_name(weights,"studio.weight");
    auto buffer=ggml_backend_alloc_ctx_tensors(ctx,backend);
    if (!buffer) return 4;
    if (weights && !transfer(backend,weights)) return 7;
    for (int i=0;i<2;++i) {
        const float x[]={1,2,3,4}, y[]={float(i),-1,0,2};
        ggml_backend_tensor_set(a,x,0,sizeof(x));
        ggml_backend_tensor_set(b,y,0,sizeof(y));
        if (ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS) return 5;
        float result[4]={};
        ggml_backend_tensor_get(out,result,0,sizeof(result));
        for (int j=0;j<4;++j) if (result[j]!=x[j]+y[j]) return 6;
    }
    ggml_backend_buffer_free(buffer);
    ggml_free(ctx);
    ggml_backend_free(backend);
    std::puts("Two RPC graphs returned the expected changed tensor values");
}
