// Experimental CPU-only process boundary. All paths are locally selected.
// No shell, network, or remote-supplied executable arguments.
#include "stable-diffusion.h"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <stdexcept>
#include <vector>

static std::string read_text() {
    unsigned char b[4];
    if (std::fread(b,1,4,stdin)!=4) throw std::runtime_error("prompt header");
    uint32_t n=(uint32_t(b[0])<<24)|(uint32_t(b[1])<<16)|(uint32_t(b[2])<<8)|b[3];
    if(n>16384) throw std::runtime_error("prompt length");
    std::string s(n,'\0');
    if(n && std::fread(s.data(),1,n,stdin)!=n) throw std::runtime_error("prompt bytes");
    if(s.find('\0')!=std::string::npos) throw std::runtime_error("prompt NUL");
    return s;
}
int main(int argc,char** argv) {
    if(argc==2 && std::strcmp(argv[1],"--version")==0) {
        std::puts("duo-wan-stage-cpu-v1"); return 0;
    }
    if(argc==2 && std::strcmp(argv[1],"--devices")==0) {
        const size_t size=sd_list_devices(nullptr,0);
        if(size==0 || size>65536) return 8;
        std::vector<char> names(size+1,0);
        if(sd_list_devices(names.data(),names.size())>names.size()) return 8;
        std::fputs(names.data(),stdout);
        return 0;
    }
    if(argc!=13) return 2;
    try {
        bool sample=std::strcmp(argv[1],"sample")==0;
        if(!sample && std::strcmp(argv[1],"decode")!=0) return 2;
        int w=std::stoi(argv[7]),h=std::stoi(argv[8]),f=std::stoi(argv[9]),fps=std::stoi(argv[10]);
        int64_t seed=std::stoll(argv[11]);
        if(w<256||w>1024||h<256||h>1024||w%32||h%32||f<5||f>121||
            (f-1)%4||fps<1||fps>30||seed<=0) return 2;
        const uint64_t frame_bytes=uint64_t(w)*h*3;
        if(frame_bytes*f>384ULL*1024*1024) return 2;
        std::string prompt,negative;
        if(sample) {
            prompt=read_text(); negative=read_text();
            if(prompt.empty() || std::fgetc(stdin)!=EOF) return 2;
        }
        sd_ctx_params_t config;
        sd_ctx_params_init(&config);
        config.diffusion_model_path=argv[2];
        config.t5xxl_path=argv[3];
        config.vae_path=argv[4];
        config.enable_mmap=true;
        config.n_threads=4;
        const bool gpu=std::strcmp(argv[12],"vulkan")==0;
        if(!gpu && std::strcmp(argv[12],"cpu")!=0) return 2;
        if(gpu) {
            const size_t size=sd_list_devices(nullptr,0);
            if(size==0 || size>65536) return 8;
            std::vector<char> names(size+1,0);
            if(sd_list_devices(names.data(),names.size())>names.size()) return 8;
            const std::string devices(names.data());
            if(devices.find("Vulkan0\t")==std::string::npos) return 8;
        }
        const char* placement=gpu?(sample?"all=CPU,diffusion=Vulkan0":"all=CPU,vae=Vulkan0"):"CPU";
        config.backend=placement;
        config.params_backend=placement;
        std::unique_ptr<sd_ctx_t,decltype(&free_sd_ctx)> ctx(new_sd_ctx(&config),&free_sd_ctx);
        if(!ctx) return 3;
        sd_vid_gen_params_t gen;
        sd_vid_gen_params_init(&gen);
        gen.width=w;gen.height=h;gen.video_frames=f;gen.fps=fps;gen.seed=seed;
        gen.prompt=prompt.c_str();gen.negative_prompt=negative.c_str();
        float sigmas[]={1.0f,.9375f,.8333f,.625f,0.0f};
        gen.sample_params.sample_method=LCM_SAMPLE_METHOD;
        gen.sample_params.sample_steps=4;
        gen.sample_params.guidance.txt_cfg=1.0f;
        gen.sample_params.custom_sigmas=sigmas;
        gen.sample_params.custom_sigmas_count=5;
        if(sample) return duo_wan_sample_file(ctx.get(),&gen,argv[6])?0:4;
        sd_image_t* frames=nullptr;int count=0;
        if(!duo_wan_decode_file(ctx.get(),&gen,argv[5],&frames,&count)) return 5;
        bool ok=count==f;
        FILE* out=ok?std::fopen(argv[6],"wbx"):nullptr;
        ok=out!=nullptr;
        for(int i=0;ok && i<count;i++) {
            const auto& frame=frames[i];
            ok=frame.data && frame.width==uint32_t(w) && frame.height==uint32_t(h) && frame.channel==3 &&
                std::fwrite(frame.data,1,static_cast<size_t>(frame_bytes),out)==frame_bytes;
        }
        if(out && std::fclose(out)!=0) ok=false;
        free_sd_images(frames,count);
        if(!ok && out) std::remove(argv[6]);
        return ok?0:6;
    } catch(const std::exception& e) { std::fprintf(stderr,"Wan stage failed: %s\n",e.what());return 7; }
}
