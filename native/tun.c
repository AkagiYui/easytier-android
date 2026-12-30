// Android root mode. Only this small helper runs as root. It never receives a
// network secret or a shell command. The unprivileged Rust engine owns traffic.
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/if_tun.h>
#include <net/if.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

#define MAX_ADDR 32
#define MAX_ROUTE 256
#define RULE "17862"

struct prefix {
    char network[64];
    char host[INET6_ADDRSTRLEN];
    unsigned char addr[16];
    int af;
    unsigned bits;
};

static volatile sig_atomic_t shutdown_requested;
static void request_stop(int sig) {
    (void)sig;
    shutdown_requested = 1;
}

static int read_prefix(struct prefix *p) {
    char raw[64], extra;
    if (scanf("%63s", raw) != 1 || sscanf(raw, "%45[0-9a-fA-F:.]/%u%c", p->host, &p->bits, &extra) != 2) return -1;
    p->af = strchr(p->host, ':') ? AF_INET6 : AF_INET;
    if (p->bits == 0 || p->bits > (p->af == AF_INET6 ? 128U : 32U)) return -1;
    if (inet_pton(p->af, p->host, p->addr) != 1) return -1;
    if ((p->af == AF_INET && (p->addr[0] == 127 || p->addr[0] >= 224)) ||
        (p->af == AF_INET6 && (p->addr[0] == 0xff || IN6_IS_ADDR_LOOPBACK((struct in6_addr *)p->addr)))) return -1;
    snprintf(p->network, sizeof(p->network), "%s/%u", p->host, p->bits);
    return 0;
}

static const char *source_for(const struct prefix *route, const struct prefix *addresses, int n) {
    const char *first = NULL;
    for (int i = 0; i < n; i++) {
        if (addresses[i].af != route->af) continue;
        if (!first) first = addresses[i].host;
        unsigned j;
        for (j = 0; j < route->bits; ++j) {
            if ((route->addr[j / 8] ^ addresses[i].addr[j / 8]) & (128 >> (j % 8))) break;
        }
        if (j == route->bits) return addresses[i].host;
    }
    return first;
}

static int ip_run(char *const args[]) {
    pid_t pid = fork();
    if (pid < 0) return -1;
    if (pid == 0) {
        execv("/system/bin/ip", args);
        _exit(127);
    }
    int status;
    while (waitpid(pid, &status, 0) < 0) if (errno != EINTR) return -1;
    return WIFEXITED(status) && WEXITSTATUS(status) == 0 ? 0 : -1;
}
#define IP(...) ip_run((char *const[]){"ip", __VA_ARGS__, NULL})

static int connect_app(const char *name, uid_t owner) {
    struct sockaddr_un sa = {.sun_family = AF_UNIX};
    size_t len = strlen(name);
    if (len != 34 || strncmp(name, "et", 2) || strspn(name + 2, "0123456789abcdef") != 32) return -1;
    memcpy(sa.sun_path + 1, name, len);
    int sock = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (sock < 0) return -1;
    struct ucred cred;
    socklen_t size = sizeof(cred);
    if (connect(sock, (struct sockaddr *)&sa, offsetof(struct sockaddr_un, sun_path) + len + 1) ||
        getsockopt(sock, SOL_SOCKET, SO_PEERCRED, &cred, &size) || cred.uid != owner) {
        close(sock);
        return -1;
    }
    return sock;
}

static int deliver(int sock, int fd) {
    char status = 'T';
    struct iovec io = {.iov_base = &status, .iov_len = 1};
    union { struct cmsghdr header; char bytes[CMSG_SPACE(sizeof(int))]; } buf = {0};
    struct msghdr msg = {
        .msg_iov = &io, .msg_iovlen = 1, .msg_control = buf.bytes, .msg_controllen = sizeof(buf.bytes)
    };
    struct cmsghdr *hdr = CMSG_FIRSTHDR(&msg);
    hdr->cmsg_level = SOL_SOCKET;
    hdr->cmsg_type = SCM_RIGHTS;
    hdr->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(hdr), &fd, sizeof(fd));
    return sendmsg(sock, &msg, MSG_NOSIGNAL) == 1 ? 0 : -1;
}

int main(void) {
    struct sigaction sa = {.sa_handler = request_stop};
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);
    alarm(45);
    int mtu, n, m;
    uid_t owner;
    char ipc[48];
    if (getuid() != 0 || scanf("%47s %u %d %d %d", ipc, &owner, &mtu, &n, &m) != 5 ||
        owner < 10000 || mtu < 400 || mtu > 9000 ||
        n < 1 || n > MAX_ADDR || m < 1 || m > MAX_ROUTE) return 2;
    struct prefix addresses[MAX_ADDR] = {0}, routes[MAX_ROUTE] = {0};
    for (int i = 0; i < n; ++i) if (read_prefix(&addresses[i])) return 3;
    for (int i = 0; i < m; ++i) if (read_prefix(&routes[i])) return 4;
    int sock = connect_app(ipc, owner);
    if (sock < 0) return 5;
    int fd = open("/dev/tun", O_RDWR | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) fd = open("/dev/net/tun", O_RDWR | O_CLOEXEC | O_NONBLOCK);
    struct ifreq req = {.ifr_flags = IFF_TUN | IFF_NO_PI};
    strcpy(req.ifr_name, "etapp%d");
    if (fd < 0 || ioctl(fd, TUNSETIFF, &req)) return 6;
    char *dev = req.ifr_name;
    unsigned idx = if_nametoindex(dev);
    if (!idx || idx > 1000000) return 7;
    char table[16], size[12];
    snprintf(table, sizeof(table), "%u", 410000 + idx);
    snprintf(size, sizeof(size), "%d", mtu);
    int v4 = 0, v6 = 0, added4 = 0, added6 = 0, result = 8;
    if (IP("link", "set", "dev", dev, "mtu", size, "up")) goto done;
    for (int i = 0; i < n; ++i) {
        int ipv6 = addresses[i].af == AF_INET6;
        char addr[64];
        snprintf(addr, sizeof(addr), "%s/%d", addresses[i].host, ipv6 ? 128 : 32);
        if (IP(ipv6 ? "-6" : "-4", "addr", "add", addr, "dev", dev, ipv6 ? "nodad" : NULL)) goto done;
    }
    for (int i = 0; i < m; ++i) {
        int ipv6 = routes[i].af == AF_INET6;
        const char *src = source_for(&routes[i], addresses, n);
        if (!src || shutdown_requested) goto done;
        if (IP(ipv6 ? "-6" : "-4", "route", "add", routes[i].network, "dev", dev,
               "table", table, "src", (char *)src)) goto done;
        if (ipv6) v6 = 1; else v4 = 1;
    }
    // Never change Android's main or default routes. Rules refer only to this ephemeral table.
    alarm(0);
    result = 9;
    if (v4) {
        if (IP("-4", "rule", "add", "priority", RULE, "lookup", table)) goto done;
        added4 = 1;
    }
    if (v6) {
        if (IP("-6", "rule", "add", "priority", RULE, "lookup", table)) goto done;
        added6 = 1;
    }
    if (deliver(sock,fd)) goto done;
    result = 0;
    // The app keeps the control socket open. Kernel closes it on process death.
    char end;
    while (!shutdown_requested && read(sock, &end, 1) < 0 && errno == EINTR) {}
done:
    if (added4) IP("-4", "rule", "del", "priority", RULE, "lookup", table);
    if (added6) IP("-6", "rule", "del", "priority", RULE, "lookup", table);
    close(sock);
    close(fd);
    return result;
}
