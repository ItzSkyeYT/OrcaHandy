/* SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * Stands in for OpenSSL's <openssl/md5.h> in the Android engine. libslic3r uses OpenSSL only for MD5
 * (file checksums in utils.cpp and bbs_3mf.cpp), so the engine carries this small RFC 1321 MD5 instead
 * of a cross-compiled OpenSSL. Only the calls libslic3r makes. (OrcaMicro does the same.)
 */
#ifndef ORCAHANDY_OPENSSL_MD5_H
#define ORCAHANDY_OPENSSL_MD5_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MD5_DIGEST_LENGTH 16
#define MD5_CBLOCK 64

typedef struct MD5state_st {
    uint32_t state[4];
    uint64_t length;
    unsigned char buffer[MD5_CBLOCK];
    size_t used;
} MD5_CTX;

int MD5_Init(MD5_CTX *ctx);
int MD5_Update(MD5_CTX *ctx, const void *data, size_t len);
int MD5_Final(unsigned char *md, MD5_CTX *ctx);
unsigned char *MD5(const unsigned char *data, size_t len, unsigned char *md);

#ifdef __cplusplus
}
#endif
#endif
