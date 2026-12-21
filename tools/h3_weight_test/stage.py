"""Standalone engine trial after 156-evict-unread-first. Never edit a shipped library."""
from pathlib import Path
import sys

def patch(src):
    start=src.index('    // nightmare (dit/156):')
    end=src.index('    std::vector<TensorState*> global_candidates;',start)
    region=src[start:end]
    if region.count('resolve_required_tensor_states(candidate_params,')!=2 or \
       region.count('eviction_states.size()!=before && release_eviction_states()')!=1:
        raise ValueError('expected staged Android manager with unread-first policy')
    if src.count('tensor_states_by_tensor_.count(current) != 0')!=1:
        raise ValueError('review tensor view resolution')
    # Keep the original resolver's view precedence and null handling. No backend
    # filter is requested by either candidate pass. Both users are sets, so
    # duplicates within a group do not require a third temporary set.
    prefix="""    // Borrow registered states only during this capacity check. Releasing
    // buffers does not unregister tensors. Never cache residency or free bytes.
    constexpr size_t max_lookup_count = 4096;
    size_t lookup_count = 0;
    for (const auto& group : preferred_eviction_order) {
        if (group.size() > max_lookup_count - lookup_count) {
            lookup_count = 0;
            break;
        }
        lookup_count += group.size();
    }
    std::vector<TensorState*> resolved_order;
    if (lookup_count) resolved_order.reserve(lookup_count);
"""
    i=region.index('            std::vector<TensorState*> states;')
    j=region.index('        }\n        for (const auto& state',i)
    region=region[:i]+"""            for (auto* tensor : candidate_params) {
                if (!tensor) continue;
                auto* current = tensor;
                auto found = tensor_states_by_tensor_.find(current);
                while (found == tensor_states_by_tensor_.end() && current->view_src) {
                    current = current->view_src;
                    found = tensor_states_by_tensor_.find(current);
                }
                if (found == tensor_states_by_tensor_.end()) {
                    LOG_ERROR("model manager tensor '%s' is not registered", ggml_get_name(tensor));
                    return false;
                }
                in_graph.insert(found->second);
                if (lookup_count) resolved_order.push_back(found->second);
            }
"""+region[j:]
    i=region.index('    for (const auto& candidate_params',region.index('return true;'))
    j=region.index('        if (eviction_states.size()!=before',i)
    region=region[:i]+"""    size_t cursor = 0;
    for (const auto& candidate_params : preferred_eviction_order) {
        const auto before=eviction_states.size();
        if (lookup_count) {
            for (auto* tensor : candidate_params) {
                if (tensor) add_evictable_state(resolved_order[cursor++]);
            }
        } else {
            std::vector<TensorState*> states;
            if (!resolve_required_tensor_states(candidate_params, states)) return false;
            for (auto* state : states) add_evictable_state(state);
        }
"""+region[j:]
    return src[:start]+prefix+region+src[end:]

if __name__=='__main__':
    path=Path(sys.argv[1])/'src/model_manager.cpp'
    path.write_text(patch(path.read_text()))
