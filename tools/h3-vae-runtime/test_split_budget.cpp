#include "studio_h3_split_budget.hpp"
#include "studio_rpc_memory.hpp"
#include <cassert>
#include <limits>
#include <cstdio>

int main() {
    using studio_h3::bounded_suffix;
    using studio_h3::fitting_interior_cut;
    using studio_h3::no_interior_cut;
    assert(fitting_interior_cut({900,200,800},500)==1);
    assert(fitting_interior_cut({900,200,300,800},500)==2);
    assert(fitting_interior_cut({900,200,300,800},250)==1);
    assert(fitting_interior_cut({100,900,800},500)==no_interior_cut);
    assert(fitting_interior_cut({900,0,800},500)==no_interior_cut);
    assert(fitting_interior_cut({900,200,-1,800},500)==no_interior_cut);
    assert(fitting_interior_cut({100,200},500)==no_interior_cut);
    assert(fitting_interior_cut({900,200,800,0},500)==1);
    using studio_h3::remote_weight_budget;
    using studio_h3::available_from_meminfo;
    using studio_h3::fits_live_allocation;
    using studio_h3::fits_buffer_budget;
    const size_t cap=1024ull*1024*1024;
    assert(fits_buffer_budget(cap/2,cap/2,cap));
    assert(!fits_buffer_budget(cap/2+1,cap/2,cap));
    assert(!fits_buffer_budget(1,cap+1,cap));
    assert(!fits_buffer_budget(1,0,0));
    assert(fits_buffer_budget(cap/4,cap/4,cap));
    assert(!fits_buffer_budget(std::numeric_limits<size_t>::max(),1,cap));
    std::istringstream mem("MemTotal: 8388608 kB\nMemFree: 1234 kB\nMemAvailable: 2097152 kB\n");
    std::istringstream missing("MemTotal: 8388608 kB\n");
    std::istringstream malformed("MemAvailable: 123 bytes\n");
    assert(available_from_meminfo(mem)==2048ull*1024*1024);
    assert(available_from_meminfo(missing)==0);
    assert(available_from_meminfo(malformed)==0);
    assert(fits_live_allocation(1024ull*1024*1024,1536ull*1024*1024));
    assert(!fits_live_allocation(1024ull*1024*1024+1,1536ull*1024*1024));
    assert(!fits_live_allocation(1,0));
    constexpr int64_t MiB=1024ll*1024;
    assert(remote_weight_budget(1024*MiB,2048*MiB)==512*MiB);
    assert(remote_weight_budget(1280*MiB,2048*MiB)==768*MiB);
    assert(remote_weight_budget(1536*MiB,2048*MiB)==1024*MiB);
    assert(remote_weight_budget(2048*MiB,400*MiB)==0);
    assert(remote_weight_budget(2048*MiB,1024*MiB)==512*MiB);
    assert(remote_weight_budget(1536*MiB,1280*MiB)==768*MiB);
    assert(remote_weight_budget(512*MiB,2048*MiB)==0);
    assert(remote_weight_budget(1536*MiB,-1)==0);
    assert(bounded_suffix({600*MiB,400*MiB,300*MiB},remote_weight_budget(1024*MiB,2048*MiB))==300*MiB);
    assert(bounded_suffix({600*MiB,400*MiB,600*MiB},remote_weight_budget(1024*MiB,2048*MiB))==0);
    assert(bounded_suffix({100,200,300,0},500)==500);
    assert(bounded_suffix({100,200,300,0},499)==300);
    assert(bounded_suffix({100,200,300,0},299)==0);
    assert(bounded_suffix({100,200,300},1000)==500);
    assert(bounded_suffix({100},1000)==0);
    assert(bounded_suffix({100,200},0)==0);
    assert(bounded_suffix({100,20,-1},1000)==0);
    assert(bounded_suffix({100,1,std::numeric_limits<int64_t>::max()},std::numeric_limits<int64_t>::max())==std::numeric_limits<int64_t>::max());
    using studio_h3::timed_suffix;
    const std::vector<int64_t> cuts{100,100,100,100,100,0};
    auto plan=[&](const std::string& history,int64_t cap=400) {
        return timed_suffix(cuts,cap,(std::to_string(studio_h3::layout_id(cuts))+" "+history).c_str());
    };
    assert(timed_suffix(cuts,400,nullptr)==400);
    assert(plan("200 300 500 3")==100); // slow helper
    assert(plan("200 600 200 3")==300); // faster helper, grow once
    assert(plan("200 600 200 3",299)==200);
    assert(plan("200 600 200 3",150)==100);
    assert(plan("100 100 9999 3")==100); // retain a real split
    assert(plan("200 300 220 3")==200); // noise band
    assert(plan("200 300 500 1")==400);
    assert(plan("199 300 500 3")==400);
    assert(plan("200 300 500 3 extra")==400);
    assert(plan("200 -1 500 3")==400);
    assert(timed_suffix(cuts,400,"42 200 300 500 3")==400);
    assert(timed_suffix(cuts,400,"9999999999999999999999999")==400);
    assert(studio_h3::layout_id(cuts)!=studio_h3::layout_id({100,200,100,100,0}));
    puts("H3 split budget: bounded suffix, whole cuts and overflow prevention passed");
}
