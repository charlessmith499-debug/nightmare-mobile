#pragma once
// Exact NMV1 reader. Validates the full file length before any frame callback.
// Native ARM64 and the host tests are little endian. No whole-clip allocation.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <vector>
#include <utility>

namespace studio_nmv {
struct FileCloser { void operator()(FILE* f) const noexcept { if(f) std::fclose(f); } };
class Reader {
    std::unique_ptr<FILE, FileCloser> file_;
    size_t stride_=0;
    int frames_=0, next_=0;
public:
    bool open(const char* path,int width,int height,int frames,int fps) {
        file_.reset(); stride_=0; frames_=0; next_=0;
        if(!path || width<32 || height<32 || width>2048 || height>2048 ||
           frames<22 || frames>243 || (frames-5)%17 || fps!=24) return false;
        const int64_t stride=int64_t(width)*height*3;
        const int64_t bytes=20+stride*frames;
        if(bytes>512LL*1024*1024) return false;
        std::unique_ptr<FILE,FileCloser> f(std::fopen(path,"rb"));
        char magic[4];
        int32_t meta[4]={};
        if(!f || std::fread(magic,1,4,f.get())!=4 || std::memcmp(magic,"NMV1",4) ||
           std::fread(meta,sizeof(int32_t),4,f.get())!=4 ||
           meta[0]!=width || meta[1]!=height || meta[2]!=frames || meta[3]!=fps ||
           std::fseek(f.get(),0,SEEK_END)!=0 || std::ftell(f.get())!=bytes ||
           std::fseek(f.get(),20,SEEK_SET)!=0) return false;
        file_=std::move(f); stride_=size_t(stride); frames_=frames;
        return true;
    }
    size_t stride() const { return stride_; }
    bool read(std::vector<uint8_t>& frame) {
        if(!file_ || next_>=frames_) return false;
        frame.resize(stride_);
        if(std::fread(frame.data(),1,stride_,file_.get())!=stride_)return false;
        ++next_;
        return true;
    }
};
}
