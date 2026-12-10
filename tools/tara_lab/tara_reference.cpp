// Independent CPU reference implementation of the documented TARA score policy.
 // Not an H3 backend integration, and no model weights or media are required.
#include <algorithm>
#include <cmath>
#include <iostream>
#include <limits>
#include <random>
#include <stdexcept>
#include <vector>

enum Kind { TARGET_VIDEO, REFERENCE_VIDEO, IMAGE, TEXT, AUDIO };
struct Token { Kind kind; int slot; double seconds; };
struct Policy { double strength=2., window=.20, falloff=.25, cap=6.; int slot=1; };
double bias(Token q,Token k,const Policy& p) {
    if(q.kind!=TARGET_VIDEO || k.kind!=REFERENCE_VIDEO || k.slot!=p.slot) return 0.;
    double z=std::max(0.,std::abs(q.seconds-k.seconds)-p.window)/p.falloff;
    return -std::min(p.cap,p.strength*z*z);
}
void validate(const std::vector<Token>& q,const std::vector<Token>& k,const Policy& p) {
    if(p.slot<1 || !std::isfinite(p.falloff) || p.falloff<=0 ||
       !std::isfinite(p.window) || p.window<0 || !std::isfinite(p.strength) ||
       p.strength<0 || !std::isfinite(p.cap) || p.cap<0) throw std::invalid_argument("policy");
    std::vector<double> qt,kt;
    for(auto t:q) { if(!std::isfinite(t.seconds)) throw std::invalid_argument("timestamp"); if(t.kind==TARGET_VIDEO)qt.push_back(t.seconds); }
    for(auto t:k) { if(!std::isfinite(t.seconds)) throw std::invalid_argument("timestamp"); if(t.kind==REFERENCE_VIDEO && t.slot==p.slot)kt.push_back(t.seconds); }
    auto unique=[](std::vector<double>& v){std::sort(v.begin(),v.end());v.erase(std::unique(v.begin(),v.end()),v.end());};
    unique(qt);unique(kt);
    if(qt.empty()||kt.empty()||qt.size()!=kt.size()) throw std::invalid_argument("unaligned grids");
    for(size_t i=0;i<qt.size();++i)if(std::abs(qt[i]-kt[i])>1e-6)throw std::invalid_argument("unaligned grids");
}
using Vec=std::vector<double>;
Vec online(const Vec& Q,const Vec& K,const Vec& V,const std::vector<Token>& qs,const std::vector<Token>& ks,int d,const Policy& p) {
    validate(qs,ks,p);
    if(d<=0||Q.size()!=qs.size()*d||K.size()!=ks.size()*d||V.size()!=K.size())throw std::invalid_argument("shape");
    Vec out(Q.size(),0.);
    for(size_t i=0;i<qs.size();++i){
        double m=-std::numeric_limits<double>::infinity(),sum=0.;
        for(size_t j=0;j<ks.size();++j){
            double s=0.;for(int a=0;a<d;++a)s+=Q[i*d+a]*K[j*d+a];
            s=s/std::sqrt(double(d))+bias(qs[i],ks[j],p);
            double next=std::max(m,s),old=std::exp(m-next),w=std::exp(s-next);
            sum=sum*old+w;
            for(int a=0;a<d;++a)out[i*d+a]=out[i*d+a]*old+w*V[j*d+a];
            m=next;
        }
        for(int a=0;a<d;++a)out[i*d+a]/=sum;
    }
    return out;
}
Vec dense(const Vec& Q,const Vec& K,const Vec& V,const std::vector<Token>& qs,const std::vector<Token>& ks,int d,const Policy& p) {
    Vec out(Q.size(),0.),s(ks.size());
    for(size_t i=0;i<qs.size();++i){
        for(size_t j=0;j<ks.size();++j){
            double dot=0.;for(int a=0;a<d;++a)dot+=Q[i*d+a]*K[j*d+a];
            double penalty=0.;
            if(qs[i].kind==TARGET_VIDEO&&ks[j].kind==REFERENCE_VIDEO&&ks[j].slot==p.slot){
                double t=std::abs(qs[i].seconds-ks[j].seconds);
                if(t>p.window) penalty=std::min(p.cap,p.strength*std::pow((t-p.window)/p.falloff,2.));
            }
            s[j]=dot/std::sqrt(double(d))-penalty;
        }
        double m=*std::max_element(s.begin(),s.end()),sum=0.;
        for(auto& x:s){x=std::exp(x-m);sum+=x;}
        for(size_t j=0;j<ks.size();++j)for(int a=0;a<d;++a)out[i*d+a]+=s[j]/sum*V[j*d+a];
    }
    return out;
}
void require(bool ok,const char* why){if(!ok)throw std::runtime_error(why);}
int main(){
    std::vector<Token> qs={{TEXT,0,0},{TARGET_VIDEO,0,0},{TARGET_VIDEO,0,.7},{TARGET_VIDEO,0,1.4},{IMAGE,1,0}};
    std::vector<Token> ks={{TEXT,0,0},{REFERENCE_VIDEO,1,0},{REFERENCE_VIDEO,1,0},{REFERENCE_VIDEO,1,.7},{REFERENCE_VIDEO,1,1.4},{REFERENCE_VIDEO,2,.7},{IMAGE,1,0},{AUDIO,1,0},{TARGET_VIDEO,0,.7}};
    const int d=16;std::mt19937 gen(17);std::normal_distribution<double> rand;
    Vec Q(qs.size()*d),K(ks.size()*d),V(K.size());for(auto* a:{&Q,&K,&V})for(auto& x:*a)x=rand(gen);
    Policy p; auto a=online(Q,K,V,qs,ks,d,p),b=dense(Q,K,V,qs,ks,d,p);
    double err=0;for(size_t i=0;i<a.size();++i)err=std::max(err,std::abs(a[i]-b[i]));
    require(err<1e-12,"dense mismatch");
    Policy zero=p;zero.strength=0;auto base=online(Q,K,V,qs,ks,d,zero);
    for(int k:{0,4})for(int i=0;i<d;++i)require(a[k*d+i]==base[k*d+i],"non-target changed");
    require(bias(qs[2],ks[3],p)==0.,"same frame");
    require(bias(qs[1],ks[4],p)==-6.,"cap");
    for(int k:{0,5,6,7,8})require(bias(qs[1],ks[k],p)==0.,"unselected token changed");
    require(std::abs(bias({TARGET_VIDEO,0,.45},{REFERENCE_VIDEO,1,0},p)+2.)<1e-12,"quadratic boundary");
    require(bias(qs[1],ks[4],zero)==0.,"disabled penalty");
    auto bad=ks;bad[4].seconds=1.5;bool rejected=false;
    try{online(Q,K,V,qs,bad,d,p);}catch(const std::invalid_argument&){rejected=true;}require(rejected,"mismatched grid accepted");
    std::cout<<"TARA score-only reference passed; max_abs_error="<<err<<"; non-target unchanged; unmatched grid rejected\n";
}
