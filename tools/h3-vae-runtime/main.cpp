// Experimental local-only command line decoder. No networking or remote paths.
#include "stable-diffusion.h"
#include <cstdio>
#include <cstdlib>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <chrono>
#ifdef STUDIO_H3_HAS_VULKAN
#include "ggml.h"
#include "ggml-backend.h"
#include "ggml-alloc.h"
#include "ggml-vulkan.h"
#include <cmath>
#endif

static int probe_vulkan() {
#ifdef STUDIO_H3_HAS_VULKAN
    if (ggml_backend_vk_get_device_count() < 1) return 10;
    auto backend = ggml_backend_vk_init(0);
    if (!backend) return 11;
    ggml_init_params ip{};
    ip.mem_size = 4 * ggml_tensor_overhead() + ggml_graph_overhead() + 4096;
    ip.no_alloc = true;
    auto ctx = ggml_init(ip);
    if (!ctx) { ggml_backend_free(backend); return 12; }
    auto a = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 32);
    auto b = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 32);
    auto c = ggml_add(ctx, a, b);
    auto graph = ggml_new_graph(ctx);
    ggml_build_forward_expand(graph, c);
    auto buffer = ggml_backend_alloc_ctx_tensors(ctx, backend);
    bool ok = false;
    if (buffer) {
        float av[32], bv[32], cv[32] = {};
        for (int i=0;i<32;++i) { av[i]=float(i); bv[i]=float(2*i); }
        ggml_backend_tensor_set(a,av,0,sizeof(av));
        ggml_backend_tensor_set(b,bv,0,sizeof(bv));
        ok = ggml_backend_graph_compute(backend,graph)==GGML_STATUS_SUCCESS;
        if (ok) {
            ggml_backend_tensor_get(c,cv,0,sizeof(cv));
            for(int i=0;i<32;++i) if(!std::isfinite(cv[i]) || std::abs(cv[i]-3.f*i)>1e-4f) ok=false;
        }
        ggml_backend_buffer_free(buffer);
    }
    ggml_free(ctx);
    ggml_backend_free(backend);
    if(ok) std::puts("STUDIO_VULKAN_SMOKE_OK");
    return ok?0:13;
#else
    return 14;
#endif
}

static bool read_shape(const char* path, int64_t (&m)[4]) {
    std::unique_ptr<FILE, decltype(&std::fclose)> f(std::fopen(path,"rb"), &std::fclose);
    char magic[8];
    if (!f || std::fread(magic,1,8,f.get())!=8 || std::memcmp(magic,"H3VLAT01",8) ||
        std::fread(m,sizeof(int64_t),4,f.get())!=4 ||
        m[0]<32 || m[0]>2048 || m[1]<32 || m[1]>2048 ||
        m[0]%16 || m[1]%16 || m[2]<22 || m[2]>243 ||
        (m[2]-5)%17 || m[3]!=24) return false;
    const int64_t expected[5]={m[0]/16,m[1]/16,5*((m[2]-5)/17)+2,24,1};
    int64_t dims[5]={};
    if (std::fread(dims,sizeof(int64_t),5,f.get())!=5 ||
        std::memcmp(dims,expected,sizeof(dims))) return false;
    const int64_t bytes=80+4*expected[0]*expected[1]*expected[2]*24;
    if (bytes>128LL*1024*1024 || 20+3*m[0]*m[1]*m[2]>512LL*1024*1024)
        return false;
    return std::fseek(f.get(),0,SEEK_END)==0 && std::ftell(f.get())==bytes;
}

int main(int argc,char** argv) {
    if (argc==2 && std::string(argv[1])=="--probe-vulkan") return probe_vulkan();
    if (argc==2 && std::string(argv[1])=="--version") {
        std::puts("studio-h3-vae-only-v1");
        return 0;
    }
    if (argc!=7) {
        std::fprintf(stderr,"Usage: h3_vae_decode VAE_FILE LATENT_FILE OUTPUT_NMV CPU|Vulkan0 THREADS MAX_VRAM_GIB\n");
        return 2;
    }
    int64_t m[4]={};
    if (!read_shape(argv[2],m)) return 3;
    char* end=nullptr;
    const long threads=std::strtol(argv[5],&end,10);
    if (!end || *end || threads<1 || threads>16) return 2;
    const double max_vram=std::strtod(argv[6],&end);
    if (!end || *end || !(max_vram>=0.25 && max_vram<=8.0)) return 2;
    auto start=std::chrono::steady_clock::now();
    std::unique_ptr<studio_h3_vae_ctx_t,decltype(&studio_h3_vae_free)> ctx(
        studio_h3_vae_new(argv[1],argv[4],int(threads),argv[6]), &studio_h3_vae_free);
    if (!ctx) return 4;
    sd_vid_gen_params_t p;
    sd_vid_gen_params_init(&p);
    p.width=int(m[0]); p.height=int(m[1]); p.video_frames=int(m[2]); p.fps=int(m[3]);
    sd_image_t* frames=nullptr;
    int count=0;
    if (!studio_h3_vae_decode(ctx.get(),&p,argv[2],&frames,&count)) return 5;
    bool ok=frames && count==p.video_frames;
    FILE* out=ok?std::fopen(argv[3],"wbx"):nullptr;
    ok=out!=nullptr;
    if (ok) {
        int32_t header[4]={p.width,p.height,count,p.fps};
        ok=std::fwrite("NMV1",1,4,out)==4 && std::fwrite(header,sizeof(int32_t),4,out)==4;
        const size_t bytes=size_t(p.width)*p.height*3;
        for (int i=0; ok && i<count; ++i) {
            const auto& frame=frames[i];
            ok=frame.data && frame.width==uint32_t(p.width) && frame.height==uint32_t(p.height) &&
                frame.channel==3 && std::fwrite(frame.data,1,bytes,out)==bytes;
        }
        if (std::fclose(out)!=0) ok=false;
        if (!ok) std::remove(argv[3]);
    }
    free_sd_images(frames,count);
    if (!ok) return 6;
    const auto elapsed=std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now()-start).count();
    std::fprintf(stderr,"H3 VAE-only decoded %d frames in %lld ms (including initialization)\n",
        count,static_cast<long long>(elapsed));
    return 0;
}
