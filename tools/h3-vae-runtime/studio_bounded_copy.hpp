#pragma once
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace studio_h3 {
// Match the private RPC payload bound. The caller retains the tensor's
// original byte layout; this does not convert precision or reorder data.
constexpr size_t copy_chunk_limit=2ull*1024*1024;
template<class Read,class Write>
void bounded_copy(size_t total,Read read,Write write) {
    if(!total)return;
    std::vector<uint8_t> data(std::min(total,copy_chunk_limit));
    for(size_t offset=0;offset<total;) {
        const size_t bytes=std::min(total-offset,data.size());
        read(data.data(),offset,bytes);
        write(data.data(),offset,bytes);
        offset+=bytes;
    }
}
}
