// App-private worker; never listens on a network address.
#include "ggml-backend.h"
#include "ggml-rpc.h"
#include "ggml-alloc.h"
#include <cmath>
#include <chrono>
#include <vector>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

// A local, bounded sanity check for the candidate backend. No session,
// model weights, peer commands, or network listener are needed. Passing
// this probe does not establish compatibility with the full H3 graph.
static int probe(const char* name) {
    auto device=ggml_backend_dev_by_name(name);
    if (!device) { std::fprintf(stderr,"Probe device unavailable: %s\n",name); return 3; }
    auto backend=ggml_backend_dev_init(device,nullptr);
    if (!backend) return 4;
    auto ctx=ggml_init({1024*1024,nullptr,true});
    if (!ctx) { ggml_backend_free(backend); return 4; }
    constexpr int k=128,m=64,n=32;
    auto weights=ggml_new_tensor_2d(ctx,GGML_TYPE_F16,k,m);
    auto input=ggml_new_tensor_2d(ctx,GGML_TYPE_F32,k,n);
    auto output=ggml_mul_mat(ctx,weights,input);
    auto graph=ggml_new_graph_custom(ctx,32,false);
    ggml_build_forward_expand(graph,output);
    auto buffer=ggml_backend_supports_op(backend,output) ? ggml_backend_alloc_ctx_tensors(ctx,backend) : nullptr;
    int status=5;
    if (buffer && ggml_backend_buffer_get_size(buffer)<=8*1024*1024) {
        std::vector<ggml_fp16_t> w(k*m);
        std::vector<float> x(k*n), y(m*n);
        for(int i=0;i<k*m;i++)w[i]=ggml_fp32_to_fp16(float((i%17)-8)/16.0f);
        ggml_backend_tensor_set(weights,w.data(),0,w.size()*sizeof(w[0]));
        // Reuse the graph and tensor buffers with changed inputs. A single
        // successful dispatch cannot detect stale outputs on a warm backend.
        constexpr int passes=3;
        long long timings[passes]{};
        float max_error=0;
        bool valid=true;
        for(int pass=0;pass<passes && valid;pass++) {
            for(int i=0;i<k*n;i++)x[i]=float(((i+pass*5)%13)-6)/16.0f;
            ggml_backend_tensor_set(input,x.data(),0,x.size()*sizeof(x[0]));
            const auto start=std::chrono::steady_clock::now();
            if(ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS) {
                valid=false;
                break;
            }
            ggml_backend_synchronize(backend);
            timings[pass]=std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now()-start).count();
            ggml_backend_tensor_get(output,y.data(),0,y.size()*sizeof(y[0]));
            for(int j=0;j<n;j++)for(int i=0;i<m;i++) {
                float expected=0;
                for(int t=0;t<k;t++)expected+=ggml_fp16_to_fp32(w[i*k+t])*x[j*k+t];
                const float actual=y[j*m+i];
                if(!std::isfinite(actual))valid=false;
                max_error=std::fmax(max_error,std::fabs(actual-expected));
            }
            if(max_error>0.01f)valid=false;
        }
        if(valid) {
            std::printf("PROBE_OK device=%s graph_us=%lld tensor_bytes=%zu max_error=%.6f passes=%d warm1_us=%lld warm2_us=%lld\n",
                name,timings[0],ggml_backend_buffer_get_size(buffer),max_error,passes,timings[1],timings[2]);
            status=0;
        } else std::fprintf(stderr,"Probe repeated graph failed or matrix mismatch: %.6f\n",max_error);
    }
    if(buffer)ggml_backend_buffer_free(buffer);
    ggml_free(ctx);
    ggml_backend_free(backend);
    return status;
}

int main(int argc,char** argv) {
    if(argc==3 && std::strcmp(argv[1],"--probe")==0) {
        // Only locally selected CPU/Vulkan0 are admitted in this experiment.
        if(std::strcmp(argv[2],"CPU") && std::strcmp(argv[2],"Vulkan0"))return 2;
        return probe(argv[2]);
    }
    if (argc!=3) {
        std::fprintf(stderr,"usage: studio_h3_rpc /private/session/socket CPU-or-device-name\n");
        return 2;
    }
    const std::string path=argv[1];
    const auto slash=path.rfind('/');
    if (path.empty() || path[0]!='/' || slash==std::string::npos || slash==0 ||
        path.size()>=100 || path.substr(slash+1)!="rpc.sock") return 2;
    const auto parent=path.substr(0,slash);
    struct stat st{};
    if (lstat(parent.c_str(),&st)!=0 || !S_ISDIR(st.st_mode) ||
        st.st_uid!=getuid() || (st.st_mode & 0077)!=0 ||
        lstat(path.c_str(),&st)==0) {
        std::fprintf(stderr,"RPC worker needs a fresh owner-only session directory\n");
        return 2;
    }
    auto device=ggml_backend_dev_by_name(argv[2]);
    if (!device) {
        std::fprintf(stderr,"Requested GGML device not available\n");
        return 3;
    }
    // No disk weight cache in this initial worker. The app owns the lifetime
    // of this subprocess and its private directory.
    umask(0077);
    const std::string endpoint="unix:"+path;
    ggml_backend_rpc_start_server(endpoint.c_str(),nullptr,4,1,&device);
    unlink(path.c_str());
    return 0;
}
