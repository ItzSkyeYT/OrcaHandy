#ifndef ORCA_MOBILE_GATEWAY_H
#define ORCA_MOBILE_GATEWAY_H

/*
 * Stable native seam for the Android adapter.
 *
 * This is intentionally a small JSON-envelope bridge. It is not the Bambu
 * protocol and does not expose the upstream library's ABI to the app. A later
 * implementation may wrap open-bamboo-networking behind this interface.
 */

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ORCA_MOBILE_GATEWAY_API_VERSION 1

typedef struct orca_mobile_gateway orca_mobile_gateway_t;

typedef void (*orca_mobile_gateway_message_fn)(
    void *context,
    const char *message_utf8,
    size_t message_length);

typedef void (*orca_mobile_gateway_log_fn)(
    void *context,
    int level,
    const char *message_utf8,
    size_t message_length);

typedef struct orca_mobile_gateway_callbacks {
    void *context;
    orca_mobile_gateway_message_fn on_message;
    orca_mobile_gateway_log_fn on_log;
} orca_mobile_gateway_callbacks_t;

/* state_dir is adapter-owned application state, never a caller-provided secret. */
orca_mobile_gateway_t *orca_mobile_gateway_create(
    const char *state_dir_utf8,
    orca_mobile_gateway_callbacks_t callbacks);

void orca_mobile_gateway_destroy(orca_mobile_gateway_t *gateway);

int orca_mobile_gateway_start(orca_mobile_gateway_t *gateway);
int orca_mobile_gateway_stop(orca_mobile_gateway_t *gateway);

/* Sends one validated v1 request envelope. Returns 0 when queued. */
int orca_mobile_gateway_send(
    orca_mobile_gateway_t *gateway,
    const char *request_utf8,
    size_t request_length);

#ifdef __cplusplus
}
#endif

#endif /* ORCA_MOBILE_GATEWAY_H */
