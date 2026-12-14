// Included after the rpc_server::set_tensor definition. Model paths originate
// only from the tablet application, never from a remote RPC message.
bool rpc_server::studio_weight(const rpc_msg_studio_weight_req & request, rpc_msg_set_tensor_hash_rsp & response) {
    response.result=0;
    constexpr size_t max_chunk=2*1024*1024;
    if(request.size==0 || request.size>max_chunk ||
       request.offset>SIZE_MAX || request.size>SIZE_MAX-request.offset) return true;
    const char* name=request.tensor.name;
    if(!std::memchr(name,0,sizeof(request.tensor.name)) || !name[0])return true;
    const char* path=std::getenv("NM_STUDIO_RPC_WEIGHTS");
    if(!path || !*path)return true;
    // Parse only the GGUF metadata. Neither the entire model nor a full
    // tensor is materialized in RAM. The worker is a one-job process.
    struct LocalWeights {
        gguf_context* metadata=nullptr;
        std::ifstream file;
        uint64_t length=0;
        explicit LocalWeights(const char* p) {
            file.open(p,std::ios::binary|std::ios::ate);
            if(!file)return;
            const auto end=file.tellg();
            if(end<=0)return;
            length=static_cast<uint64_t>(end);
            metadata=gguf_init_from_file(p,{true,nullptr});
        }
        ~LocalWeights(){if(metadata)gguf_free(metadata);}
    };
    static LocalWeights weights(path);
    if(!weights.metadata || !weights.file.is_open())return true;
    const auto id=gguf_find_tensor(weights.metadata,name);
    if(id<0)return true;
    const uint64_t size=gguf_get_tensor_size(weights.metadata,id);
    if(request.offset>size || request.size>size-request.offset)return true;
    const uint64_t data=gguf_get_data_offset(weights.metadata);
    const uint64_t offset=gguf_get_tensor_offset(weights.metadata,id);
    if(data>weights.length || offset>weights.length-data ||
       request.offset>weights.length-data-offset ||
       request.size>weights.length-data-offset-request.offset)return true;
    std::vector<uint8_t> packet(sizeof(rpc_tensor)+sizeof(uint64_t)+size_t(request.size));
    auto* payload=packet.data()+sizeof(rpc_tensor)+sizeof(uint64_t);
    weights.file.clear();
    weights.file.seekg(static_cast<std::streamoff>(data+offset+request.offset));
    if(!weights.file.read(reinterpret_cast<char*>(payload),static_cast<std::streamsize>(request.size)))return true;
    const auto digest=studio_h3::weight_digest(payload,size_t(request.size));
    if(std::memcmp(digest.data(),request.digest,digest.size())!=0)return true;
    std::memcpy(packet.data(),&request.tensor,sizeof(rpc_tensor));
    std::memcpy(packet.data()+sizeof(rpc_tensor),&request.offset,sizeof(uint64_t));
    // Reuse ordinary server bounds checks and upload implementation.
    if(!set_tensor(packet))return false;
    response.result=1;
    // One marker per worker proves this was a local read, not a wire upload.
    static bool reported=false;
    if(!reported) {
        std::fprintf(stderr,"Studio RPC verified local weight reuse\\n");
        reported=true;
    }
    return true;
}
