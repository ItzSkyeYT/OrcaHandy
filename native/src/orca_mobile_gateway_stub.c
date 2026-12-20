#include "orca_mobile_gateway.h"

#include <stdlib.h>

struct orca_mobile_gateway {
    orca_mobile_gateway_callbacks_t callbacks;
    int started;
};

orca_mobile_gateway_t *orca_mobile_gateway_create(
    const char *state_dir_utf8,
    orca_mobile_gateway_callbacks_t callbacks) {
    if (state_dir_utf8 == NULL) {
        return NULL;
    }

    orca_mobile_gateway_t *gateway = calloc(1, sizeof(*gateway));
    if (gateway != NULL) {
        gateway->callbacks = callbacks;
    }
    return gateway;
}

void orca_mobile_gateway_destroy(orca_mobile_gateway_t *gateway) {
    free(gateway);
}

int orca_mobile_gateway_start(orca_mobile_gateway_t *gateway) {
    if (gateway == NULL) {
        return -1;
    }
    gateway->started = 1;
    return 0;
}

int orca_mobile_gateway_stop(orca_mobile_gateway_t *gateway) {
    if (gateway == NULL) {
        return -1;
    }
    gateway->started = 0;
    return 0;
}

int orca_mobile_gateway_send(
    orca_mobile_gateway_t *gateway,
    const char *request_utf8,
    size_t request_length) {
    (void)request_utf8;
    (void)request_length;
    if (gateway == NULL || !gateway->started) {
        return -1;
    }
    /* -2 is intentionally distinct from transport errors: no adapter exists yet. */
    return -2;
}
