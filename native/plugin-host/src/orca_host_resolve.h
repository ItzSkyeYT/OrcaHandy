#ifndef ORCA_HOST_RESOLVE_H
#define ORCA_HOST_RESOLVE_H

/*
 * Name resolution through the app, shared by plugin-host and the glibc NSS
 * module libnss_orcahost.so.2 (hosts: files orcahost).
 *
 * plugin-host exports orca_host_resolve(). The NSS module finds it with
 * dlsym(RTLD_DEFAULT, ...), so lookups made anywhere in the guest process,
 * including inside Bambu's plugin, go to the app as a `dns_query` event and
 * come back as a `dns_answer` request. On Android the app answers with the
 * system resolver, which honours Private DNS.
 */

#ifdef __cplusplus
extern "C" {
#endif

#define ORCA_HOST_RESOLVE_OK 0
#define ORCA_HOST_RESOLVE_NOTFOUND 1
#define ORCA_HOST_RESOLVE_TRYAGAIN 2
#define ORCA_HOST_RESOLVE_UNAVAIL 3

#define ORCA_HOST_RESOLVE_MAX 16

struct orca_host_addr {
    int family; /* AF_INET or AF_INET6 */
    unsigned char addr[16];
};

typedef int (*orca_host_resolve_fn)(const char *name, struct orca_host_addr *out, int max_out,
                                    int *count);

#ifdef __cplusplus
}
#endif

#endif /* ORCA_HOST_RESOLVE_H */
