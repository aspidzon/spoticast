#define _GNU_SOURCE
#include <arpa/inet.h>
#include <ctype.h>
#include <errno.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netdb.h>
#include <netinet/in.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

/*
 * Async-signal-safe SIGSYS diagnostic handler.
 * If Android's seccomp-BPF filter ever traps an unexpected syscall (exit 159),
 * this prints the exact syscall number and arch to stderr before terminating.
 */
static void write_str_stderr(const char *s) {
    size_t len = 0;
    while (s[len]) len++;
    ssize_t ignored = write(STDERR_FILENO, s, len);
    (void)ignored;
}

static void write_uint_stderr(unsigned long v) {
    char buf[32];
    int i = 0;
    if (v == 0) {
        buf[i++] = '0';
    } else {
        char rev[32];
        int j = 0;
        while (v > 0 && j < 31) {
            rev[j++] = (char)('0' + (v % 10));
            v /= 10;
        }
        while (j > 0) buf[i++] = rev[--j];
    }
    ssize_t ignored = write(STDERR_FILENO, buf, (size_t)i);
    (void)ignored;
}

static void write_hex_stderr(unsigned long v) {
    static const char hex[] = "0123456789abcdef";
    char buf[18];
    buf[0] = '0';
    buf[1] = 'x';
    for (int i = 0; i < 8; i++) {
        buf[2 + i] = hex[(v >> ((7 - i) * 4)) & 0xFU];
    }
    ssize_t ignored = write(STDERR_FILENO, buf, 10);
    (void)ignored;
}

static void spoticast_sigsys_handler(int sig, siginfo_t *info, void *ctx) {
    (void)ctx;
    write_str_stderr("[spoticast-compat] SIGSYS trapped by seccomp! syscall=");
    if (info) {
        write_uint_stderr((unsigned long)(int)info->si_syscall);
        write_str_stderr(" arch=");
        write_hex_stderr((unsigned long)info->si_arch);
        write_str_stderr(" code=");
        write_uint_stderr((unsigned long)info->si_code);
    } else {
        write_str_stderr("unknown");
    }
    write_str_stderr("\n");

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = SIG_DFL;
    sigemptyset(&sa.sa_mask);
    sigaction(sig, &sa, NULL);
    raise(sig);
}

__attribute__((constructor))
static void spoticast_compat_init(void) {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = spoticast_sigsys_handler;
    sa.sa_flags = SA_SIGINFO;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGSYS, &sa, NULL);

    /* Tie child lifetime to the parent app process (like Spotifast's owned.rs) */
    const char *die_flag = getenv("SPOTICAST_DIE_WITH_PARENT");
    if (die_flag && strcmp(die_flag, "1") == 0) {
        if (prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0) == 0 && getppid() == 1) {
            _exit(1);
        }
    }
}

/*
 * Spoticast LD_PRELOAD compatibility shim for glibc binaries on Android.
 *
 * Android has no /etc/resolv.conf, so glibc's built-in DNS resolver cannot
 * query system DNS directly. This shim intercepts getaddrinfo(), freeaddrinfo()
 * and gethostbyname() and delegates hostname lookups to Kotlin's DnsBridgeServer
 * listening on 127.0.0.1:$SPOTICAST_DNS_PORT (backed by InetAddress.getAllByName).
 */

static int resolve_port(const char *service, int socktype, int protocol) {
    if (!service || !*service) return 0;

    char *end = NULL;
    long p = strtol(service, &end, 10);
    if (end && *end == '\0' && p >= 0 && p <= 65535) {
        return (int)p;
    }

    if (strcasecmp(service, "http") == 0) return 80;
    if (strcasecmp(service, "https") == 0) return 443;
    if (strcasecmp(service, "ws") == 0) return 80;
    if (strcasecmp(service, "wss") == 0) return 443;
    if (strcasecmp(service, "domain") == 0) return 53;
    if (strcasecmp(service, "spotify-connect") == 0) return 4070;

    const char *proto = NULL;
    if (protocol == IPPROTO_TCP || socktype == SOCK_STREAM) proto = "tcp";
    else if (protocol == IPPROTO_UDP || socktype == SOCK_DGRAM) proto = "udp";

    struct servent *se = getservbyname(service, proto);
    if (se) return ntohs((uint16_t)se->s_port);
    return -1;
}

static struct addrinfo *alloc_ai(int family, const void *addr_bytes, int port,
                                 int socktype, int protocol, const char *canon) {
    struct addrinfo *ai = (struct addrinfo *)calloc(1, sizeof(*ai));
    if (!ai) return NULL;

    ai->ai_family = family;
    ai->ai_socktype = socktype ? socktype : SOCK_STREAM;
    ai->ai_protocol = protocol ? protocol :
        ((ai->ai_socktype == SOCK_DGRAM) ? IPPROTO_UDP : IPPROTO_TCP);

    if (family == AF_INET) {
        struct sockaddr_in *sin = (struct sockaddr_in *)calloc(1, sizeof(*sin));
        if (!sin) {
            free(ai);
            return NULL;
        }
        sin->sin_family = AF_INET;
        sin->sin_port = htons((uint16_t)port);
        memcpy(&sin->sin_addr, addr_bytes, sizeof(sin->sin_addr));
        ai->ai_addr = (struct sockaddr *)sin;
        ai->ai_addrlen = sizeof(*sin);
    } else if (family == AF_INET6) {
        struct sockaddr_in6 *sin6 = (struct sockaddr_in6 *)calloc(1, sizeof(*sin6));
        if (!sin6) {
            free(ai);
            return NULL;
        }
        sin6->sin6_family = AF_INET6;
        sin6->sin6_port = htons((uint16_t)port);
        memcpy(&sin6->sin6_addr, addr_bytes, sizeof(sin6->sin6_addr));
        ai->ai_addr = (struct sockaddr *)sin6;
        ai->ai_addrlen = sizeof(*sin6);
    } else {
        free(ai);
        return NULL;
    }

    if (canon) {
        ai->ai_canonname = strdup(canon);
    }
    return ai;
}

static void append_ai(struct addrinfo **head, struct addrinfo **tail, struct addrinfo *node) {
    if (!node) return;
    if (!*head) {
        *head = node;
        *tail = node;
    } else {
        (*tail)->ai_next = node;
        *tail = node;
    }
}

static int get_dns_port(void) {
    const char *env = getenv("SPOTICAST_DNS_PORT");
    if (!env || !*env) return -1;
    int port = atoi(env);
    return (port > 0 && port <= 65535) ? port : -1;
}

static int send_all(int fd, const void *buf, size_t len) {
    const char *p = (const char *)buf;
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = send(fd, p + sent, len - sent, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        sent += (size_t)n;
    }
    return 0;
}

static int query_dns_bridge(const char *node, int req_family, int port,
                            int socktype, int protocol, int want_canon,
                            struct addrinfo **out) {
    int dns_port = get_dns_port();
    if (dns_port < 0) return EAI_AGAIN;

    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return EAI_SYSTEM;

    struct timeval tv;
    tv.tv_sec = 5;
    tv.tv_usec = 0;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons((uint16_t)dns_port);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        close(fd);
        return EAI_AGAIN;
    }

    size_t nlen = strlen(node);
    char *req = (char *)malloc(nlen + 2);
    if (!req) {
        close(fd);
        return EAI_MEMORY;
    }
    memcpy(req, node, nlen);
    req[nlen] = '\n';
    req[nlen + 1] = '\0';

    if (send_all(fd, req, nlen + 1) != 0) {
        free(req);
        close(fd);
        return EAI_AGAIN;
    }
    free(req);

    char resp[8192];
    size_t total = 0;
    while (total < sizeof(resp) - 1) {
        ssize_t n = recv(fd, resp + total, sizeof(resp) - 1 - total, 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
        total += (size_t)n;
        resp[total] = '\0';
        if (strstr(resp, "\n\n") != NULL || (total == 1 && resp[0] == '\n')) {
            break;
        }
    }
    close(fd);
    resp[total] = '\0';

    struct addrinfo *head = NULL;
    struct addrinfo *tail = NULL;
    char *saveptr = NULL;
    char *line = strtok_r(resp, "\r\n", &saveptr);
    while (line) {
        if (line[0] == '4' && line[1] == ' ') {
            struct in_addr a4;
            if ((req_family == AF_UNSPEC || req_family == AF_INET) &&
                inet_pton(AF_INET, line + 2, &a4) == 1) {
                struct addrinfo *ai = alloc_ai(
                    AF_INET, &a4, port, socktype, protocol,
                    (want_canon && !head) ? node : NULL);
                append_ai(&head, &tail, ai);
            }
        } else if (line[0] == '6' && line[1] == ' ') {
            struct in6_addr a6;
            if ((req_family == AF_UNSPEC || req_family == AF_INET6) &&
                inet_pton(AF_INET6, line + 2, &a6) == 1) {
                struct addrinfo *ai = alloc_ai(
                    AF_INET6, &a6, port, socktype, protocol,
                    (want_canon && !head) ? node : NULL);
                append_ai(&head, &tail, ai);
            }
        }
        line = strtok_r(NULL, "\r\n", &saveptr);
    }

    if (!head) {
        return EAI_NONAME;
    }
    *out = head;
    return 0;
}

int getaddrinfo(const char *node, const char *service,
                const struct addrinfo *hints, struct addrinfo **res) {
    if (!res) return EAI_FAIL;
    *res = NULL;

    int req_family = hints ? hints->ai_family : AF_UNSPEC;
    int socktype = hints ? hints->ai_socktype : 0;
    int protocol = hints ? hints->ai_protocol : 0;
    int flags = hints ? hints->ai_flags : 0;
    int want_canon = (flags & AI_CANONNAME) != 0;

    int port = resolve_port(service, socktype, protocol);
    if (port < 0) return EAI_SERVICE;

    if (!node || !*node) {
        struct addrinfo *head = NULL;
        struct addrinfo *tail = NULL;
        if (flags & AI_PASSIVE) {
            if (req_family == AF_UNSPEC || req_family == AF_INET) {
                struct in_addr any4;
                any4.s_addr = htonl(INADDR_ANY);
                append_ai(&head, &tail, alloc_ai(AF_INET, &any4, port, socktype, protocol, NULL));
            }
            if (req_family == AF_UNSPEC || req_family == AF_INET6) {
                append_ai(&head, &tail, alloc_ai(AF_INET6, &in6addr_any, port, socktype, protocol, NULL));
            }
        } else {
            if (req_family == AF_UNSPEC || req_family == AF_INET) {
                struct in_addr lo4;
                lo4.s_addr = htonl(INADDR_LOOPBACK);
                append_ai(&head, &tail, alloc_ai(AF_INET, &lo4, port, socktype, protocol, NULL));
            }
            if (req_family == AF_UNSPEC || req_family == AF_INET6) {
                append_ai(&head, &tail, alloc_ai(AF_INET6, &in6addr_loopback, port, socktype, protocol, NULL));
            }
        }
        if (!head) return EAI_NONAME;
        *res = head;
        return 0;
    }

    /* Numeric IPv4 literal */
    struct in_addr a4;
    if (inet_pton(AF_INET, node, &a4) == 1) {
        if (req_family != AF_UNSPEC && req_family != AF_INET) return EAI_ADDRFAMILY;
        struct addrinfo *ai = alloc_ai(AF_INET, &a4, port, socktype, protocol,
                                       want_canon ? node : NULL);
        if (!ai) return EAI_MEMORY;
        *res = ai;
        return 0;
    }

    /* Numeric IPv6 literal */
    struct in6_addr a6;
    if (inet_pton(AF_INET6, node, &a6) == 1) {
        if (req_family != AF_UNSPEC && req_family != AF_INET6) return EAI_ADDRFAMILY;
        struct addrinfo *ai = alloc_ai(AF_INET6, &a6, port, socktype, protocol,
                                       want_canon ? node : NULL);
        if (!ai) return EAI_MEMORY;
        *res = ai;
        return 0;
    }

    /* localhost fast path */
    if (strcasecmp(node, "localhost") == 0 || strcasecmp(node, "localhost.localdomain") == 0) {
        struct addrinfo *head = NULL;
        struct addrinfo *tail = NULL;
        if (req_family == AF_UNSPEC || req_family == AF_INET) {
            struct in_addr lo4;
            lo4.s_addr = htonl(INADDR_LOOPBACK);
            append_ai(&head, &tail, alloc_ai(AF_INET, &lo4, port, socktype, protocol,
                                             want_canon ? "localhost" : NULL));
        }
        if (req_family == AF_UNSPEC || req_family == AF_INET6) {
            append_ai(&head, &tail, alloc_ai(AF_INET6, &in6addr_loopback, port, socktype, protocol,
                                             (want_canon && !head) ? "localhost" : NULL));
        }
        if (!head) return EAI_NONAME;
        *res = head;
        return 0;
    }

    if (flags & AI_NUMERICHOST) return EAI_NONAME;

    return query_dns_bridge(node, req_family, port, socktype, protocol, want_canon, res);
}

void freeaddrinfo(struct addrinfo *res) {
    while (res) {
        struct addrinfo *next = res->ai_next;
        free(res->ai_addr);
        free(res->ai_canonname);
        free(res);
        res = next;
    }
}

struct hostent *gethostbyname(const char *name) {
    static __thread struct hostent he;
    static __thread char name_buf[256];
    static __thread struct in_addr addrs[16];
    static __thread char *addr_list[17];
    static __thread char *aliases[1] = { NULL };

    if (!name || !*name) {
        h_errno = HOST_NOT_FOUND;
        return NULL;
    }

    struct addrinfo hints;
    memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;

    struct addrinfo *res = NULL;
    if (getaddrinfo(name, NULL, &hints, &res) != 0 || !res) {
        h_errno = HOST_NOT_FOUND;
        return NULL;
    }

    int count = 0;
    for (struct addrinfo *p = res; p && count < 16; p = p->ai_next) {
        if (p->ai_family == AF_INET && p->ai_addr) {
            struct sockaddr_in *sin = (struct sockaddr_in *)p->ai_addr;
            addrs[count] = sin->sin_addr;
            addr_list[count] = (char *)&addrs[count];
            count++;
        }
    }
    freeaddrinfo(res);

    if (count == 0) {
        h_errno = NO_DATA;
        return NULL;
    }
    addr_list[count] = NULL;

    strncpy(name_buf, name, sizeof(name_buf) - 1);
    name_buf[sizeof(name_buf) - 1] = '\0';

    he.h_name = name_buf;
    he.h_aliases = aliases;
    he.h_addrtype = AF_INET;
    he.h_length = (int)sizeof(struct in_addr);
    he.h_addr_list = addr_list;
    return &he;
}

/*
 * Android 13–16 SELinux blocks glibc's NETLINK_ROUTE-based getifaddrs()
 * (EACCES on netlink_route_socket), leaving Soloist's mDNS responder with zero
 * local IPv4 addresses. Intercept getifaddrs()/freeifaddrs() and query the same
 * loopback DnsBridgeServer ("!IFADDRS\n"), which reads active Wi-Fi/Ethernet
 * addresses from Android's ConnectivityManager.getLinkProperties().
 */

static void build_ipv4_mask(int prefix_len, struct in_addr *out) {
    if (prefix_len <= 0) {
        out->s_addr = 0;
    } else if (prefix_len >= 32) {
        out->s_addr = htonl(0xFFFFFFFFU);
    } else {
        out->s_addr = htonl(0xFFFFFFFFU << (32 - prefix_len));
    }
}

static void build_ipv6_mask(int prefix_len, struct in6_addr *out) {
    memset(out, 0, sizeof(*out));
    if (prefix_len < 0) prefix_len = 0;
    if (prefix_len > 128) prefix_len = 128;
    int full_bytes = prefix_len / 8;
    int rem_bits = prefix_len % 8;
    for (int i = 0; i < full_bytes; i++) {
        out->s6_addr[i] = 0xFFU;
    }
    if (rem_bits > 0 && full_bytes < 16) {
        out->s6_addr[full_bytes] = (uint8_t)(0xFFU << (8 - rem_bits));
    }
}

static struct ifaddrs *alloc_ifaddr_v4(const char *ifname, unsigned int flags,
                                       const struct in_addr *ip, int prefix_len) {
    struct ifaddrs *ifa = (struct ifaddrs *)calloc(1, sizeof(*ifa));
    if (!ifa) return NULL;

    ifa->ifa_name = strdup(ifname);
    ifa->ifa_flags = flags;

    struct sockaddr_in *sa = (struct sockaddr_in *)calloc(1, sizeof(*sa));
    struct sockaddr_in *nm = (struct sockaddr_in *)calloc(1, sizeof(*nm));
    if (!ifa->ifa_name || !sa || !nm) {
        free(ifa->ifa_name);
        free(sa);
        free(nm);
        free(ifa);
        return NULL;
    }

    sa->sin_family = AF_INET;
    sa->sin_addr = *ip;
    ifa->ifa_addr = (struct sockaddr *)sa;

    nm->sin_family = AF_INET;
    build_ipv4_mask(prefix_len, &nm->sin_addr);
    ifa->ifa_netmask = (struct sockaddr *)nm;

    if (flags & IFF_BROADCAST) {
        struct sockaddr_in *bc = (struct sockaddr_in *)calloc(1, sizeof(*bc));
        if (bc) {
            bc->sin_family = AF_INET;
            bc->sin_addr.s_addr = (ip->s_addr & nm->sin_addr.s_addr) | (~nm->sin_addr.s_addr);
            ifa->ifa_broadaddr = (struct sockaddr *)bc;
        }
    }

    return ifa;
}

static struct ifaddrs *alloc_ifaddr_v6(const char *ifname, unsigned int flags,
                                       const struct in6_addr *ip6, int prefix_len) {
    struct ifaddrs *ifa = (struct ifaddrs *)calloc(1, sizeof(*ifa));
    if (!ifa) return NULL;

    ifa->ifa_name = strdup(ifname);
    ifa->ifa_flags = flags;

    struct sockaddr_in6 *sa6 = (struct sockaddr_in6 *)calloc(1, sizeof(*sa6));
    struct sockaddr_in6 *nm6 = (struct sockaddr_in6 *)calloc(1, sizeof(*nm6));
    if (!ifa->ifa_name || !sa6 || !nm6) {
        free(ifa->ifa_name);
        free(sa6);
        free(nm6);
        free(ifa);
        return NULL;
    }

    sa6->sin6_family = AF_INET6;
    sa6->sin6_addr = *ip6;
    if (IN6_IS_ADDR_LINKLOCAL(ip6)) {
        sa6->sin6_scope_id = if_nametoindex(ifname);
    }
    ifa->ifa_addr = (struct sockaddr *)sa6;

    nm6->sin6_family = AF_INET6;
    build_ipv6_mask(prefix_len, &nm6->sin6_addr);
    ifa->ifa_netmask = (struct sockaddr *)nm6;
    ifa->ifa_broadaddr = NULL;

    return ifa;
}

static void append_ifaddr(struct ifaddrs **head, struct ifaddrs **tail, struct ifaddrs *node) {
    if (!node) return;
    if (!*head) {
        *head = node;
        *tail = node;
    } else {
        (*tail)->ifa_next = node;
        *tail = node;
    }
}

void freeifaddrs(struct ifaddrs *ifa) {
    while (ifa) {
        struct ifaddrs *next = ifa->ifa_next;
        free(ifa->ifa_name);
        free(ifa->ifa_addr);
        free(ifa->ifa_netmask);
        free(ifa->ifa_broadaddr);
        free(ifa);
        ifa = next;
    }
}

int getifaddrs(struct ifaddrs **ifap) {
    if (!ifap) {
        errno = EINVAL;
        return -1;
    }
    *ifap = NULL;

    struct ifaddrs *head = NULL;
    struct ifaddrs *tail = NULL;

    int dns_port = get_dns_port();
    if (dns_port > 0) {
        int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (fd >= 0) {
            struct timeval tv;
            tv.tv_sec = 4;
            tv.tv_usec = 0;
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
            setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

            struct sockaddr_in addr;
            memset(&addr, 0, sizeof(addr));
            addr.sin_family = AF_INET;
            addr.sin_port = htons((uint16_t)dns_port);
            addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

            if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) == 0 &&
                send_all(fd, "!IFADDRS\n", 9) == 0) {
                char resp[16384];
                size_t total = 0;
                while (total < sizeof(resp) - 1) {
                    ssize_t n = recv(fd, resp + total, sizeof(resp) - 1 - total, 0);
                    if (n < 0) {
                        if (errno == EINTR) continue;
                        break;
                    }
                    if (n == 0) break;
                    total += (size_t)n;
                    resp[total] = '\0';
                    if (strstr(resp, "\n\n") != NULL || (total == 1 && resp[0] == '\n')) {
                        break;
                    }
                }
                resp[total] = '\0';

                char *saveptr = NULL;
                char *line = strtok_r(resp, "\r\n", &saveptr);
                while (line) {
                    char ver = 0;
                    char ifname[64];
                    char kind[16];
                    char ipstr[64];
                    int prefix = 0;
                    if (sscanf(line, "%c %63s %15s %63s %d", &ver, ifname, kind, ipstr, &prefix) == 5) {
                        unsigned int flags = (strcmp(kind, "lo") == 0)
                            ? (IFF_UP | IFF_RUNNING | IFF_LOOPBACK)
                            : (IFF_UP | IFF_RUNNING | IFF_BROADCAST | IFF_MULTICAST);
                        if (ver == '4') {
                            struct in_addr a4;
                            if (inet_pton(AF_INET, ipstr, &a4) == 1) {
                                append_ifaddr(&head, &tail, alloc_ifaddr_v4(ifname, flags, &a4, prefix));
                            }
                        } else if (ver == '6') {
                            struct in6_addr a6;
                            if (inet_pton(AF_INET6, ipstr, &a6) == 1) {
                                append_ifaddr(&head, &tail, alloc_ifaddr_v6(ifname, flags, &a6, prefix));
                            }
                        }
                    }
                    line = strtok_r(NULL, "\r\n", &saveptr);
                }
            }
            close(fd);
        }
    }

    if (!head) {
        struct in_addr lo4;
        lo4.s_addr = htonl(INADDR_LOOPBACK);
        append_ifaddr(&head, &tail, alloc_ifaddr_v4("lo", IFF_UP | IFF_RUNNING | IFF_LOOPBACK, &lo4, 8));
    }

    *ifap = head;
    return 0;
}
