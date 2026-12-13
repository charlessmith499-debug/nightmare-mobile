#include "studio_nmv_reader.hpp"
#include <cassert>
#include <cstdio>
#include <string>
#include <vector>
#include <unistd.h>
int main() {
    char path[]="/tmp/studio-nmv-XXXXXX";
    const int fd=mkstemp(path);
    assert(fd>=0);
    FILE* f=fdopen(fd,"wb");
    assert(f);
    const int32_t meta[]={32,32,22,24};
    assert(fwrite("NMV1",1,4,f)==4);
    assert(fwrite(meta,sizeof(int32_t),4,f)==4);
    const size_t stride=32*32*3;
    std::vector<uint8_t> frame(stride);
    for(int i=0;i<22;++i) {
        for(size_t j=0;j<stride;++j) frame[j]=uint8_t((i+j)%256);
        assert(fwrite(frame.data(),1,stride,f)==stride);
    }
    assert(fclose(f)==0);
    studio_nmv::Reader r;
    assert(!r.open(path,32,32,22,25));
    assert(!r.open(path,48,32,22,24));
    assert(!r.open(path,32,32,39,24));
    assert(r.open(path,32,32,22,24));
    assert(r.stride()==stride);
    const uint8_t* allocation=nullptr;
    for(int i=0;i<22;++i) {
        assert(r.read(frame));
        if(i==0) allocation=frame.data();
        assert(frame.data()==allocation);
        for(size_t j=0;j<stride;++j) assert(frame[j]==uint8_t((i+j)%256));
    }
    assert(!r.read(frame));
    f=fopen(path,"ab");assert(f);fputc(0,f);assert(fclose(f)==0);
    assert(!r.open(path,32,32,22,24));
    assert(truncate(path,20+22*stride-1)==0);
    assert(!r.open(path,32,32,22,24));
    unlink(path);
    puts("NMV reader: exact frames, reusable buffer, geometry and length rejection passed");
}
