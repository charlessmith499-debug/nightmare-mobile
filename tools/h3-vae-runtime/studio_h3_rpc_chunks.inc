// Inserted into the pinned GGML RPC translation unit after serialize_tensor.
// Studio uses a private CPU worker with no disk cache. A whole-tensor FNV
// probe always misses there. Keep each native payload bounded before it
// reaches the separate authenticated Android fragment transport.
static constexpr size_t studio_tensor_chunk = 2 * 1024 * 1024;
static constexpr size_t studio_upload_header = sizeof(rpc_tensor) + sizeof(uint64_t);

static void studio_upload(rpc_dispatcher & dispatcher, const ggml_tensor * tensor,
                          const void * data, size_t offset, size_t size, bool async) {
    const auto descriptor = serialize_tensor(tensor);
    GGML_ASSERT(size <= SIZE_MAX - offset);
    for (size_t done = 0; done < size;) {
        const auto count = std::min(studio_tensor_chunk, size - done);
        const auto length = studio_upload_header + count;
        const uint64_t position = offset + done;
        // The dispatcher owns every byte until it finishes this request.
        std::shared_ptr<uint8_t> packet(new uint8_t[length], std::default_delete<uint8_t[]>());
        std::memcpy(packet.get(), &descriptor, sizeof(descriptor));
        std::memcpy(packet.get() + sizeof(descriptor), &position, sizeof(position));
        std::memcpy(packet.get() + studio_upload_header, static_cast<const uint8_t *>(data) + done, count);
        if (async) dispatcher.send_async(RPC_CMD_SET_TENSOR, packet, length);
        else dispatcher.send(RPC_CMD_SET_TENSOR, packet, length);
        done += count;
    }
}

static void studio_download(rpc_dispatcher & dispatcher, const ggml_tensor * tensor,
                            void * data, size_t offset, size_t size, bool async) {
    const auto descriptor = serialize_tensor(tensor);
    GGML_ASSERT(size <= SIZE_MAX - offset);
    for (size_t done = 0; done < size;) {
        const auto count = std::min(studio_tensor_chunk, size - done);
        auto request = std::make_shared<rpc_msg_get_tensor_req>();
        request->tensor = descriptor;
        request->offset = offset + done;
        request->size = count;
        auto target = static_cast<uint8_t *>(data) + done;
        if (async) dispatcher.send_async(RPC_CMD_GET_TENSOR, request, sizeof(*request), target, count);
        else dispatcher.send(RPC_CMD_GET_TENSOR, request, sizeof(*request), target, count);
        done += count;
    }
}
