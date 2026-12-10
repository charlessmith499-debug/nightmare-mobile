// Independent compact TARA score tile adapter for a future Hexagon flash-attention kernel.
// No learned weights; add bias after QK scaling, before softmax. No dense token mask.
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <iostream>
#include <stdexcept>
#include <vector>
struct Span { int64_t first, frames, rows_per_frame; };
struct TARA {
    Span q,k;
    std::vector<float> table;
    TARA(Span a,Span b,const std::vector<float>& qt,const std::vector<float>& kt):q(a),k(b) {
        if(q.first<0||k.first<0||q.frames<=0||k.frames<=0||q.rows_per_frame<=0||k.rows_per_frame<=0||
           q.frames!=k.frames||q.frames>1024||
           qt.size()!=size_t(q.frames)||kt.size()!=size_t(k.frames))
            throw std::invalid_argument("invalid or unmatched temporal layout");
        for(int64_t f=0;f<q.frames;++f){
            if(!std::isfinite(qt[f])||!std::isfinite(kt[f])||std::abs(qt[f]-kt[f])>1e-5f||
               (f&&qt[f]<=qt[f-1])) throw std::invalid_argument("unaligned clock");
        }
        table.resize(size_t(q.frames*k.frames));
        for(int64_t i=0;i<q.frames;++i)for(int64_t j=0;j<k.frames;++j){
            float z=std::max(0.f,std::abs(qt[i]-kt[j])-.2f)/.25f;
            table[size_t(i*k.frames+j)]=-std::min(6.f,2.f*z*z);
        }
    }
    // Called on a scaled score tile. Only intersecting guide keys and target
    // queries are touched. All other scores remain bitwise unchanged.
    void add_tile(float* scores,int64_t q0,int64_t nq,int64_t k0,int64_t nk,int64_t stride) const {
        if(!scores||q0<0||k0<0||nq<0||nk<0||stride<nk)throw std::invalid_argument("invalid tile");
        int64_t qa=std::max(q0,q.first),qb=std::min(q0+nq,q.first+q.frames*q.rows_per_frame);
        int64_t ka=std::max(k0,k.first),kb=std::min(k0+nk,k.first+k.frames*k.rows_per_frame);
        for(int64_t qi=qa;qi<qb;++qi){
            int64_t qf=(qi-q.first)/q.rows_per_frame;
            float* row=scores+(qi-q0)*stride;
            for(int64_t ki=ka;ki<kb;){
                int64_t kf=(ki-k.first)/k.rows_per_frame;
                int64_t end=std::min(kb,k.first+(kf+1)*k.rows_per_frame);
                float v=table[size_t(qf*k.frames+kf)];
                if(v!=0.f)for(int64_t j=ki;j<end;++j)row[j-k0]+=v;
                ki=end;
            }
        }
    }
};
int main(){
    const Span q{19,6,5},k{4,6,2};
    std::vector<float> t{0.f,.0416667f,.2083333f,.375f,.5416667f,.7083333f};
    TARA p(q,k,t,t);
    const int N=53; std::vector<float> a(N*N,.5f),b=a;
    for(int i=0;i<N;++i)for(int j=0;j<N;++j){
        if(i>=q.first&&i<q.first+q.frames*q.rows_per_frame&&j>=k.first&&j<k.first+k.frames*k.rows_per_frame){
            float delta=std::abs(t[(i-q.first)/q.rows_per_frame]-t[(j-k.first)/k.rows_per_frame]);
            b[i*N+j]-=std::min(6.f,2.f*std::pow(std::max(0.f,delta-.2f)/.25f,2.f));
        }
    }
    for(int i=0;i<N;i+=7)for(int j=0;j<N;j+=11)
        p.add_tile(a.data()+i*N+j,i,std::min(7,N-i),j,std::min(11,N-j),N);
    float max_error=0;
    for(size_t i=0;i<a.size();++i)max_error=std::max(max_error,std::abs(a[i]-b[i]));
    if(max_error>1e-6f)throw std::runtime_error("tile mismatch");
    // 107 source frames correspond to 32 H3 temporal latent rows at the
    // native 17-frame/5-latent cadence; table size is independent of pixels.
    std::vector<float> real(32);
    for(size_t i=1;i<real.size();++i)real[i]=real[i-1]+((i-1)%5==0?1.f:4.f)/24.f;
    TARA mobile({40000,32,500},{1000,32,125},real,real);
    std::cout<<"tile parity max error "<<max_error<<" ; compact temporal table "<<mobile.table.size()*sizeof(float)<<" bytes\n";
}
