#pragma once
#include <cstdint>
#include <cstddef>
#include <vector>

namespace studio_h3 {
// The first cut remains on the main device. No overflow and no partial
// cut assignment; zero-weight trailing cuts do not consume the budget.
inline int64_t bounded_suffix(const std::vector<int64_t>& cuts,int64_t budget) {
    if (budget <= 0 || cuts.size()<2) return 0;
    int64_t sum=0;
    for (std::size_t i=cuts.size(); i>1; --i) {
        const int64_t bytes=cuts[i-1];
        if (bytes<0) return 0;
        if (bytes>budget-sum) break;
        sum+=bytes;
    }
    return sum;
}
}
