// A stand-in for libbambu_networking.so with the same entry points and C++
// signatures that plugin-host uses. It lets the protocol be tested without
// Bambu's binary or network. Every call is appended to the file named by
// FAKE_PLUGIN_CALL_LOG, one line each.

#include "../src/bambu_abi.hpp"

#include <arpa/inet.h>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <dlfcn.h>
#include <fstream>
#include <netdb.h>
#include <nss.h>
#include <string>
#include <sys/socket.h>
#include <thread>

namespace {

struct Agent {
    bbl::OnServerConnectedFn server_connected;
    bbl::OnHttpErrorFn http_error;
    bbl::GetCountryCodeFn country_code;
    bbl::OnPrinterConnectedFn printer_connected;
    bbl::OnMessageFn message;
    bbl::GetSubscribeFailureFn subscribe_failure;
    bool logged_in = false;
    bbl::OnLocalConnectedFn local_connect;
    bbl::OnMessageFn local_message;
};

// Delivers a callback from a plugin thread a moment later, like MQTT would.
template <class F> void later(F f)
{
    std::thread([f] {
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
        f();
    }).detach();
}

void log_call(const std::string &line)
{
    const char *path = std::getenv("FAKE_PLUGIN_CALL_LOG");
    if (path == nullptr || *path == '\0')
        return;
    std::ofstream out(path, std::ios::app);
    out << line << '\n';
}

Agent *as_agent(void *agent) { return static_cast<Agent *>(agent); }

// Resolves names through libnss_orcahost.so.2 (path in FAKE_PLUGIN_NSS) on
// the calling thread, the way a real plugin's synchronous lookup would, and
// logs what came back.
void resolve_through_nss()
{
    const char *path = std::getenv("FAKE_PLUGIN_NSS");
    if (path == nullptr || *path == '\0')
        return;
    void *module = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (module == nullptr) {
        log_call(std::string("nss dlopen failed: ") + dlerror());
        return;
    }
    using fn4 = nss_status (*)(const char *, gaih_addrtuple **, char *, size_t, int *, int *, int32_t *);
    using fn3 = nss_status (*)(const char *, int, hostent *, char *, size_t, int *, int *, int32_t *, char **);
    auto by4 = reinterpret_cast<fn4>(dlsym(module, "_nss_orcahost_gethostbyname4_r"));
    auto by3 = reinterpret_cast<fn3>(dlsym(module, "_nss_orcahost_gethostbyname3_r"));
    if (by4 == nullptr || by3 == nullptr) {
        log_call("nss symbols missing");
        return;
    }

    char buffer[1024];
    int err = 0, herr = 0;
    gaih_addrtuple *tuples = nullptr;
    nss_status st = by4("fake.example.test", &tuples, buffer, sizeof buffer, &err, &herr, nullptr);
    std::string line = "nss4 fake.example.test status=" + std::to_string(int(st));
    for (gaih_addrtuple *t = tuples; st == NSS_STATUS_SUCCESS && t != nullptr; t = t->next) {
        char text[INET6_ADDRSTRLEN];
        inet_ntop(t->family, t->addr, text, sizeof text);
        line += std::string(" ") + text;
    }
    log_call(line);

    hostent h {};
    st = by3("fake.example.test", AF_INET, &h, buffer, sizeof buffer, &err, &herr, nullptr, nullptr);
    line = "nss3 fake.example.test AF_INET status=" + std::to_string(int(st));
    for (char **a = st == NSS_STATUS_SUCCESS ? h.h_addr_list : nullptr; a != nullptr && *a != nullptr; ++a) {
        char text[INET_ADDRSTRLEN];
        inet_ntop(AF_INET, *a, text, sizeof text);
        line += std::string(" ") + text;
    }
    log_call(line);

    tuples = nullptr;
    st = by4("missing.example.test", &tuples, buffer, sizeof buffer, &err, &herr, nullptr);
    log_call("nss4 missing.example.test status=" + std::to_string(int(st)) + " herrno="
             + std::to_string(herr));
}

} // namespace

extern "C" {

std::string bambu_network_get_version()
{
    // The real plugin prints to stdout too; plugin-host must keep its
    // protocol stream clean of this.
    std::puts("fake plugin noise on stdout");
    std::fflush(stdout);
    log_call("get_version");
    return "02.03.00.99";
}

void *bambu_network_create_agent(std::string log_dir)
{
    log_call("create_agent " + log_dir);
    return new Agent();
}

int bambu_network_set_config_dir(void *, std::string config_dir)
{
    log_call("set_config_dir " + config_dir);
    return 0;
}

int bambu_network_init_log(void *)
{
    log_call("init_log");
    return 0;
}

int bambu_network_set_cert_file(void *, std::string folder, std::string filename)
{
    log_call("set_cert_file " + folder + " " + filename);
    return 0;
}

int bambu_network_set_on_server_connected_fn(void *agent, bbl::OnServerConnectedFn fn)
{
    as_agent(agent)->server_connected = std::move(fn);
    log_call("set_on_server_connected_fn");
    return 0;
}

int bambu_network_set_on_http_error_fn(void *agent, bbl::OnHttpErrorFn fn)
{
    as_agent(agent)->http_error = std::move(fn);
    log_call("set_on_http_error_fn");
    return 0;
}

int bambu_network_set_get_country_code_fn(void *agent, bbl::GetCountryCodeFn fn)
{
    as_agent(agent)->country_code = std::move(fn);
    log_call("set_get_country_code_fn " + as_agent(agent)->country_code());
    return 0;
}

int bambu_network_set_country_code(void *, std::string country_code)
{
    log_call("set_country_code " + country_code);
    return 0;
}

int bambu_network_track_enable(void *, bool enable)
{
    log_call(std::string("track_enable ") + (enable ? "true" : "false"));
    return 0;
}

int bambu_network_track_remove_files(void *)
{
    log_call("track_remove_files");
    return 0;
}

int bambu_network_set_extra_http_header(void *, std::map<std::string, std::string> headers)
{
    for (const auto &kv : headers)
        log_call("header " + kv.first + "=" + kv.second);
    return 0;
}

int bambu_network_start(void *agent)
{
    log_call("start");
    // Callbacks come from plugin threads in the real plugin.
    std::thread([agent] {
        if (as_agent(agent)->server_connected)
            as_agent(agent)->server_connected(0, 7);
    }).join();
    return 0;
}

// ---- G4: login, cloud, printers, signed commands --------------------------
// Secret-looking values are planted where real secrets would be, so the
// selftest can prove plugin-host never forwards them.

int bambu_network_set_on_printer_connected_fn(void *agent, bbl::OnPrinterConnectedFn fn)
{
    as_agent(agent)->printer_connected = std::move(fn);
    log_call("set_on_printer_connected_fn");
    return 0;
}

int bambu_network_set_on_message_fn(void *agent, bbl::OnMessageFn fn)
{
    as_agent(agent)->message = std::move(fn);
    log_call("set_on_message_fn");
    return 0;
}

int bambu_network_set_on_subscribe_failure_fn(void *agent, bbl::GetSubscribeFailureFn fn)
{
    as_agent(agent)->subscribe_failure = std::move(fn);
    log_call("set_on_subscribe_failure_fn");
    return 0;
}

int bambu_network_get_my_token(void *, std::string ticket, unsigned int *http_code, std::string *http_body)
{
    log_call("get_my_token");
    if (ticket != "GOODTICKET") {
        *http_code = 400;
        *http_body = R"({"error":"SECRET-ERROR-BODY"})";
        return -1;
    }
    *http_code = 200;
    *http_body = R"({"accessToken":"SECRET-ACCESS","refreshToken":"SECRET-REFRESH","expiresIn":31536000,"refreshExpiresIn":31536000})";
    return 0;
}

int bambu_network_get_my_profile(void *, std::string token, unsigned int *http_code, std::string *http_body)
{
    log_call(std::string("get_my_profile token_ok=") + (token == "SECRET-ACCESS" ? "1" : "0"));
    *http_code = 200;
    *http_body = R"({"uidStr":"4242","name":"fake-user","account":"fake@example.test","avatar":""})";
    return token == "SECRET-ACCESS" ? 0 : -1;
}

int bambu_network_change_user(void *agent, std::string user_info)
{
    bool ok = user_info.find("\"token\":\"SECRET-ACCESS\"") != std::string::npos
              && user_info.find("\"refresh_token\":\"SECRET-REFRESH\"") != std::string::npos
              && user_info.find("\"uid\":\"4242\"") != std::string::npos;
    as_agent(agent)->logged_in = ok;
    log_call(std::string("change_user ok=") + (ok ? "1" : "0"));
    return ok ? 0 : -1;
}

bool bambu_network_is_user_login(void *agent) { return as_agent(agent)->logged_in; }

int bambu_network_user_logout(void *agent, bool request)
{
    log_call(std::string("user_logout request=") + (request ? "1" : "0"));
    as_agent(agent)->logged_in = false;
    return 0;
}

std::string bambu_network_get_user_nickanme(void *agent)
{
    return as_agent(agent)->logged_in ? "fake-user" : "";
}

std::string bambu_network_get_user_avatar(void *agent)
{
    return as_agent(agent)->logged_in ? "https://example.test/avatar/fake-user.png" : "";
}

// The camera address the cloud would hand out; the planted secrets must never leave plugin-host.
int bambu_network_get_camera_url(void *agent, std::string dev_id, std::function<void(std::string)> callback)
{
    log_call("get_camera_url " + dev_id);
    bool known = dev_id.rfind("FAKESERIAL0001|", 0) == 0;
    later([callback, known] {
        callback(known ? "bambu:///tutk?uid=FAKEUID&authkey=SECRET-AUTHKEY&passwd=SECRET-PASSWD&region=us"
                       : "The device cannot handle more conversations [1]");
    });
    (void)agent;
    return 0;
}

int bambu_network_modify_printer_name(void *, std::string dev_id, std::string dev_name)
{
    log_call("modify_printer_name " + dev_id + " " + dev_name);
    return 0;
}

int bambu_network_connect_server(void *agent)
{
    log_call("connect_server");
    later([agent] { as_agent(agent)->server_connected(0, 0); });
    return 0;
}

int bambu_network_get_user_print_info(void *, unsigned int *http_code, std::string *http_body)
{
    log_call("get_user_print_info");
    *http_code = 200;
    *http_body = R"({"message":"success","devices":[{"dev_id":"FAKESERIAL0001","dev_name":"Fake P2S",)"
                 R"("dev_online":true,"dev_model_name":"N7","dev_product_name":"P2S","print_status":"IDLE",)"
                 R"("dev_access_code":"SECRET-ACCESS-CODE"}]})";
    return 0;
}

int bambu_network_request_bind_ticket(void *, std::string *ticket)
{
    log_call("request_bind_ticket");
    *ticket = "FAKETICKET0123";
    return 0;
}

int bambu_network_get_user_tasks(void *, bbl::TaskQueryParams params, std::string *http_body)
{
    log_call("get_user_tasks offset=" + std::to_string(params.offset) + " limit=" + std::to_string(params.limit) +
             " dev=" + params.dev_id);
    // Shaped like Bambu's: the host must pass on only what the stats use (no profileId, no filamentId).
    *http_body = R"({"total":2,"hits":[{"id":101,"title":"Fake Benchy","cover":"https://example.test/c.png","status":2,)"
                 R"("startTime":"2026-12-01T10:00:00Z","endTime":"2026-12-01T11:30:00Z","weight":14.5,)"
                 R"("deviceId":"FAKESERIAL0001","deviceName":"Fake P2S","profileId":"SECRET-PROFILE",)"
                 R"("amsDetailMapping":[{"ams":0,"filamentType":"PLA","targetFilamentType":"PETG","sourceColor":"00AE42FF",)"
                 R"("targetColor":"1A1A1AFF","weight":14.5,"filamentId":"GFL99"}]},)"
                 R"({"id":"102","designTitle":"Fake Clip","status":3,"startTime":"2026-12-02T10:00:00Z",)"
                 R"("endTime":"2026-12-02T10:10:00Z","deviceId":"FAKESERIAL0001"}]})";
    return 0;
}

int bambu_network_set_user_selected_machine(void *, std::string dev_id)
{
    log_call("set_user_selected_machine " + dev_id);
    return 0;
}

int bambu_network_add_subscribe(void *, std::vector<std::string> dev_list)
{
    log_call("add_subscribe " + std::to_string(dev_list.size()) + " " + (dev_list.empty() ? "" : dev_list[0]));
    return 0;
}

int bambu_network_start_subscribe(void *agent, std::string module)
{
    log_call("start_subscribe " + module);
    later([agent] { as_agent(agent)->printer_connected("device/FAKESERIAL0001/report"); });
    return 0;
}

int bambu_network_send_message(void *agent, std::string dev_id, std::string json_str, int qos, int flag)
{
    log_call("send_message " + dev_id + " qos=" + std::to_string(qos) + " flag=" + std::to_string(flag) + " " + json_str);
    if (json_str.find("\"pushall\"") != std::string::npos) {
        later([agent, dev_id] {
            as_agent(agent)->message(dev_id,
                R"({"print":{"command":"push_status","msg":0,"gcode_state":"IDLE","mc_percent":0,"bed_temper":24.5,)"
                R"("bed_target_temper":0,"nozzle_temper":26,"nozzle_target_temper":0,"layer_num":0,)"
                // One health message (HMS 0C00_0300_0002_0001), with a field that must not leave plugin-host.
                R"("hms":[{"attr":201327360,"code":131073,"note":"SECRET-HMS"}],)"
                // A waiting update, as a P2S reports it; the module list's serials must not leave plugin-host.
                R"("upgrade_state":{"new_version_state":1,"ota_new_version_number":"01.03.00.00","status":"IDLE",)"
                R"("new_ver_list":[{"name":"ota","cur_ver":"01.02.00.00","new_ver":"01.03.00.00","sn":"SECRET-UPGRADE-SN"}]},)"
                R"("total_layer_num":0,"print_error":0,"fun":"3EC1AFFF9CFF","home_flag":-1063209,"stg_cur":0,"lights_report":[{"node":"chamber_light","mode":"off"}],"cooling_fan_speed":"15","spd_lvl":2,)"
                R"("aux_part_fan":true,"cfg":"489205FDA19","hw_switch_state":2,"ams_status":0,)"
                // The AMS as a P2S reports it (made-up tag ids); the SECRET fields must not leave plugin-host.
                R"("ams":{"ams":[{"id":"0","info":"10001003","humidity":"2","humidity_raw":"40","temp":"24.2","dry_time":0,"note":"SECRET-AMS-UNIT",)"
                R"("dry_setting":{"dry_duration":-1,"dry_filament":"SECRET-DRY","dry_temperature":-1},"tray":[{"id":"0","tray_type":"PLA",)"
                R"("tray_sub_brands":"PLA Basic","tray_info_idx":"GFA00","tray_color":"FFFFFFFF","cols":["FFFFFFFF"],"remain":75,)"
                R"("nozzle_temp_min":"190","nozzle_temp_max":"230","tag_uid":"1A2B3C4D00000100","tray_uuid":"0123456789ABCDEF0123456789ABCDEF",)"
                R"("tray_weight":"1000","drying_temp":"55","drying_time":"8","ctype":2,"xcam_info":"SECRET-XCAM"}]}],)"
                R"("tray_now":"255","tray_exist_bits":"f","insert_flag":true,"power_on_flag":false,"note":"SECRET-AMS"},)"
                R"("vir_slot":[{"id":"255","tray_type":"","tray_color":"FFFFFF00","remain":0,"tag_uid":"0000000000000000","note":"SECRET-VIR"}],)"
                R"("device":{"bed":{"info":{"temp":24}},"ctc":{"token":"SECRET-DEVICE-FIELD"},)"
                R"("airduct":{"modeCur":0,"subMode":-1,"note":"SECRET-AIRDUCT","modeList":[{"modeId":0,"ctrl":[16,32,160],"off":[],"name":"SECRET-MODE"}],)"
                R"("parts":[{"id":16,"func":1,"state":40,"range":6553600,"note":"SECRET-PART"},{"id":32,"func":2,"state":0,"range":6553600},{"id":160,"func":10,"state":0,"range":6553600}]}},)"
                R"("ipcam":{"rtsp_url":"SECRET-RTSP-URL","tutk_server":"enable","ipcam_record":"enable","liveview":{"local":"rtsps","remote":"tutk","token":"SECRET-LIVEVIEW"}}}})");
        });
    }
    // get_version: the module list, serial numbers included (they must not leave plugin-host).
    if (json_str.find("{\"info\":") == 0 && json_str.find("get_version") != std::string::npos) {
        later([agent, dev_id] {
            as_agent(agent)->message(dev_id, R"({"info":{"command":"get_version","sequence_id":"1","module":[)"
                                             R"({"name":"ota","sw_ver":"01.02.00.00","sn":"SECRET-OTA-SN"},)"
                                             R"({"name":"mc","sw_ver":"00.00.36.00","sn":"SECRET-MC-SN"}]}})");
        });
        return 0;
    }
    // Every signed "print" or "system" command is echoed with its sequence_id, as the printer does.
    auto seq_at = json_str.find("\"sequence_id\":\"");
    auto cmd_at = json_str.find("\"command\":\"");
    std::string section = json_str.find("{\"print\":") == 0 ? "print" : json_str.find("{\"system\":") == 0 ? "system"
                          : json_str.find("{\"camera\":") == 0 ? "camera" : "";
    if (!section.empty() && seq_at != std::string::npos && cmd_at != std::string::npos) {
        std::string seq = json_str.substr(seq_at + 15, json_str.find('"', seq_at + 15) - (seq_at + 15));
        std::string cmd = json_str.substr(cmd_at + 11, json_str.find('"', cmd_at + 11) - (cmd_at + 11));
        // A load from slot 4 is refused the way a P2S refuses one in a warm chamber (errno -2).
        std::string refusal = cmd == "ams_change_filament" && json_str.find("\"slot_id\":3") != std::string::npos
                                  ? R"(,"errno":-2,"soft_temp":45)" : "";
        later([agent, dev_id, seq, cmd, section, refusal] {
            std::string answer = "{\"" + section + R"(":{"command":")" + cmd + R"(","sequence_id":")" + seq
                                 + R"(","result":"SUCCESS","reason":"SUCCESS")" + refusal + "}}";
            // The camera switch is answered as a P2S answers it: the control back, no result.
            if (section == "camera")
                answer = R"({"camera":{"command":")" + cmd + R"(","sequence_id":")" + seq + R"(","control":"disable"}})";
            // A move is answered the untidy way a printer can: a raw line break in a string and a NUL at the end.
            if (cmd == "xyz_ctrl")
                answer = "{\"" + section + R"(":{"command":")" + cmd + R"(","sequence_id":")" + seq
                         + "\",\"result\":\"SUCCESS\",\"reason\":\"moved\nfine\"}}" + std::string(1, '\0');
            as_agent(agent)->message(dev_id, answer);
        });
    }
    return 0;
}

// ---- the local-network session --------------------------------------------

int bambu_network_set_on_local_connect_fn(void *agent, bbl::OnLocalConnectedFn fn)
{
    as_agent(agent)->local_connect = std::move(fn);
    log_call("set_on_local_connect_fn");
    return 0;
}

int bambu_network_set_on_local_message_fn(void *agent, bbl::OnMessageFn fn)
{
    as_agent(agent)->local_message = std::move(fn);
    log_call("set_on_local_message_fn");
    return 0;
}

int bambu_network_connect_printer(void *agent, std::string dev_id, std::string dev_ip, std::string username,
                                  std::string password, bool use_ssl)
{
    // The code itself is never logged; the selftest checks it arrived intact.
    log_call("connect_printer " + dev_id + " " + dev_ip + " user=" + username + " ssl=" + (use_ssl ? "1" : "0")
             + " code_ok=" + (password == "SECRETCODE1" ? "1" : "0"));
    // The real plugin's message can carry the address; plugin-host must not pass it on.
    later([agent, dev_id] { as_agent(agent)->local_connect(0, dev_id, "SECRET-LOCAL-CONNECT-MESSAGE"); });
    return 0;
}

int bambu_network_disconnect_printer(void *)
{
    log_call("disconnect_printer");
    return 0;
}

int bambu_network_send_message_to_printer(void *agent, std::string dev_id, std::string json_str, int qos, int flag)
{
    log_call("send_message_to_printer " + dev_id + " qos=" + std::to_string(qos) + " flag=" + std::to_string(flag) + " " + json_str);
    // Echoed on the local session, as the printer answers there.
    auto seq_at = json_str.find("\"sequence_id\":\"");
    auto cmd_at = json_str.find("\"command\":\"");
    std::string section = json_str.find("{\"print\":") == 0 ? "print" : json_str.find("{\"system\":") == 0 ? "system"
                          : json_str.find("{\"camera\":") == 0 ? "camera" : "";
    if (!section.empty() && seq_at != std::string::npos && cmd_at != std::string::npos) {
        std::string seq = json_str.substr(seq_at + 15, json_str.find('"', seq_at + 15) - (seq_at + 15));
        std::string cmd = json_str.substr(cmd_at + 11, json_str.find('"', cmd_at + 11) - (cmd_at + 11));
        later([agent, dev_id, seq, cmd, section] {
            as_agent(agent)->local_message(dev_id, "{\"" + section + R"(":{"command":")" + cmd + R"(","sequence_id":")" + seq
                                                       + R"(","result":"SUCCESS","reason":"SUCCESS"}})");
        });
    }
    return 0;
}

// Printing a file on the printer: logs what Studio's PrintParams carried, says one stage, succeeds.
int bambu_network_start_sdcard_print(void *agent, bbl::PrintParams0203 params, bbl::OnUpdateStatusFn update_fn, bbl::WasCancelledFn cancel_fn)
{
    (void)agent;
    (void)cancel_fn;
    log_call("start_sdcard_print dev=" + params.dev_id + " dst=" + params.dst_file + " plate=" + std::to_string(params.plate_index) +
             " type=" + params.print_type + " conn=" + params.connection_type + " task=" + params.task_name +
             " ams=" + params.ams_mapping + " ams2=" + params.ams_mapping2 + " use_ams=" + (params.task_use_ams ? "1" : "0") +
             " level=" + (params.task_bed_leveling ? "1" : "0") + " flow=" + (params.task_flow_cali ? "1" : "0") +
             " auto_level=" + std::to_string(params.auto_bed_leveling) + " auto_flow=" + std::to_string(params.auto_flow_cali) +
             " timelapse=" + (params.task_record_timelapse ? "1" : "0") + " bed=" + params.task_bed_type);
    if (update_fn)
        update_fn(0, 0, "creating");
    return 0;
}

// Printing a file from the computer through Bambu Cloud: logs what PrintParams carried, says one stage, asks the wait
// callback once (as the plugin does after sending), succeeds.
int bambu_network_start_print(void *agent, bbl::PrintParams0203 params, bbl::OnUpdateStatusFn update_fn, bbl::WasCancelledFn cancel_fn,
                              bbl::OnWaitFn wait_fn)
{
    (void)agent;
    (void)cancel_fn;
    log_call("start_print dev=" + params.dev_id + " file=" + params.filename + " config=" + params.config_filename +
             " plate=" + std::to_string(params.plate_index) + " type=" + params.print_type + " conn=" + params.connection_type +
             " task=" + params.task_name + " preset=" + params.preset_name + " profile=" + std::to_string(params.origin_profile_id) +
             " model=" + params.origin_model_id + " ams=" + params.ams_mapping + " use_ams=" + (params.task_use_ams ? "1" : "0") +
             " level=" + (params.task_bed_leveling ? "1" : "0") + " auto_level=" + std::to_string(params.auto_bed_leveling) +
             " auto_flow=" + std::to_string(params.auto_flow_cali) + " timelapse=" + (params.task_record_timelapse ? "1" : "0") +
             " bed=" + params.task_bed_type);
    if (update_fn)
        update_fn(0, 0, "uploading");
    if (wait_fn && !wait_fn(0, R"({"job_id":"1"})"))
        return -2060;
    return 0;
}

void bambu_network_install_device_cert(void *agent, std::string dev_id, bool lan_only)
{
    log_call("install_device_cert " + dev_id + " lan_only=" + (lan_only ? "1" : "0"));
    later([agent, dev_id] {
        as_agent(agent)->message(dev_id, R"({"security":{"command":"app_cert_install","sequence_id":"7",)"
                                         R"("result":"SUCCESS","printer_cert":"-----BEGIN CERTIFICATE-----SECRET-CERT"}})");
        // The real 02.03.00.62 then says so in a plain word for that printer.
        as_agent(agent)->message(dev_id, "device_cert_installed");
    });
}

int bambu_network_update_cert(void *agent)
{
    log_call("update_cert");
    resolve_through_nss();
    std::thread([agent] {
        if (as_agent(agent)->http_error)
            as_agent(agent)->http_error(418, "SECRET-BODY-MUST-NOT-LEAK");
    }).join();
    return 0;
}

} // extern "C"
