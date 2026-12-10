// Verify the real engine ModelLoader resolves and reads each published BF16
// adapter tensor. Expected normalized names and numeric checksums are generated
// directly from the original safetensors header/payload by the fixture script.
#include "model_loader.h"
#include <cmath>
#include <fstream>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
int main(int argc,char**argv){
    if(argc!=3)return 2;
    ModelLoader loader;
    if(!loader.init_from_file_and_convert_name(argv[1],"lora.",VERSION_MINIMAX_H3))
        throw std::runtime_error("cannot parse/normalize adapter");
    const auto& all=loader.get_tensor_storage_map();
    for(auto& x:all)std::cout<<"NORMALIZED "<<x.first<<std::endl;
    std::ifstream file(argv[2]);
    std::string name;size_t count;double first,last,sum,abs_sum;
    size_t loaded=0;
    while(file>>name>>count>>first>>last>>sum>>abs_sum){
        auto it=all.find(name);
        if(it==all.end())throw std::runtime_error("unmapped adapter tensor: "+name);
        std::vector<float> vals;
        if(!loader.load_float_tensor(name,vals,2,false)||vals.size()!=count)
            throw std::runtime_error("failed BF16 read: "+name);
        double got=0,got_abs=0;
        for(float x:vals){if(!std::isfinite(x))throw std::runtime_error("nonfinite BF16 value");got+=x;got_abs+=std::abs(double(x));}
        if(vals.front()!=first||vals.back()!=last||std::abs(sum-got)>1e-8*std::max(1.,abs_sum)||
            std::abs(abs_sum-got_abs)>1e-8*std::max(1.,abs_sum))
            throw std::runtime_error("numeric mismatch: "+name);
        ++loaded;
    }
    std::cout<<"Native loader verified "<<loaded<<" BF16 tensors"<<std::endl;
    if(loaded!=416||all.size()!=416)return 1;
    return 0;
}
