#pragma once
#include <cstdint>
#include <cstddef>
#include <vector>
#include <algorithm>

namespace studio_h3 {
// Android has already deducted system headroom and capped native allocation.
// Within that cap keep room for graph activations, scheduler buffers and I/O.
// The logical suffix is conservative; actual per-cut allocation checks remain
// authoritative. No full model or activation graph is admitted by this helper.
inline int64_t remote_weight_budget(int64_t native_cap,int64_t reported_capacity) {
    constexpr int64_t MiB=1024ll*1024;
    const auto effective=std::min(native_cap,reported_capacity);
    if(effective<=512*MiB)return 0;
    const int64_t workspace=std::max<int64_t>(512*MiB,effective/3);
    return effective-workspace;
}
// A final heavy cut can make every suffix impossible. Select the last
// individually fitting weight-bearing interior cut, leaving both end cuts
// local. Only one interior cut is considered to bound extra device crossings.
constexpr size_t no_interior_cut=static_cast<size_t>(-1);
inline size_t fitting_interior_cut(const std::vector<int64_t>& cuts,int64_t budget) {
    if(budget<=0 || cuts.size()<3 ||
       std::any_of(cuts.begin(),cuts.end(),[](int64_t x){return x<0;}))return no_interior_cut;
    for(size_t i=cuts.size()-1;i>1;) {
        --i;
        if(cuts[i]>0 && cuts[i]<=budget)return i;
    }
    return no_interior_cut;
}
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

#include <cstdio>
#include <cstdlib>
#include <sstream>
#include <limits>

namespace studio_h3 {
// Fingerprint the canonical weights per cut. Android separately keys the
// launch profile by peer, transport, engine contract and workflow.
inline int64_t layout_id(const std::vector<int64_t>& cuts) {
    uint64_t h=14695981039346656037ULL;
    for (auto bytes:cuts) h=(h^uint64_t(bytes))*1099511628211ULL;
    return int64_t(h & 0x7fffffffffffffffULL);
}

// Sequential cost model. Wall time includes staging, scheduler fallback,
// boundary copies and remote waits. Adding RPC service times would double
// count them. Move at most one weight-bearing cut per completed render,
// except when a smaller memory budget forces an immediate reduction.
inline int64_t timed_suffix(const std::vector<int64_t>& cuts,int64_t budget,const char* sample) {
    const auto cap=bounded_suffix(cuts,budget);
    if (!sample || !*sample || !cap) return cap;
    std::istringstream input(sample);
    int64_t layout,prior,local_us,remote_us,graphs;
    char junk;
    if (!(input>>layout>>prior>>local_us>>remote_us>>graphs) || input>>junk ||
        layout!=layout_id(cuts) || graphs<2 || graphs>512 ||
        prior<=0 || prior>cap || local_us<=0 || remote_us<=0) return cap;

    int64_t total=0;
    for (auto bytes:cuts) {
        if (bytes<0 || bytes>std::numeric_limits<int64_t>::max()-total) return cap;
        total+=bytes;
    }
    if (prior>=total) return cap;
    int64_t smaller=0,larger=0,suffix=0;
    bool found=false;
    for (size_t i=cuts.size();i>1;--i) {
        suffix+=cuts[i-1];
        if (suffix>cap) break;
        if (suffix<prior) smaller=suffix;
        else if (suffix==prior) found=true;
        else { larger=suffix; break; }
    }
    if (!found) return cap;
    const double local=double(local_us)/(total-prior), remote=double(remote_us)/prior;
    const auto estimate=[&](int64_t bytes) { return local*(total-bytes)+remote*bytes; };
    const int64_t candidate=remote>local*1.15 ? smaller : (local>remote*1.15 ? larger : 0);
    if (candidate>0 && candidate<total && estimate(candidate)<0.995*estimate(prior)) return candidate;
    return prior;
}

struct CutTimes {
    int64_t cuts=0, wall=0, weights=0, execution=0, io=0;
    void add(int64_t elapsed,int64_t load,int64_t compute,int64_t copies) {
        ++cuts; wall+=elapsed; weights+=load; execution+=compute; io+=copies;
    }
};

// One small record per successful graph. The Android owner discards partial,
// failed or incompatible runs. A telemetry error must never fail generation.
inline void record_graph(int64_t layout,int64_t bytes,const CutTimes& local,const CutTimes& remote) {
    const char* path=std::getenv("NM_STUDIO_H3_TIMINGS");
    if (!path || !*path || !local.cuts || !remote.cuts || bytes<=0) return;
    if (auto f=std::fopen(path,"a")) {
        if (std::fseek(f,0,SEEK_END)==0 && std::ftell(f)<128*1024) {
            std::fprintf(f,"%lld %lld",(long long)layout,(long long)bytes);
            for (const auto& t:{local,remote})
                std::fprintf(f," %lld %lld %lld %lld %lld",(long long)t.cuts,(long long)t.wall,
                    (long long)t.weights,(long long)t.execution,(long long)t.io);
            std::fputc('\n',f);
        }
        std::fclose(f);
    }
}
}
