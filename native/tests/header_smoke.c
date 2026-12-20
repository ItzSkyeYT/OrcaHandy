#include "orca_mobile_gateway.h"

static void on_message(void *context, const char *message, size_t length) {
    (void)context;
    (void)message;
    (void)length;
}

static void on_log(void *context, int level, const char *message, size_t length) {
    (void)context;
    (void)level;
    (void)message;
    (void)length;
}

int main(void) {
    orca_mobile_gateway_callbacks_t callbacks = {
        .context = 0,
        .on_message = on_message,
        .on_log = on_log,
    };
    if (ORCA_MOBILE_GATEWAY_API_VERSION != 1) {
        return 1;
    }

    orca_mobile_gateway_t *gateway = orca_mobile_gateway_create("test-state", callbacks);
    if (gateway == 0 || orca_mobile_gateway_start(gateway) != 0) {
        orca_mobile_gateway_destroy(gateway);
        return 2;
    }
    if (orca_mobile_gateway_send(gateway, "{}", 2) != -2) {
        orca_mobile_gateway_destroy(gateway);
        return 3;
    }
    if (orca_mobile_gateway_stop(gateway) != 0) {
        orca_mobile_gateway_destroy(gateway);
        return 4;
    }
    orca_mobile_gateway_destroy(gateway);
    return 0;
}
