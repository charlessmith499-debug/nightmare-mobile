#include "studio_bounded_copy.hpp"
#include <cassert>
#include <cstdio>

int main() {
    using namespace studio_h3;
    const auto pattern=[](size_t i){return uint8_t((i*31+i/257)%251);};
    for(size_t size:{size_t(0),size_t(1),copy_chunk_limit-1,copy_chunk_limit,
                     copy_chunk_limit+113,32*copy_chunk_limit+19}) {
        size_t read_pos=0,write_pos=0,calls=0,peak=0;
        bounded_copy(size,[&](uint8_t* p,size_t off,size_t n){
            assert(off==read_pos && n>0 && n<=copy_chunk_limit);
            for(size_t i=0;i<n;i++)p[i]=pattern(off+i);
            read_pos+=n;
            peak=std::max(peak,n);
        },[&](const uint8_t* p,size_t off,size_t n){
            assert(off==write_pos && n>0 && n<=copy_chunk_limit);
            for(size_t i=0;i<n;i++)assert(p[i]==pattern(off+i));
            write_pos+=n;
            calls++;
        });
        assert(read_pos==size && write_pos==size);
        assert(calls==(size+copy_chunk_limit-1)/copy_chunk_limit);
        assert(peak==std::min(size,copy_chunk_limit));
    }
    std::puts("Bounded copy: exact bytes, offsets, short tails and 64 MiB+19 transfer verified; <=2 MiB staging");
}
