#pragma once
// Include after flash-attn-ops.h in the host dispatcher. Never store pointers,
// device buffers, activations, masks, or model data between calls.
static inline int h3_cached_chunk_size(size_t* br, size_t* bc, size_t group,
        size_t dk, size_t dv, size_t queries, size_t keys, size_t budget,
        size_t threads, bool fp32, bool masked, bool* keep) {
    struct Choice {
        size_t group, dk, dv, queries, keys, budget, threads, br, bc;
        bool fp32, masked, keep, valid;
    };
    static thread_local Choice last{};
    if (last.valid && last.group == group && last.dk == dk && last.dv == dv &&
        last.queries == queries && last.keys == keys && last.budget == budget &&
        last.threads == threads && last.fp32 == fp32 && last.masked == masked) {
        *br = last.br;
        *bc = last.bc;
        *keep = last.keep;
        return 0;
    }
    const int rc = hmx_fa_find_chunk_size(br, bc, group, dk, dv, queries, keys,
                                         budget, threads, fp32, masked, keep);
    if (rc == 0) {
        last = Choice{group,dk,dv,queries,keys,budget,threads,*br,*bc,fp32,masked,*keep,true};
    }
    return rc;
}
