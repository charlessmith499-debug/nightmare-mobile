"""Compile the actual pre/post Hexagon packers with host tensor metadata stubs."""
import subprocess
import sys
import tempfile
from pathlib import Path


def extract(path, baseline):
    text = Path(path).read_text()
    start = text.index('template <typename F> static void hex_repack_parallel')
    end = text.index('// repack q4_0_tiled tensor', start)
    unpack = text[text.index('static void unpack_q4_0_quants'):text.index('static void pack_q4_0_quants')] if baseline else ''
    return unpack + text[start:end]


header = """
#include <algorithm>
#include <cassert>
#include <chrono>
#include <cstring>
#include <cstdio>
#include <ctime>
#include <random>
#include <thread>
#include <vector>
using ggml_half = uint16_t;
constexpr int QK4_0=32, HTP_MM_WEIGHT_TILE_SIZE_Q4_0=576;
struct block_q4_0 { ggml_half d; uint8_t qs[16]; };
struct ggml_tensor { int64_t ne[4]; void *data; int type; };
int64_t hex_round_up(int64_t n,int m){return (n+m-1)/m*m;}
size_t ggml_row_size(int,int64_t n){return n/32*sizeof(block_q4_0);}
"""
main = r"""
int main(){
    std::mt19937 rng(698);
    for (int rows : {1,31,32,33,65,1023,2048,4097}) {
        for (int cols : {32,96,2048}) {
            size_t size=ggml_row_size(0,cols)*rows;
            std::vector<block_q4_0> src(2*size/18);
            for(auto &b:src){ b.d=rng(); for(auto &q:b.qs) q=rng(); }
            size_t bytes=hex_round_up(rows,32)*ggml_row_size(0,cols)*3;
            std::vector<uint8_t> a(bytes+64,42), b=a;
            ggml_tensor t{{cols,rows,3,1},a.data(),0};
            old::repack_q4_0_tiled(&t,src.data(),size,2*size);
            t.data=b.data();
            candidate::repack_q4_0_tiled(&t,src.data(),size,2*size);
            assert(a==b);
            if(rows!=4097 || cols!=2048) continue;
            for(int i=0;i<10;i++){
                bool base=(i%4==0 || i%4==3);
                auto fn=base?old::repack_q4_0_tiled:candidate::repack_q4_0_tiled;
                auto start=std::chrono::steady_clock::now();
                auto cpu=clock();
                for(int j=0;j<8;j++) fn(&t,src.data(),size,2*size);
                double ms=std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-start).count();
                printf("%s wall_ms=%.2f cpu_ms=%.2f\n",base?"698":"candidate",ms,1000.*(clock()-cpu)/CLOCKS_PER_SEC);
                assert(a==b);
            }
        }
    }
}
"""
if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as d:
        cpp = Path(d)/'test.cpp'
        exe = Path(d)/'test'
        cpp.write_text(header+'namespace old {\n'+extract(sys.argv[1], True)+
                       '} namespace candidate {\n'+extract(sys.argv[2], False)+'}\n'+main)
        subprocess.run(['c++','-std=c++17','-pthread','-O3','-Wall','-Werror',cpp,'-o',exe],check=True)
        subprocess.run([exe],check=True)
