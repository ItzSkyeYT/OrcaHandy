#pragma once

// Types of the Bambu network plugin entry points that plugin-host calls.
//
// The plugin exports C-linkage symbols (`bambu_network_*`) whose parameters
// are C++ standard-library types, so plugin-host must be C++ built against
// libstdc++ with the new string ABI, exactly like the plugin.
//
// Written from the signatures documented in open-bamboo-networking's research
// notes (research/08.01-initialization.md, 08.02-callbacks.md,
// 08.04-lan.md, 08.13-tracking.md) and cross-checked with OrcaSlicer's
// src/slic3r/Utils/BBLNetworkPlugin.hpp. Only the calls plugin-host makes are
// listed; add one here only together with a test in tests/fake_plugin.cpp.

#include <functional>
#include <map>
#include <string>
#include <vector>

#if !defined(_GLIBCXX_USE_CXX11_ABI) || _GLIBCXX_USE_CXX11_ABI != 1
#error "plugin-host must use libstdc++'s new string ABI, like the plugin"
#endif

namespace bbl {

using OnServerConnectedFn = std::function<void(int return_code, int reason_code)>;
using OnHttpErrorFn = std::function<void(unsigned http_code, std::string http_body)>;
using GetCountryCodeFn = std::function<std::string()>;

using fn_get_version = std::string (*)();
using fn_create_agent = void *(*)(std::string log_dir);
using fn_init_log = int (*)(void *agent);
using fn_set_config_dir = int (*)(void *agent, std::string config_dir);
using fn_set_cert_file = int (*)(void *agent, std::string folder, std::string filename);
using fn_set_country_code = int (*)(void *agent, std::string country_code);
using fn_start = int (*)(void *agent);
using fn_update_cert = int (*)(void *agent);
using fn_set_on_server_connected_fn = int (*)(void *agent, OnServerConnectedFn fn);
using fn_set_on_http_error_fn = int (*)(void *agent, OnHttpErrorFn fn);
using fn_set_get_country_code_fn = int (*)(void *agent, GetCountryCodeFn fn);
using fn_track_enable = int (*)(void *agent, bool enable);
using fn_track_remove_files = int (*)(void *agent);
using fn_set_extra_http_header = int (*)(void *agent, std::map<std::string, std::string> headers);

// Gate G4: login, cloud MQTT, printers, signed commands. Checked against
// open-bamboo-networking's tools/abi_snapshot/v02.03.00/NetworkAgent.hpp and
// bambu_networking.hpp (the 02.03.00 ABI of the plugin we run).
using OnPrinterConnectedFn = std::function<void(std::string topic_str)>;
using OnMessageFn = std::function<void(std::string dev_id, std::string msg)>;
using GetSubscribeFailureFn = std::function<void(std::string topic)>;

using fn_set_on_printer_connected_fn = int (*)(void *agent, OnPrinterConnectedFn fn);
using fn_set_on_message_fn = int (*)(void *agent, OnMessageFn fn);
using fn_set_on_subscribe_failure_fn = int (*)(void *agent, GetSubscribeFailureFn fn);
using fn_get_my_token = int (*)(void *agent, std::string ticket, unsigned int *http_code, std::string *http_body);
// A one-time ticket for opening MakerWorld signed in (OrcaSlicer's GUI_App::open_makerworld... uses it the same way).
using fn_request_bind_ticket = int (*)(void *agent, std::string *ticket);
using fn_get_my_profile = int (*)(void *agent, std::string token, unsigned int *http_code, std::string *http_body);
using fn_change_user = int (*)(void *agent, std::string user_info);
using fn_is_user_login = bool (*)(void *agent);
using fn_get_user_nickanme = std::string (*)(void *agent); // sic, as exported
using fn_user_logout = int (*)(void *agent, bool request); // request: also revoke the session at Bambu
using fn_get_user_avatar = std::string (*)(void *agent);
using fn_modify_printer_name = int (*)(void *agent, std::string dev_id, std::string dev_name);
// dev_id here is "<serial>|<firmware>|<protocols>"; the callback gets a bambu:/// address or an error text.
using fn_get_camera_url = int (*)(void *agent, std::string dev_id, std::function<void(std::string)> callback);
using fn_connect_server = int (*)(void *agent);
using fn_get_user_print_info = int (*)(void *agent, unsigned int *http_code, std::string *http_body);
// Bambu Studio's TaskQueryParams (slic3r/Utils/bambu_networking.hpp), passed by value: the
// account's print history, as Bambu Handy lists it.
struct TaskQueryParams {
    std::string dev_id;
    int status = 0;
    int offset = 0;
    int limit = 20;
};
using fn_get_user_tasks = int (*)(void *agent, TaskQueryParams params, std::string *http_body);
using fn_set_user_selected_machine = int (*)(void *agent, std::string dev_id);
using fn_add_subscribe = int (*)(void *agent, std::vector<std::string> dev_list);
using fn_start_subscribe = int (*)(void *agent, std::string module);
using fn_send_message = int (*)(void *agent, std::string dev_id, std::string json_str, int qos, int flag);
using fn_install_device_cert = void (*)(void *agent, std::string dev_id, bool lan_only); // returns void

// Printing a file already on the printer, as Bambu Studio does from its file browser ("from_sdcard_view"):
// OrcaSlicer 2.5.3's PrintParams_0203, field for field (the 02.03.00 plugin's layout), passed by value.
struct PrintParams0203 {
    std::string dev_id;
    std::string task_name;
    std::string project_name;
    std::string preset_name;
    std::string filename;
    std::string config_filename;
    int plate_index;
    std::string ftp_folder;
    std::string ftp_file;
    std::string ftp_file_md5;
    std::string nozzle_mapping;
    std::string ams_mapping;
    std::string ams_mapping2;
    std::string ams_mapping_info;
    std::string nozzles_info;
    std::string connection_type;
    std::string comments;
    int origin_profile_id = 0;
    int stl_design_id = 0;
    std::string origin_model_id;
    std::string print_type;
    std::string dst_file;
    std::string dev_name;
    std::string dev_ip;
    bool use_ssl_for_ftp;
    bool use_ssl_for_mqtt;
    std::string username;
    std::string password;
    bool task_bed_leveling;
    bool task_flow_cali;
    bool task_vibration_cali;
    bool task_layer_inspect;
    bool task_record_timelapse;
    bool task_use_ams;
    std::string task_bed_type;
    std::string extra_options;
    int auto_bed_leveling{0};
    int auto_flow_cali{0};
    int auto_offset_cali{0};
    bool task_ext_change_assist;
    bool try_emmc_print;
};
using OnUpdateStatusFn = std::function<void(int status, int code, std::string msg)>;
using WasCancelledFn = std::function<bool()>;
using fn_start_sdcard_print = int (*)(void *agent, PrintParams0203 params, OnUpdateStatusFn update_fn, WasCancelledFn cancel_fn);
// Bambu Studio's cloud print of a file on the computer (here: the phone): the plugin uploads it to Bambu Cloud and the
// printer fetches it (OrcaSlicer's func_start_print_0203; PrintJob's "send with cloud").
using OnWaitFn = std::function<bool(int status, std::string job_info)>;
using fn_start_print = int (*)(void *agent, PrintParams0203 params, OnUpdateStatusFn update_fn, WasCancelledFn cancel_fn, OnWaitFn wait_fn);

// The plugin's own local-network session to one printer (Bambu Studio's LAN path), checked against
// the same 02.03.00 snapshot. Commands sent through it are signed like the cloud ones.
// Local connect status: 0 connected, 1 failed, 2 lost.
using OnLocalConnectedFn = std::function<void(int status, std::string dev_id, std::string msg)>;
using fn_set_on_local_connect_fn = int (*)(void *agent, OnLocalConnectedFn fn);
using fn_set_on_local_message_fn = int (*)(void *agent, OnMessageFn fn);
using fn_connect_printer = int (*)(void *agent, std::string dev_id, std::string dev_ip, std::string username,
                                   std::string password, bool use_ssl);
using fn_disconnect_printer = int (*)(void *agent);
using fn_send_message_to_printer = int (*)(void *agent, std::string dev_id, std::string json_str, int qos, int flag);

} // namespace bbl
