#pragma once
#include <cstdint>
#include <cstddef>
#include <limits>
#include <istream>
#include <sstream>
#include <string>

namespace studio_h3 {
// MemFree excludes reclaimable page cache; total RAM is not available RAM.
// Return zero for missing, malformed or overflowing measurements.
inline size_t available_from_meminfo(std::istream& input) {
    std::string line;
    while(std::getline(input,line)) {
        if(line.compare(0,13,"MemAvailable:")!=0)continue;
        std::istringstream fields(line.substr(13));
        uint64_t kib=0;
        std::string unit,extra;
        if(!(fields>>kib>>unit) || unit!="kB" || fields>>extra ||
           kib>std::numeric_limits<size_t>::max()/1024)return 0;
        return size_t(kib)*1024;
    }
    return 0;
}
inline bool fits_buffer_budget(size_t bytes,size_t resident,size_t cap) {
    return resident<=cap && bytes<=cap-resident;
}
inline bool fits_live_allocation(size_t bytes,size_t available) {
    constexpr size_t reserve=512ull*1024*1024;
    return available>reserve && bytes<=available-reserve;
}
}
