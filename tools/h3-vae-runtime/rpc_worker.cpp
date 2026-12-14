// App-private worker; never listens on a network address.
#include "ggml-backend.h"
#include "ggml-rpc.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

int main(int argc,char** argv) {
    if (argc!=3) {
        std::fprintf(stderr,"usage: studio_h3_rpc /private/session/socket CPU-or-device-name\n");
        return 2;
    }
    const std::string path=argv[1];
    const auto slash=path.rfind('/');
    if (path.empty() || path[0]!='/' || slash==std::string::npos || slash==0 ||
        path.size()>=100 || path.substr(slash+1)!="rpc.sock") return 2;
    const auto parent=path.substr(0,slash);
    struct stat st{};
    if (lstat(parent.c_str(),&st)!=0 || !S_ISDIR(st.st_mode) ||
        st.st_uid!=getuid() || (st.st_mode & 0077)!=0 ||
        lstat(path.c_str(),&st)==0) {
        std::fprintf(stderr,"RPC worker needs a fresh owner-only session directory\n");
        return 2;
    }
    auto device=ggml_backend_dev_by_name(argv[2]);
    if (!device) {
        std::fprintf(stderr,"Requested GGML device not available\n");
        return 3;
    }
    // No disk weight cache in this initial worker. The app owns the lifetime
    // of this subprocess and its private directory.
    umask(0077);
    const std::string endpoint="unix:"+path;
    ggml_backend_rpc_start_server(endpoint.c_str(),nullptr,4,1,&device);
    unlink(path.c_str());
    return 0;
}
