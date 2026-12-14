// Host-only integration client for the staged Studio CPU worker.
// Use a private Unix socket in a disposable directory, never a TCP endpoint.
#include "ggml.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-rpc.h"
#include <cstdio>
#include <string>

int main(int argc,char** argv) {
    if (argc!=2 || argv[1][0]!='/') return 2;
    const auto endpoint=std::string("unix:")+argv[1];
    auto backend=ggml_backend_rpc_init(endpoint.c_str(),0);
    if (!backend) return 3;
    auto ctx=ggml_init({1024*1024,nullptr,true});
    auto a=ggml_new_tensor_1d(ctx,GGML_TYPE_F32,4);
    auto b=ggml_new_tensor_1d(ctx,GGML_TYPE_F32,4);
    auto out=ggml_add(ctx,a,b);
    auto graph=ggml_new_graph_custom(ctx,32,false);
    ggml_build_forward_expand(graph,out);
    auto buffer=ggml_backend_alloc_ctx_tensors(ctx,backend);
    if (!buffer) return 4;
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
