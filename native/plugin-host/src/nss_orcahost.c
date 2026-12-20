/*
 * libnss_orcahost.so.2: a glibc NSS "hosts" module for the guest sysroot.
 * nsswitch.conf: "hosts: files orcahost".
 *
 * Every lookup goes to plugin-host's orca_host_resolve(), which asks the app
 * over the plugin-host protocol (see orca_host_resolve.h). Outside plugin-host
 * the module reports UNAVAIL, so nothing else in the guest can resolve names
 * behind the app's back.
 */

#define _GNU_SOURCE
#include "orca_host_resolve.h"

#include <arpa/inet.h>
#include <dlfcn.h>
#include <errno.h>
#include <netdb.h>
#include <nss.h>
#include <stdint.h>
#include <string.h>
#include <sys/socket.h>

static orca_host_resolve_fn lookup_function(void)
{
    static orca_host_resolve_fn fn;
    static int resolved;
    if (!__atomic_load_n(&resolved, __ATOMIC_ACQUIRE)) {
        void *symbol = dlsym(RTLD_DEFAULT, "orca_host_resolve");
        orca_host_resolve_fn found;
        memcpy(&found, &symbol, sizeof found);
        __atomic_store_n(&fn, found, __ATOMIC_RELAXED);
        __atomic_store_n(&resolved, 1, __ATOMIC_RELEASE);
    }
    return __atomic_load_n(&fn, __ATOMIC_RELAXED);
}

static enum nss_status query(const char *name, struct orca_host_addr *addrs, int *count,
                             int *errnop, int *herrnop)
{
    orca_host_resolve_fn fn = lookup_function();
    *count = 0;
    if (fn == NULL) {
        *errnop = ENOENT;
        *herrnop = NO_RECOVERY;
        return NSS_STATUS_UNAVAIL;
    }
    switch (fn(name, addrs, ORCA_HOST_RESOLVE_MAX, count)) {
    case ORCA_HOST_RESOLVE_OK:
        if (*count > 0)
            return NSS_STATUS_SUCCESS;
        *errnop = ENOENT;
        *herrnop = NO_DATA;
        return NSS_STATUS_NOTFOUND;
    case ORCA_HOST_RESOLVE_NOTFOUND:
        *errnop = ENOENT;
        *herrnop = HOST_NOT_FOUND;
        return NSS_STATUS_NOTFOUND;
    case ORCA_HOST_RESOLVE_TRYAGAIN:
        *errnop = EAGAIN;
        *herrnop = TRY_AGAIN;
        return NSS_STATUS_TRYAGAIN;
    default:
        *errnop = ENOENT;
        *herrnop = NO_RECOVERY;
        return NSS_STATUS_UNAVAIL;
    }
}

static int address_length(int family) { return family == AF_INET ? 4 : 16; }

static enum nss_status out_of_space(int *errnop, int *herrnop)
{
    *errnop = ERANGE;
    *herrnop = NETDB_INTERNAL;
    return NSS_STATUS_TRYAGAIN;
}

/* Used by getaddrinfo(). Follows glibc's nss_files: *pat may already point to
 * a tuple supplied by the caller; further tuples come from the buffer. */
enum nss_status _nss_orcahost_gethostbyname4_r(const char *name, struct gaih_addrtuple **pat,
                                               char *buffer, size_t buflen, int *errnop,
                                               int *herrnop, int32_t *ttlp)
{
    struct orca_host_addr addrs[ORCA_HOST_RESOLVE_MAX];
    int n = 0;
    enum nss_status status = query(name, addrs, &n, errnop, herrnop);
    if (status != NSS_STATUS_SUCCESS)
        return status;

    size_t name_len = strlen(name) + 1;
    if (buflen < name_len)
        return out_of_space(errnop, herrnop);
    char *name_copy = buffer;
    memcpy(name_copy, name, name_len);
    buffer += name_len;
    buflen -= name_len;

    struct gaih_addrtuple **link = pat;
    for (int i = 0; i < n; ++i) {
        struct gaih_addrtuple *t = *link;
        if (t == NULL) {
            uintptr_t pad = (-(uintptr_t)buffer) % __alignof__(struct gaih_addrtuple);
            if (buflen < pad + sizeof *t)
                return out_of_space(errnop, herrnop);
            buffer += pad;
            t = (struct gaih_addrtuple *)buffer;
            buffer += sizeof *t;
            buflen -= pad + sizeof *t;
            *link = t;
        }
        t->next = NULL;
        t->name = i == 0 ? name_copy : NULL;
        t->family = addrs[i].family;
        memset(t->addr, 0, sizeof t->addr);
        memcpy(t->addr, addrs[i].addr, (size_t)address_length(addrs[i].family));
        t->scopeid = 0;
        link = &t->next;
    }
    if (ttlp != NULL)
        *ttlp = 0;
    return NSS_STATUS_SUCCESS;
}

enum nss_status _nss_orcahost_gethostbyname3_r(const char *name, int af, struct hostent *result,
                                               char *buffer, size_t buflen, int *errnop,
                                               int *herrnop, int32_t *ttlp, char **canonp)
{
    if (af != AF_INET && af != AF_INET6) {
        *errnop = EAFNOSUPPORT;
        *herrnop = NO_DATA;
        return NSS_STATUS_UNAVAIL;
    }
    struct orca_host_addr addrs[ORCA_HOST_RESOLVE_MAX];
    int n = 0;
    enum nss_status status = query(name, addrs, &n, errnop, herrnop);
    if (status != NSS_STATUS_SUCCESS)
        return status;

    int matching = 0;
    for (int i = 0; i < n; ++i)
        matching += addrs[i].family == af;
    if (matching == 0) {
        *errnop = ENOENT;
        *herrnop = NO_DATA;
        return NSS_STATUS_NOTFOUND;
    }

    size_t alen = (size_t)address_length(af);
    size_t name_len = strlen(name) + 1;
    uintptr_t pad = (-(uintptr_t)buffer) % __alignof__(char *);
    size_t needed = pad + (size_t)(matching + 1) * sizeof(char *) + sizeof(char *)
                    + (size_t)matching * alen + name_len;
    if (buflen < needed)
        return out_of_space(errnop, herrnop);

    buffer += pad;
    char **addr_list = (char **)buffer;
    buffer += (size_t)(matching + 1) * sizeof(char *);
    char **aliases = (char **)buffer;
    buffer += sizeof(char *);
    aliases[0] = NULL;
    int j = 0;
    for (int i = 0; i < n; ++i) {
        if (addrs[i].family != af)
            continue;
        memcpy(buffer, addrs[i].addr, alen);
        addr_list[j++] = buffer;
        buffer += alen;
    }
    addr_list[j] = NULL;
    memcpy(buffer, name, name_len);

    result->h_name = buffer;
    result->h_aliases = aliases;
    result->h_addrtype = af;
    result->h_length = (int)alen;
    result->h_addr_list = addr_list;
    if (canonp != NULL)
        *canonp = result->h_name;
    if (ttlp != NULL)
        *ttlp = 0;
    return NSS_STATUS_SUCCESS;
}

enum nss_status _nss_orcahost_gethostbyname2_r(const char *name, int af, struct hostent *result,
                                               char *buffer, size_t buflen, int *errnop,
                                               int *herrnop)
{
    return _nss_orcahost_gethostbyname3_r(name, af, result, buffer, buflen, errnop, herrnop, NULL,
                                          NULL);
}

enum nss_status _nss_orcahost_gethostbyname_r(const char *name, struct hostent *result,
                                              char *buffer, size_t buflen, int *errnop,
                                              int *herrnop)
{
    return _nss_orcahost_gethostbyname3_r(name, AF_INET, result, buffer, buflen, errnop, herrnop,
                                          NULL, NULL);
}
