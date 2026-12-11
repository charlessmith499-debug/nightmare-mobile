// Loads the published TAEH3 tensors and runs the same native video decoder as Android.
#include "model_loader.h"
#include "model_manager.h"
#include "model/vae/vae.hpp"
#include "model/vae/tae.hpp"
#include "ggml-cpu.h"

#include <chrono>
#include <cmath>
#include <iostream>
#include <memory>
#include <stdexcept>

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    auto backend = std::unique_ptr<ggml_backend, decltype(&ggml_backend_free)>(
        ggml_backend_cpu_init(), ggml_backend_free);
    auto manager = std::make_shared<ModelManager>();
    ModelLoader loader;
    if (!backend || !loader.init_from_file_and_convert_name(argv[1], "tae.", VERSION_MINIMAX_H3))
        throw std::runtime_error("TAEH3 weight catalog failed");
    if (!manager->set_loader(std::move(loader)))
        throw std::runtime_error("TAEH3 loader registration failed");
    TinyVideoAutoEncoder decoder(backend.get(), manager->loader().get_tensor_storage_map(),
                                 "decoder", true, VERSION_MINIMAX_H3, manager);
    std::map<std::string, ggml_tensor*> params;
    decoder.get_param_tensors(params);
    if (params.empty() || !manager->register_param_tensors(
            ModelComponent::PreviewVAE, params, ModelManager::ResidencyMode::Disk, backend.get(), backend.get()) ||
        !manager->validate_registered_tensors())
        throw std::runtime_error("TAEH3 tensor shapes incompatible");
    std::cout << "TAEH3 registered " << params.size() << " decoder tensors\n";
    for (auto [latent_frames, frames] : {std::pair{2, 5}, std::pair{7, 22}}) {
        sd::Tensor<float> latent({8, 6, latent_frames, 24, 1});
        for (int64_t i = 0; i < latent.numel(); ++i)
            latent[i] = .5f * std::sin(i * .075f);
        sd_tiling_params_t tiling{};
        tiling.enabled = true;
        tiling.tile_size_x = 12;
        tiling.tile_size_y = 12;
        tiling.target_overlap = .25f;
        const auto started = std::chrono::steady_clock::now();
        auto actual = decoder.decode(2, latent, tiling, true);
        if (actual.empty() || actual.shape()[0] != 128 || actual.shape()[1] != 96 ||
            actual.shape()[2] != frames || actual.shape()[3] != 3)
            throw std::runtime_error("TAEH3 temporal or spatial output shape mismatch");
        if (!std::all_of(actual.data(), actual.data() + actual.numel(), [](float x) { return std::isfinite(x); }))
            throw std::runtime_error("TAEH3 emitted nonfinite pixels");
        auto rgb = tensor_to_sd_image(actual);
        auto [minimum, maximum] = std::minmax_element(rgb.data, rgb.data + rgb.width * rgb.height * 3);
        const bool usable = rgb.width == 128 && rgb.height == 96 && rgb.channel == 3 && *maximum - *minimum >= 12;
        std::free(rgb.data);
        if (!usable) throw std::runtime_error("TAEH3 RGB output failed range check");
        const auto elapsed = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - started);
        std::cout << "CPU fixture 128x96, " << latent_frames << " latent frames to " << frames
                  << " RGB frames, " << elapsed.count() << " ms\n";
    }
}
