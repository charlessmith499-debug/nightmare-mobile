#include "studio_h3_split_budget.hpp"
#include <cassert>
#include <limits>
#include <cstdio>

int main() {
    using studio_h3::bounded_suffix;
    assert(bounded_suffix({100,200,300,0},500)==500);
    assert(bounded_suffix({100,200,300,0},499)==300);
    assert(bounded_suffix({100,200,300,0},299)==0);
    assert(bounded_suffix({100,200,300},1000)==500);
    assert(bounded_suffix({100},1000)==0);
    assert(bounded_suffix({100,200},0)==0);
    assert(bounded_suffix({100,20,-1},1000)==0);
    assert(bounded_suffix({100,1,std::numeric_limits<int64_t>::max()},std::numeric_limits<int64_t>::max())==std::numeric_limits<int64_t>::max());
    puts("H3 split budget: bounded suffix, whole cuts and overflow prevention passed");
}
