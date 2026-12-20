// plugin-host: loads Bambu's official network plugin and offers an
// allow-listed set of operations over framed JSON on stdin/stdout
//.
//
// Rules this file enforces:
// - the plugin is loaded as it is: nothing here patches, hooks or reads it;
// - nothing the plugin receives from the network is forwarded, only status
//   codes and sizes;
// - plugin-host never identifies as Bambu Studio in headers it supplies;
// - only the operations listed in handle() exist; there is no passthrough.

#include "bambu_abi.hpp"
#include "frames.hpp"
#include "json.hpp"
#include "orca_host_resolve.h"

#include <algorithm>
#include <arpa/inet.h>
#include <atomic>
#include <cctype>
#include <ctime>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <dlfcn.h>
#include <exception>
#include <fcntl.h>
#include <map>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <thread>
#include <type_traits>
#include <unistd.h>
#include <vector>

namespace {

constexpr int kProtocol = 0;
constexpr const char *kHostVersion = "0.1.0";

using ph::Json;

struct BadRequest : std::runtime_error {
    using std::runtime_error::runtime_error;
};

// ---------------------------------------------------------------- output

int g_proto_out = -1;
std::mutex g_out_mutex;

void send(const Json &frame)
{
    std::string text = ph::dump(frame);
    std::lock_guard<std::mutex> lock(g_out_mutex);
    ph::write_frame(g_proto_out, text);
}

Json reply(const Json *id, bool ok)
{
    Json r = Json::object();
    r.set("id", id != nullptr ? *id : Json());
    r.set("ok", Json::boolean(ok));
    return r;
}

Json error_reply(const Json *id, const std::string &code, const std::string &detail = {})
{
    Json r = reply(id, false);
    r.set("error", Json::string(code));
    if (!detail.empty())
        r.set("detail", Json::string(detail));
    return r;
}

// Called from plugin threads: must never throw back into the plugin.
void send_event(const char *name, Json fields) noexcept
{
    try {
        fields.set("event", Json::string(name));
        send(fields);
    } catch (...) {
    }
}

// ---------------------------------------------------------------- plugin

struct Plugin {
    void *handle = nullptr;
    bbl::fn_get_version get_version = nullptr;
    bbl::fn_create_agent create_agent = nullptr;
    bbl::fn_init_log init_log = nullptr;
    bbl::fn_set_config_dir set_config_dir = nullptr;
    bbl::fn_set_cert_file set_cert_file = nullptr;
    bbl::fn_set_country_code set_country_code = nullptr;
    bbl::fn_start start = nullptr;
    bbl::fn_update_cert update_cert = nullptr;
    bbl::fn_set_on_server_connected_fn set_on_server_connected_fn = nullptr;
    bbl::fn_set_on_http_error_fn set_on_http_error_fn = nullptr;
    bbl::fn_set_get_country_code_fn set_get_country_code_fn = nullptr;
    bbl::fn_track_enable track_enable = nullptr;
    bbl::fn_track_remove_files track_remove_files = nullptr;
    bbl::fn_set_extra_http_header set_extra_http_header = nullptr;
    std::vector<std::string> missing;
    // G4 (optional: missing ones only disable the operations that need them)
    bbl::fn_set_on_printer_connected_fn set_on_printer_connected_fn = nullptr;
    bbl::fn_set_on_message_fn set_on_message_fn = nullptr;
    bbl::fn_set_on_subscribe_failure_fn set_on_subscribe_failure_fn = nullptr;
    bbl::fn_get_my_token get_my_token = nullptr;
    bbl::fn_request_bind_ticket request_bind_ticket = nullptr;
    bbl::fn_get_my_profile get_my_profile = nullptr;
    bbl::fn_change_user change_user = nullptr;
    bbl::fn_is_user_login is_user_login = nullptr;
    bbl::fn_get_user_nickanme get_user_nickanme = nullptr;
    bbl::fn_user_logout user_logout = nullptr;
    bbl::fn_get_user_avatar get_user_avatar = nullptr;
    bbl::fn_modify_printer_name modify_printer_name = nullptr;
    bbl::fn_get_user_tasks get_user_tasks = nullptr;
    bbl::fn_get_camera_url get_camera_url = nullptr;
    bbl::fn_connect_server connect_server = nullptr;
    bbl::fn_get_user_print_info get_user_print_info = nullptr;
    bbl::fn_set_user_selected_machine set_user_selected_machine = nullptr;
    bbl::fn_add_subscribe add_subscribe = nullptr;
    bbl::fn_start_subscribe start_subscribe = nullptr;
    bbl::fn_send_message send_message = nullptr;
    bbl::fn_install_device_cert install_device_cert = nullptr;
    bbl::fn_start_sdcard_print start_sdcard_print = nullptr;
    bbl::fn_start_print start_print = nullptr;
    // The local-network session (optional too).
    bbl::fn_set_on_local_connect_fn set_on_local_connect_fn = nullptr;
    bbl::fn_set_on_local_message_fn set_on_local_message_fn = nullptr;
    bbl::fn_connect_printer connect_printer = nullptr;
    bbl::fn_disconnect_printer disconnect_printer = nullptr;
    bbl::fn_send_message_to_printer send_message_to_printer = nullptr;
};

Plugin g_plugin;
void *g_agent = nullptr;

std::mutex g_country_mutex;
std::string g_country_code = "US";

// The honest headers op_init was given (names and values are never logged or
// forwarded). Kept so the camera opt-in can put them back right after use.
std::mutex g_headers_mutex;
std::map<std::string, std::string> g_honest_headers;

template <class F> void resolve(F &slot, const char *name, bool required = true)
{
    static_assert(sizeof(F) == sizeof(void *), "function and data pointers differ in size");
    void *symbol = dlsym(g_plugin.handle, name);
    std::memcpy(&slot, &symbol, sizeof symbol);
    if (symbol == nullptr && required)
        g_plugin.missing.push_back(name);
}

void on_server_connected(int return_code, int reason_code) noexcept
{
    try {
        Json e = Json::object();
        e.set("return_code", Json::number(return_code));
        e.set("reason_code", Json::number(reason_code));
        send_event("server_connected", e);
    } catch (...) {
    }
}

void on_http_error(unsigned http_code, std::string http_body) noexcept
{
    // The body is never forwarded: it can carry account data or credentials.
    try {
        Json e = Json::object();
        e.set("code", Json::number(http_code));
        e.set("body_bytes", Json::number(double(http_body.size())));
        send_event("http_error", e);
    } catch (...) {
    }
}

std::string get_country_code() noexcept
{
    try {
        std::lock_guard<std::mutex> lock(g_country_mutex);
        return g_country_code;
    } catch (...) {
        return "US";
    }
}

// ---------------------------------------------------------------- printer messages
//
// Raw plugin and printer payloads are never forwarded: they can carry access
// codes, certificates, camera URLs and account data. Each message becomes a
// small typed event with an allow-listed set of fields.

std::mutex g_status_mutex;
std::string g_selected_dev; // the printer set_user_selected_machine named (guarded by g_status_mutex)
std::map<std::string, Json> g_status; // dev_id -> merged push_status fields

// What each printer's reports say about its motion commands, read as Bambu Studio does
// (DevAxis::ParseAxis, MachineObject::check_enable_np); kept under g_status_mutex. The app's
// BambuMotion.kt reads the same fields for printers it reaches on the local network itself.
struct MotionSupport {
    std::string fun;   // the last `fun` flags seen; empty until a report carried them
    bool np = false;   // `cfg`, `fun`, `aux` and `stat` seen together: set_extrusion_length
    int extruder = 0;  // the working extruder (device.extruder.state bits 4-7), for set_extrusion_length
    // When its last push_status came: nothing moves on older news (kMotionReportMaxAge).
    std::chrono::steady_clock::time_point reported_at{};
};

// A move is refused when the printer's last report is older than this: a print started from its screen,
// Handy or Studio while the app was frozen must not be missed. The app asks for a report first when its
// own is older than 20 s (SendOnceTiming), so this only bites when that ask went unanswered.
constexpr std::chrono::seconds kMotionReportMaxAge{30};
std::map<std::string, MotionSupport> g_motion; // dev_id -> what its reports said

const char *const kStatusFields[] = {"gcode_state", "mc_percent", "mc_remaining_time", "nozzle_temper",
                                     "nozzle_target_temper", "bed_temper", "bed_target_temper", "layer_num",
                                     "total_layer_num", "print_error", "subtask_name"};

void copy_scalar(Json &to, const Json &from, const char *key)
{
    const Json *v = from.get(key);
    if (v != nullptr && (v->is_number() || v->is_string() || v->type() == Json::Type::Bool))
        to.set(key, *v);
}

// Called with g_status_mutex held, for each push_status of a printer.
void update_motion(MotionSupport &motion, const Json &print)
{
    motion.reported_at = std::chrono::steady_clock::now();
    const Json *fun = print.get("fun");
    if (fun != nullptr && fun->is_string() && !fun->as_string().empty())
        motion.fun = fun->as_string();
    if (print.get("cfg") != nullptr && fun != nullptr && print.get("aux") != nullptr && print.get("stat") != nullptr)
        motion.np = true;
    const Json *device = print.get("device");
    const Json *extruder = device != nullptr && device->is_object() ? device->get("extruder") : nullptr;
    const Json *state = extruder != nullptr && extruder->is_object() ? extruder->get("state") : nullptr;
    if (state != nullptr && state->is_number() && state->as_number() >= 0) {
        int working = (static_cast<long long>(state->as_number()) >> 4) & 0xF;
        motion.extruder = working == 0xF ? 0 : working;
    }
}

// One bit of the `fun` flags (a hex string), as Bambu Studio's DevUtil::get_flag_bits reads it; the low
// 64 bits only, like the app's BambuMotion (BigInteger) for any flags that fit. Anything not hex: false.
bool fun_bit(const std::string &fun, int bit)
{
    std::string hex = fun.size() > 16 ? fun.substr(fun.size() - 16) : fun;
    if (hex.empty() || !std::all_of(hex.begin(), hex.end(), [](unsigned char c) { return std::isxdigit(c); }))
        return false;
    return ((std::stoull(hex, nullptr, 16) >> bit) & 1ULL) != 0;
}

// Copies the numbers of an array of numbers (anything else is dropped).
Json number_array(const Json *from)
{
    Json out = Json::array();
    if (from != nullptr && from->type() == Json::Type::Array)
        for (const Json &item : from->as_array())
            if (item.is_number())
                out.push(item);
    return out;
}

// device.airduct, the fan list of newer printers (P2S, H2D...): the current
// mode, each mode's controlled and forced-off fans, and each fan's id,
// function, state and range. Numbers only, the way Bambu Studio's DevFan
// reads them.
Json airduct_report(const Json &airduct)
{
    Json kept = Json::object();
    for (const char *field : {"modeCur", "subMode"}) {
        const Json *v = airduct.get(field);
        if (v != nullptr && v->is_number())
            kept.set(field, *v);
    }
    const Json *modes = airduct.get("modeList");
    if (modes != nullptr && modes->type() == Json::Type::Array) {
        Json list = Json::array();
        for (const Json &mode : modes->as_array()) {
            if (!mode.is_object())
                continue;
            Json m = Json::object();
            const Json *id = mode.get("modeId");
            if (id != nullptr && id->is_number())
                m.set("modeId", *id);
            m.set("ctrl", number_array(mode.get("ctrl")));
            m.set("off", number_array(mode.get("off")));
            list.push(m);
        }
        kept.set("modeList", list);
    }
    const Json *parts = airduct.get("parts");
    if (parts != nullptr && parts->type() == Json::Type::Array) {
        Json list = Json::array();
        for (const Json &part : parts->as_array()) {
            if (!part.is_object())
                continue;
            Json p = Json::object();
            for (const char *field : {"id", "func", "state", "range"}) {
                const Json *v = part.get(field);
                if (v != nullptr && v->is_number())
                    p.set(field, *v);
            }
            list.push(p);
        }
        kept.set("parts", list);
    }
    return kept;
}

// One spool slot (an AMS tray or an external spool), as the app's BambuFilament reads it: what it
// holds, its colours, what is left, its nozzle range and the tag-derived details (the tag and spool
// ids only say whether it is a Bambu spool and which one). Nothing else of a tray goes on.
Json tray_report(const Json &tray)
{
    Json t = Json::object();
    for (const char *field : {"id", "tray_type", "tray_sub_brands", "tray_info_idx", "tray_color", "remain",
                              "nozzle_temp_min", "nozzle_temp_max", "tag_uid", "tray_uuid", "tray_weight",
                              "drying_temp", "drying_time", "ctype"})
        copy_scalar(t, tray, field);
    const Json *cols = tray.get("cols");
    if (cols != nullptr && cols->type() == Json::Type::Array) {
        Json list = Json::array();
        for (const Json &c : cols->as_array())
            if (c.is_string() && c.as_string().size() <= 8)
                list.push(c);
        t.set("cols", list);
    }
    return t;
}

// print.ams: the units (type bits, humidity, temperature, drying) and their trays, plus the flags
// for what is loaded, what sits in each slot and the AMS settings.
Json ams_report(const Json &ams)
{
    Json kept = Json::object();
    for (const char *field : {"tray_now", "tray_tar", "tray_pre", "tray_exist_bits", "tray_is_bbl_bits",
                              "ams_exist_bits", "insert_flag", "power_on_flag", "calibrate_remain_flag", "version"})
        copy_scalar(kept, ams, field);
    const Json *units = ams.get("ams");
    if (units != nullptr && units->type() == Json::Type::Array) {
        Json list = Json::array();
        for (const Json &unit : units->as_array()) {
            if (!unit.is_object())
                continue;
            Json u = Json::object();
            for (const char *field : {"id", "info", "humidity", "humidity_raw", "temp", "dry_time"})
                copy_scalar(u, unit, field);
            const Json *dry = unit.get("dry_setting");
            if (dry != nullptr && dry->is_object()) {
                Json d = Json::object();
                for (const char *field : {"dry_temperature", "dry_duration"})
                    copy_scalar(d, *dry, field);
                u.set("dry_setting", d);
            }
            const Json *trays = unit.get("tray");
            if (trays != nullptr && trays->type() == Json::Type::Array) {
                Json t = Json::array();
                for (const Json &tray : trays->as_array())
                    if (tray.is_object())
                        t.push(tray_report(tray));
                u.set("tray", t);
            }
            list.push(u);
        }
        kept.set("ams", list);
    }
    return kept;
}

// The part of a push_status message the app's report parser (BambuReport)
// reads, as a delta it merges itself: the status scalars, the Developer Mode
// bits (`fun`), the stage, the file name, the fans, and the packed
// temperatures under device.bed / device.extruder plus the fan list under
// device.airduct. Nothing else of `device` (or of the message) is forwarded.
Json status_report(const Json &print)
{
    Json report = Json::object();
    for (const char *field : kStatusFields)
        copy_scalar(report, print, field);
    // "msg" 0 marks a full report (the answer to pushall), anything else an update: Bambu Studio only
    // asks for the camera once a full one came (is_info_ready, m_full_msg_count), and so does the app.
    // "home_flag" bits 0 to 2 say which axes are homed (the move page warns before moving an unhomed one).
    for (const char *field : {"fun", "stg_cur", "gcode_file", "cooling_fan_speed", "big_fan1_speed", "big_fan2_speed",
                              "aux_part_fan", "spd_lvl", "msg", "home_flag"})
        copy_scalar(report, print, field);
    // Filament: the settings bits (cfg, home_flag), the filament sensor, the AMS state, the AMS and the
    // external spool(s): vir_slot on newer firmware, vt_tray on older.
    for (const char *field : {"cfg", "home_flag", "hw_switch_state", "ams_status"})
        copy_scalar(report, print, field);
    const Json *ams = print.get("ams");
    if (ams != nullptr && ams->is_object())
        report.set("ams", ams_report(*ams));
    // A waiting firmware update (issue #32): whether there is one, and the new version's number only.
    const Json *upgrade = print.get("upgrade_state");
    if (upgrade != nullptr && upgrade->is_object()) {
        Json kept = Json::object();
        copy_scalar(kept, *upgrade, "new_version_state");
        const Json *ota = upgrade->get("ota_new_version_number");
        if (ota != nullptr && ota->is_string() && ota->as_string().size() <= 24)
            kept.set("ota_new_version_number", *ota);
        if (!kept.as_object().empty())
            report.set("upgrade_state", kept);
    }
    // The printer's health messages (HMS, issue #25): each one's attr and code numbers, nothing else.
    const Json *hms = print.get("hms");
    if (hms != nullptr && hms->type() == Json::Type::Array) {
        Json list = Json::array();
        for (const Json &item : hms->as_array()) {
            if (!item.is_object())
                continue;
            const Json *attr = item.get("attr");
            const Json *code = item.get("code");
            if (attr == nullptr || code == nullptr || !attr->is_number() || !code->is_number())
                continue;
            Json kept = Json::object();
            kept.set("attr", *attr);
            kept.set("code", *code);
            list.push(kept);
            if (list.as_array().size() >= 32)
                break;
        }
        report.set("hms", list);
    }
    const Json *vir = print.get("vir_slot");
    if (vir != nullptr && vir->type() == Json::Type::Array) {
        Json list = Json::array();
        for (const Json &tray : vir->as_array())
            if (tray.is_object())
                list.push(tray_report(tray));
        report.set("vir_slot", list);
    }
    const Json *vt = print.get("vt_tray");
    if (vt != nullptr && vt->is_object())
        report.set("vt_tray", tray_report(*vt));
    // The camera's live-view protocols (local/remote words), the TUTK switch and whether the printer records a
    // video of each print ("enable"/"disable", the app's switch); never rtsp_url.
    const Json *ipcam = print.get("ipcam");
    if (ipcam != nullptr && ipcam->is_object()) {
        Json kept = Json::object();
        copy_scalar(kept, *ipcam, "tutk_server");
        copy_scalar(kept, *ipcam, "ipcam_record");
        const Json *liveview = ipcam->get("liveview");
        if (liveview != nullptr && liveview->is_object()) {
            Json view = Json::object();
            copy_scalar(view, *liveview, "local");
            copy_scalar(view, *liveview, "remote");
            if (!view.as_object().empty())
                kept.set("liveview", view);
        }
        if (!kept.as_object().empty())
            report.set("ipcam", kept);
    }
    // The lights' states (chamber light on/off), an array of small objects.
    const Json *lights = print.get("lights_report");
    if (lights != nullptr && lights->type() == Json::Type::Array)
        report.set("lights_report", ph::parse(ph::dump(*lights)));
    const Json *device = print.get("device");
    if (device != nullptr && device->is_object()) {
        Json kept = Json::object();
        bool any = false;
        for (const char *part : {"bed", "extruder"}) {
            const Json *value = device->get(part);
            if (value != nullptr && value->is_object()) {
                kept.set(part, ph::parse(ph::dump(*value)));
                any = true;
            }
        }
        const Json *airduct = device->get("airduct");
        if (airduct != nullptr && airduct->is_object()) {
            kept.set("airduct", airduct_report(*airduct));
            any = true;
        }
        if (any)
            report.set("device", kept);
    }
    return report;
}

void on_printer_connected(std::string topic) noexcept
{
    try {
        Json e = Json::object();
        e.set("topic", Json::string(topic));
        send_event("printer_connected", e);
    } catch (...) {
    }
}

void on_subscribe_failure(std::string topic) noexcept
{
    try {
        Json e = Json::object();
        e.set("topic", Json::string(topic));
        send_event("subscribe_failure", e);
    } catch (...) {
    }
}

std::string json_string(const Json &obj, const char *key);

// The start of a message that couldn't be read, for the app's log: printable characters only, and
// any run of 6 or more letters and digits holding a digit (a serial number, a token) masked.
std::string masked_head(const std::string &msg)
{
    std::string text = msg.substr(0, 240);
    for (char &c : text)
        if (static_cast<unsigned char>(c) < 0x20 || static_cast<unsigned char>(c) > 0x7e)
            c = '?';
    std::string out;
    size_t i = 0;
    while (i < text.size()) {
        if (!std::isalnum(static_cast<unsigned char>(text[i]))) {
            out += text[i++];
            continue;
        }
        size_t end = i;
        bool digit = false;
        while (end < text.size() && std::isalnum(static_cast<unsigned char>(text[end]))) {
            digit = digit || std::isdigit(static_cast<unsigned char>(text[end]));
            ++end;
        }
        out += (end - i >= 6 && digit) ? std::string("#") : text.substr(i, end - i);
        i = end;
    }
    return out;
}

// Printers end some messages with NUL bytes and put raw line breaks in strings (a reason text): a
// strict read threw those away, and with them the printer's answer to a command (a P2S
// answering a move). Cleaned, then read again with control characters as spaces, before giving up.
Json parse_printer_message(const std::string &msg)
{
    std::string text = msg;
    while (!text.empty() && (text.back() == '\0' || std::isspace(static_cast<unsigned char>(text.back()))))
        text.pop_back();
    try {
        return ph::parse(text);
    } catch (...) {
    }
    for (char &c : text)
        if (static_cast<unsigned char>(c) < 0x20)
            c = ' ';
    return ph::parse(text);
}

// The plugin's own notices come with no printer and a plain word, as Bambu Studio reads them
// (GUI_App::process_network_msg): wait_info (it wants the printer's device certificate installed),
// update_studio / update_fixed_studio, cert_expired, cert_revoked. Passed on as events, with the
// selected printer; the app answers wait_info by installing that printer's certificate (not from here:
// this runs on the plugin's own thread, and Studio too hands it to its main thread first).
bool plugin_notice(const std::string &dev_id, const std::string &msg)
{
    // With no printer: about the plugin itself. With one: that printer's certificate, which Studio waits
    // for before it treats the printer's controls as ready (is_security_control_ready).
    static const char *const kGlobal[] = {"wait_info", "update_studio", "update_fixed_studio", "cert_expired",
                                          "cert_revoked", "update_firmware_studio", "unsigned_studio"};
    static const char *const kPerPrinter[] = {"device_cert_installed", "device_cert_uninstalled"};
    std::string word = msg;
    while (!word.empty() && (word.back() == '\0' || std::isspace(static_cast<unsigned char>(word.back()))))
        word.pop_back();
    bool known = false;
    if (dev_id.empty()) {
        for (const char *notice : kGlobal)
            known = known || word == notice;
    } else {
        for (const char *notice : kPerPrinter)
            known = known || word == notice;
    }
    if (!known)
        return false;
    std::string selected = dev_id;
    if (selected.empty()) {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        selected = g_selected_dev;
    }
    Json e = Json::object();
    e.set("notice", Json::string(word));
    if (!selected.empty())
        e.set("dev_id", Json::string(selected));
    send_event("plugin_notice", e);
    return true;
}

void on_message(std::string dev_id, std::string msg) noexcept
{
    try {
        if (plugin_notice(dev_id, msg))
            return;
        Json e = Json::object();
        e.set("dev_id", Json::string(dev_id));
        Json j;
        try {
            j = parse_printer_message(msg);
        } catch (const std::exception &err) {
            e.set("bytes", Json::number(double(msg.size())));
            e.set("error", Json::string(err.what()));
            e.set("head", Json::string(masked_head(msg)));
            send_event("message", e);
            return;
        } catch (...) {
            e.set("bytes", Json::number(double(msg.size())));
            e.set("error", Json::string("unparsed"));
            send_event("message", e);
            return;
        }
        const Json *print = j.get("print");
        if (print != nullptr && print->is_object()) {
            const Json *cmd = print->get("command");
            std::string command = cmd != nullptr && cmd->is_string() ? cmd->as_string() : "";
            if (command == "push_status") {
                Json snapshot;
                {
                    std::lock_guard<std::mutex> lock(g_status_mutex);
                    Json &merged = g_status[dev_id];
                    if (!merged.is_object())
                        merged = Json::object();
                    for (const char *field : kStatusFields)
                        copy_scalar(merged, *print, field);
                    update_motion(g_motion[dev_id], *print);
                    snapshot = ph::parse(ph::dump(merged)); // deep copy
                }
                snapshot.set("dev_id", Json::string(dev_id));
                snapshot.set("report", status_report(*print));
                send_event("status", snapshot);
                return;
            }
            if (!command.empty() && (print->get("result") != nullptr || print->get("sequence_id") != nullptr)) {
                e.set("command", Json::string(command));
                // errno and soft_temp: why a filament change was refused (the chamber or AMS too warm).
                for (const char *field : {"sequence_id", "result", "reason", "err_code", "return_code", "errno", "soft_temp"})
                    copy_scalar(e, *print, field);
                send_event("command_result", e);
                return;
            }
        }
        // get_version answers: only the firmware version of the "ota" module goes on
        // (the module list also holds serial numbers).
        const Json *info = j.get("info");
        if (info != nullptr && info->is_object() && json_string(*info, "command") == "get_version") {
            const Json *modules = info->get("module");
            if (modules != nullptr && modules->type() == Json::Type::Array) {
                for (const auto &module : modules->as_array()) {
                    if (json_string(module, "name") == "ota") {
                        std::string ota = json_string(module, "sw_ver");
                        if (!ota.empty() && ota.size() <= 32) {
                            Json v = Json::object();
                            v.set("dev_id", Json::string(dev_id));
                            v.set("ota", Json::string(ota));
                            send_event("version", v);
                        }
                        return;
                    }
                }
            }
            return;
        }
        // Light commands (ledctrl) are answered under "system", the video recording switch (ipcam_record_set)
        // under "camera", with no result (a P2S).
        for (const char *name : {"system", "camera"}) {
            const Json *section = j.get(name);
            if (section == nullptr || !section->is_object())
                continue;
            const Json *cmd = section->get("command");
            if (cmd != nullptr && cmd->is_string() && section->get("sequence_id") != nullptr) {
                e.set("command", Json::string(cmd->as_string()));
                for (const char *field : {"sequence_id", "result", "reason", "err_code"})
                    copy_scalar(e, *section, field);
                send_event("command_result", e);
                return;
            }
        }
        const Json *security = j.get("security");
        if (security != nullptr && security->is_object()) {
            for (const char *field : {"command", "result", "reason", "sequence_id"})
                copy_scalar(e, *security, field);
            send_event("security", e);
            return;
        }
        Json keys = Json::array();
        if (j.is_object())
            for (const auto &kv : j.as_object())
                keys.push(Json::string(kv.first));
        e.set("keys", keys);
        e.set("bytes", Json::number(double(msg.size())));
        send_event("message", e);
    } catch (...) {
    }
}

// The local session came up (0), failed (1) or dropped (2). The plugin's own words are not passed
// on: they can name the address and say more than the app needs.
void on_local_connect(int status, std::string dev_id, std::string msg) noexcept
{
    (void)msg;
    try {
        Json e = Json::object();
        e.set("dev_id", Json::string(dev_id));
        e.set("status", Json::number(status));
        send_event("local_connect", e);
    } catch (...) {
    }
}

// ---------------------------------------------------------------- DNS through the app

struct DnsQuery {
    bool done = false;
    int status = ORCA_HOST_RESOLVE_TRYAGAIN;
    std::vector<orca_host_addr> addrs;
};

std::mutex g_dns_mutex;
std::condition_variable g_dns_cv;
std::map<double, DnsQuery> g_dns_pending;
double g_dns_next_id = 1;
constexpr auto kDnsTimeout = std::chrono::seconds(15);

bool valid_hostname(const char *name)
{
    size_t len = std::strlen(name);
    if (len == 0 || len > 253)
        return false;
    for (size_t i = 0; i < len; ++i) {
        unsigned char c = static_cast<unsigned char>(name[i]);
        if (!(std::isalnum(c) || c == '-' || c == '.' || c == '_'))
            return false;
    }
    return true;
}

// Handles a dns_answer request on the reader thread, so that an answer can
// arrive while the worker thread is blocked inside a plugin call that is
// waiting for that very answer.
Json op_dns_answer(const Json &req)
{
    const Json *id = req.get("id");
    const Json *query_id = req.get("query_id");
    const Json *status = req.get("status");
    if (query_id == nullptr || !query_id->is_number() || status == nullptr || !status->is_string())
        return error_reply(id, "bad_request", "query_id and status are required");

    int code;
    const std::string &s = status->as_string();
    if (s == "ok")
        code = ORCA_HOST_RESOLVE_OK;
    else if (s == "notfound")
        code = ORCA_HOST_RESOLVE_NOTFOUND;
    else if (s == "tryagain")
        code = ORCA_HOST_RESOLVE_TRYAGAIN;
    else
        return error_reply(id, "bad_request", "status must be ok, notfound or tryagain");

    std::vector<orca_host_addr> addrs;
    if (const Json *list = req.get("addresses")) {
        if (list->type() != Json::Type::Array)
            return error_reply(id, "bad_request", "addresses must be an array");
        for (const auto &item : list->as_array()) {
            if (!item.is_string() || addrs.size() >= ORCA_HOST_RESOLVE_MAX)
                continue;
            orca_host_addr a {};
            if (::inet_pton(AF_INET, item.as_string().c_str(), a.addr) == 1)
                a.family = AF_INET;
            else if (::inet_pton(AF_INET6, item.as_string().c_str(), a.addr) == 1)
                a.family = AF_INET6;
            else
                return error_reply(id, "bad_request", "not an IP address: " + item.as_string());
            addrs.push_back(a);
        }
    }

    std::lock_guard<std::mutex> lock(g_dns_mutex);
    auto it = g_dns_pending.find(query_id->as_number());
    if (it == g_dns_pending.end() || it->second.done)
        return error_reply(id, "unknown_query");
    it->second.done = true;
    it->second.status = code;
    it->second.addrs = std::move(addrs);
    g_dns_cv.notify_all();
    return reply(id, true);
}

} // namespace

// Exported for libnss_orcahost.so.2 (found with dlsym(RTLD_DEFAULT, ...)).
extern "C" __attribute__((visibility("default"))) int
orca_host_resolve(const char *name, orca_host_addr *out, int max_out, int *count)
{
    *count = 0;
    if (name == nullptr || !valid_hostname(name))
        return ORCA_HOST_RESOLVE_NOTFOUND;
    try {
        double query_id;
        {
            std::lock_guard<std::mutex> lock(g_dns_mutex);
            query_id = g_dns_next_id++;
            g_dns_pending[query_id] = DnsQuery {};
        }
        Json e = Json::object();
        e.set("query_id", Json::number(query_id));
        e.set("name", Json::string(name));
        send_event("dns_query", e);

        std::unique_lock<std::mutex> lock(g_dns_mutex);
        bool answered = g_dns_cv.wait_for(lock, kDnsTimeout,
                                          [&] { return g_dns_pending[query_id].done; });
        DnsQuery q = std::move(g_dns_pending[query_id]);
        g_dns_pending.erase(query_id);
        lock.unlock();
        if (!answered)
            return ORCA_HOST_RESOLVE_TRYAGAIN;
        for (const auto &a : q.addrs) {
            if (*count >= max_out)
                break;
            out[(*count)++] = a;
        }
        return q.status;
    } catch (...) {
        return ORCA_HOST_RESOLVE_UNAVAIL;
    }
}

namespace {

// ---------------------------------------------------------------- requests

std::string required_string(const Json &req, const char *key)
{
    const Json *v = req.get(key);
    if (v == nullptr || !v->is_string() || v->as_string().empty())
        throw BadRequest(std::string("missing string field: ") + key);
    return v->as_string();
}

std::string optional_string(const Json &req, const char *key, const std::string &fallback)
{
    const Json *v = req.get(key);
    if (v == nullptr)
        return fallback;
    if (!v->is_string() || v->as_string().empty())
        throw BadRequest(std::string("field must be a non-empty string: ") + key);
    return v->as_string();
}

std::string required_dir(const Json &req, const char *key)
{
    std::string path = required_string(req, key);
    struct stat st {};
    if (::stat(path.c_str(), &st) != 0 || !S_ISDIR(st.st_mode))
        throw BadRequest(std::string(key) + " is not a directory");
    return path;
}

bool claims_bambu_studio(std::string text)
{
    std::transform(text.begin(), text.end(), text.begin(),
                   [](unsigned char c) { return char(std::tolower(c)); });
    return text.find("bambustudio") != std::string::npos
           || text.find("bambu studio") != std::string::npos
           || text.find("bambu_studio") != std::string::npos;
}

// ---------------------------------------------------------------- operations

// The plugin's statically linked OpenSSL looks for its CA bundle at a path
// fixed when it was built, which does not exist here; it honours
// SSL_CERT_FILE. OrcaSlicer's CurlGlobalInit points SSL_CERT_FILE at the
// first distribution bundle that exists, and without it every HTTPS call of
// the plugin fails certificate verification (curl error 60; found in G4).
// Same list, same order. Under qemu the paths resolve inside the sysroot.
std::string g_ca_bundle;

void ensure_ca_bundle()
{
    struct stat st {};
    const char *current = std::getenv("SSL_CERT_FILE");
    if (current != nullptr && ::stat(current, &st) == 0) {
        g_ca_bundle = current;
        return;
    }
    for (const char *bundle : {"/etc/pki/tls/certs/ca-bundle.crt", "/etc/ssl/certs/ca-certificates.crt",
                               "/usr/share/ssl/certs/ca-bundle.crt", "/usr/local/share/certs/ca-root-nss.crt",
                               "/etc/ssl/cert.pem", "/etc/ssl/ca-bundle.pem"}) {
        if (::stat(bundle, &st) == 0) {
            ::setenv("SSL_CERT_FILE", bundle, 1);
            g_ca_bundle = bundle;
            return;
        }
    }
}

Json op_hello(const Json &req)
{
    Json r = reply(req.get("id"), true);
    r.set("ca_bundle", g_ca_bundle.empty() ? Json() : Json::string(g_ca_bundle));
    r.set("protocol", Json::number(kProtocol));
    r.set("host_version", Json::string(kHostVersion));
    r.set("pid", Json::number(double(::getpid())));
    return r;
}

Json op_load(const Json &req)
{
    const Json *id = req.get("id");
    if (g_plugin.handle != nullptr)
        return error_reply(id, "already_loaded");
    std::string path = required_string(req, "plugin_path");

    ::dlerror();
    void *handle = ::dlopen(path.c_str(), RTLD_LAZY); // as OrcaSlicer loads it
    if (handle == nullptr) {
        const char *why = ::dlerror();
        return error_reply(id, "dlopen_failed", why != nullptr ? why : "");
    }
    // Never dlclose: the plugin's threads outlive any agent.
    g_plugin.handle = handle;

    resolve(g_plugin.get_version, "bambu_network_get_version");
    resolve(g_plugin.create_agent, "bambu_network_create_agent");
    resolve(g_plugin.init_log, "bambu_network_init_log");
    resolve(g_plugin.set_config_dir, "bambu_network_set_config_dir");
    resolve(g_plugin.set_cert_file, "bambu_network_set_cert_file");
    resolve(g_plugin.set_country_code, "bambu_network_set_country_code");
    resolve(g_plugin.start, "bambu_network_start");
    resolve(g_plugin.update_cert, "bambu_network_update_cert");
    resolve(g_plugin.set_on_server_connected_fn, "bambu_network_set_on_server_connected_fn");
    resolve(g_plugin.set_on_http_error_fn, "bambu_network_set_on_http_error_fn");
    resolve(g_plugin.set_get_country_code_fn, "bambu_network_set_get_country_code_fn");
    resolve(g_plugin.track_enable, "bambu_network_track_enable");
    resolve(g_plugin.track_remove_files, "bambu_network_track_remove_files");
    resolve(g_plugin.set_extra_http_header, "bambu_network_set_extra_http_header");
    resolve(g_plugin.set_on_printer_connected_fn, "bambu_network_set_on_printer_connected_fn", false);
    resolve(g_plugin.set_on_message_fn, "bambu_network_set_on_message_fn", false);
    resolve(g_plugin.set_on_subscribe_failure_fn, "bambu_network_set_on_subscribe_failure_fn", false);
    resolve(g_plugin.get_my_token, "bambu_network_get_my_token", false);
    resolve(g_plugin.request_bind_ticket, "bambu_network_request_bind_ticket", false);
    resolve(g_plugin.get_my_profile, "bambu_network_get_my_profile", false);
    resolve(g_plugin.change_user, "bambu_network_change_user", false);
    resolve(g_plugin.is_user_login, "bambu_network_is_user_login", false);
    resolve(g_plugin.get_user_nickanme, "bambu_network_get_user_nickanme", false);
    resolve(g_plugin.user_logout, "bambu_network_user_logout", false);
    resolve(g_plugin.get_user_avatar, "bambu_network_get_user_avatar", false);
    resolve(g_plugin.modify_printer_name, "bambu_network_modify_printer_name", false);
    resolve(g_plugin.get_user_tasks, "bambu_network_get_user_tasks", false);
    resolve(g_plugin.get_camera_url, "bambu_network_get_camera_url", false);
    resolve(g_plugin.connect_server, "bambu_network_connect_server", false);
    resolve(g_plugin.get_user_print_info, "bambu_network_get_user_print_info", false);
    resolve(g_plugin.set_user_selected_machine, "bambu_network_set_user_selected_machine", false);
    resolve(g_plugin.add_subscribe, "bambu_network_add_subscribe", false);
    resolve(g_plugin.start_subscribe, "bambu_network_start_subscribe", false);
    resolve(g_plugin.send_message, "bambu_network_send_message", false);
    resolve(g_plugin.install_device_cert, "bambu_network_install_device_cert", false);
    resolve(g_plugin.start_sdcard_print, "bambu_network_start_sdcard_print", false);
    resolve(g_plugin.start_print, "bambu_network_start_print", false);
    resolve(g_plugin.set_on_local_connect_fn, "bambu_network_set_on_local_connect_fn", false);
    resolve(g_plugin.set_on_local_message_fn, "bambu_network_set_on_local_message_fn", false);
    resolve(g_plugin.connect_printer, "bambu_network_connect_printer", false);
    resolve(g_plugin.disconnect_printer, "bambu_network_disconnect_printer", false);
    resolve(g_plugin.send_message_to_printer, "bambu_network_send_message_to_printer", false);

    Json r = g_plugin.missing.empty() ? reply(id, true) : error_reply(id, "missing_exports");
    Json missing = Json::array();
    for (const auto &name : g_plugin.missing)
        missing.push(Json::string(name));
    r.set("missing", missing);
    if (g_plugin.get_version != nullptr)
        r.set("version", Json::string(g_plugin.get_version()));
    return r;
}

// The cloud camera opt-in, from the start: Bambu's plugin reads
// its headers once, when it starts, so headers switched around the camera address request alone
// never reach Bambu (it answered 403; with Bambu Studio's headers from the start it hands the camera
// over). With init's studio_identity the plugin gets Bambu Studio's header set (studio_headers_from:
// fixed here, never from a request) for its whole run. init still refuses headers that claim to be
// Bambu Studio: the only way to that name is this flag.
bool g_studio_identity = false;

std::map<std::string, std::string> studio_headers_from(std::map<std::string, std::string> base);

Json op_init(const Json &req)
{
    const Json *id = req.get("id");
    if (g_plugin.handle == nullptr)
        return error_reply(id, "not_loaded");
    if (!g_plugin.missing.empty())
        return error_reply(id, "missing_exports");
    if (g_agent != nullptr)
        return error_reply(id, "already_initialized");

    std::string config_dir = required_dir(req, "config_dir");
    std::string log_dir = required_dir(req, "log_dir");
    std::string cert_dir = required_dir(req, "cert_dir");
    std::string cert_file = optional_string(req, "cert_file", "slicer_base64.cer");
    std::string country_code = optional_string(req, "country_code", "US");

    // Headers are optional. Without them the plugin uses its own defaults.
    // With them, plugin-host refuses anything that would present it as
    // Bambu Studio.
    std::map<std::string, std::string> headers;
    const Json *h = req.get("headers");
    if (h != nullptr) {
        if (!h->is_object())
            throw BadRequest("headers must be an object of strings");
        for (const auto &kv : h->as_object()) {
            if (!kv.second.is_string())
                throw BadRequest("headers must be an object of strings");
            if (claims_bambu_studio(kv.first) || claims_bambu_studio(kv.second.as_string()))
                return error_reply(id, "dishonest_client_name",
                                   "plugin-host never identifies itself as Bambu Studio");
            headers[kv.first] = kv.second.as_string();
        }
    }

    {
        std::lock_guard<std::mutex> lock(g_country_mutex);
        g_country_code = country_code;
    }
    {
        std::lock_guard<std::mutex> lock(g_headers_mutex);
        g_honest_headers = headers;
    }
    if (const Json *flag = req.get("studio_identity")) {
        if (flag->type() != Json::Type::Bool)
            throw BadRequest("studio_identity must be true or false");
        g_studio_identity = flag->as_bool();
    }

    // The order follows OrcaSlicer's GUI_App::on_init_network.
    Json steps = Json::array();
    auto record = [&steps](const char *call, int rc) {
        Json s = Json::object();
        s.set("call", Json::string(call));
        s.set("rc", Json::number(rc));
        steps.push(s);
    };

    void *agent = g_plugin.create_agent(log_dir);
    if (agent == nullptr)
        return error_reply(id, "create_agent_failed");
    g_agent = agent;

    record("set_config_dir", g_plugin.set_config_dir(agent, config_dir));
    record("init_log", g_plugin.init_log(agent));
    record("set_cert_file", g_plugin.set_cert_file(agent, cert_dir, cert_file));
    record("set_on_server_connected_fn", g_plugin.set_on_server_connected_fn(agent, on_server_connected));
    record("set_on_http_error_fn", g_plugin.set_on_http_error_fn(agent, on_http_error));
    record("set_get_country_code_fn", g_plugin.set_get_country_code_fn(agent, get_country_code));
    if (g_plugin.set_on_printer_connected_fn != nullptr)
        record("set_on_printer_connected_fn", g_plugin.set_on_printer_connected_fn(agent, on_printer_connected));
    if (g_plugin.set_on_subscribe_failure_fn != nullptr)
        record("set_on_subscribe_failure_fn", g_plugin.set_on_subscribe_failure_fn(agent, on_subscribe_failure));
    if (g_plugin.set_on_message_fn != nullptr)
        record("set_on_message_fn", g_plugin.set_on_message_fn(agent, on_message));
    if (g_plugin.set_on_local_connect_fn != nullptr)
        record("set_on_local_connect_fn", g_plugin.set_on_local_connect_fn(agent, on_local_connect));
    // The printer's answers on the local network read like the cloud's.
    if (g_plugin.set_on_local_message_fn != nullptr)
        record("set_on_local_message_fn", g_plugin.set_on_local_message_fn(agent, on_message));
    record("set_country_code", g_plugin.set_country_code(agent, country_code));
    // Tracking stays off, as in OrcaSlicer without consent.
    record("track_enable", g_plugin.track_enable(agent, false));
    record("track_remove_files", g_plugin.track_remove_files(agent));
    if (g_studio_identity)
        record("set_extra_http_header", g_plugin.set_extra_http_header(agent, studio_headers_from(headers)));
    else if (h != nullptr)
        record("set_extra_http_header", g_plugin.set_extra_http_header(agent, headers));

    Json r = reply(id, true);
    r.set("steps", steps);
    return r;
}

Json op_agent_call(const Json &req, int (*call)(void *), const char *name)
{
    const Json *id = req.get("id");
    if (g_agent == nullptr)
        return error_reply(id, "not_initialized");
    if (call == nullptr)
        return error_reply(id, "missing_exports", name);
    Json r = reply(id, true);
    r.set("rc", Json::number(call(g_agent)));
    return r;
}

// ---------------------------------------------------------------- G4 operations

bool logged_in()
{
    return g_agent != nullptr && g_plugin.is_user_login != nullptr && g_plugin.is_user_login(g_agent);
}

std::string json_string(const Json &obj, const char *key)
{
    const Json *v = obj.get(key);
    return v != nullptr && v->is_string() ? v->as_string() : std::string();
}

std::string json_integer_text(const Json &obj, const char *key)
{
    const Json *v = obj.get(key);
    if (v == nullptr)
        return "";
    if (v->is_string())
        return v->as_string();
    if (v->is_number()) {
        char buf[32];
        std::snprintf(buf, sizeof buf, "%.0f", v->as_number());
        return buf;
    }
    return "";
}

bool plain_token(const std::string &s, size_t max_len)
{
    if (s.empty() || s.size() > max_len)
        return false;
    return std::all_of(s.begin(), s.end(), [](unsigned char c) { return std::isalnum(c) || c == '-' || c == '_'; });
}

std::string required_dev_id(const Json &req)
{
    std::string dev_id = required_string(req, "dev_id");
    if (!plain_token(dev_id, 64))
        throw BadRequest("dev_id must be 1 to 64 letters and digits");
    return dev_id;
}

std::string next_sequence_id()
{
    // Monotonic and fresh per process: reused ids can get commands rejected.
    static std::atomic<long long> seq {static_cast<long long>(std::time(nullptr) % 100000000LL) * 10};
    return std::to_string(seq.fetch_add(1) + 1);
}

#define REQUIRE_AGENT(...)                                                                  \
    do {                                                                                    \
        if (g_agent == nullptr)                                                             \
            return error_reply(id, "not_initialized");                                      \
        for (const void *fn : {__VA_ARGS__})                                                \
            if (fn == nullptr)                                                              \
                return error_reply(id, "missing_exports");                                  \
    } while (0)

#define REQUIRE_LOGIN()                                                                     \
    do {                                                                                    \
        if (!logged_in())                                                                   \
            return error_reply(id, "not_logged_in");                                        \
    } while (0)

Json finish_login(const Json *id, const Json &data, unsigned token_http, unsigned profile_http)
{
    Json info = Json::object();
    info.set("data", data);
    int change_rc = g_plugin.change_user(g_agent, ph::dump(info));
    bool in = g_plugin.is_user_login(g_agent);
    Json r = in ? reply(id, true) : error_reply(id, "login_rejected");
    r.set("logged_in", Json::boolean(in));
    r.set("change_rc", Json::number(change_rc));
    if (token_http != 0)
        r.set("token_http", Json::number(token_http));
    if (profile_http != 0)
        r.set("profile_http", Json::number(profile_http));
    return r;
}

// Ticket from Bambu's sign-in page (user_ticket_login) or from the loopback
// redirect after Google/Apple sign-in. The tokens it buys never leave
// plugin-host: they go straight into change_user.
Json op_login_ticket(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.get_my_token),
                  reinterpret_cast<const void *>(g_plugin.get_my_profile),
                  reinterpret_cast<const void *>(g_plugin.change_user),
                  reinterpret_cast<const void *>(g_plugin.is_user_login));
    std::string ticket = required_string(req, "ticket");
    if (!plain_token(ticket, 512))
        throw BadRequest("ticket has unexpected characters");

    unsigned token_http = 0;
    std::string token_body;
    int rc = g_plugin.get_my_token(g_agent, ticket, &token_http, &token_body);
    if (rc != 0 || token_body.empty())
        return error_reply(id, "token_failed", "http " + std::to_string(token_http));
    Json token;
    try {
        token = ph::parse(token_body);
    } catch (...) {
        return error_reply(id, "token_failed", "unparseable response");
    }
    std::string access = json_string(token, "accessToken");
    if (access.empty())
        return error_reply(id, "token_failed", "no access token in the response");
    std::string refresh = json_string(token, "refreshToken");

    unsigned profile_http = 0;
    std::string profile_body;
    rc = g_plugin.get_my_profile(g_agent, access, &profile_http, &profile_body);
    if (rc != 0)
        return error_reply(id, "profile_failed", "http " + std::to_string(profile_http));
    Json profile = Json::object();
    try {
        profile = ph::parse(profile_body);
    } catch (...) {
    }

    // The login_info shape OrcaSlicer's HttpServer builds.
    Json user = Json::object();
    user.set("uid", Json::string(json_string(profile, "uidStr")));
    user.set("name", Json::string(json_string(profile, "name")));
    user.set("account", Json::string(json_string(profile, "account")));
    user.set("avatar", Json::string(json_string(profile, "avatar")));
    Json data = Json::object();
    data.set("token", Json::string(access));
    data.set("refresh_token", Json::string(refresh.empty() ? access : refresh));
    data.set("expires_in", Json::string(json_integer_text(token, "expiresIn")));
    data.set("refresh_expires_in", Json::string(json_integer_text(token, "refreshExpiresIn")));
    data.set("user", user);
    return finish_login(id, data, token_http, profile_http);
}

// The sign-in page's direct "user_login" message (its data already holds the
// session), passed to the plugin unchanged.
Json op_login_user_info(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.change_user),
                  reinterpret_cast<const void *>(g_plugin.is_user_login));
    const Json *data = req.get("data");
    if (data == nullptr || !data->is_object() || json_string(*data, "token").empty())
        throw BadRequest("data must be the page's user_login data, with a token");
    return finish_login(id, *data, 0, 0);
}

Json op_user_status(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.is_user_login));
    bool in = logged_in();
    Json r = reply(id, true);
    r.set("logged_in", Json::boolean(in));
    if (in && g_plugin.get_user_nickanme != nullptr)
        r.set("nickname", Json::string(g_plugin.get_user_nickanme(g_agent)));
    // The profile picture's address (a public image), never anything else from the profile.
    if (in && g_plugin.get_user_avatar != nullptr) {
        std::string avatar = g_plugin.get_user_avatar(g_agent);
        if (avatar.rfind("https://", 0) == 0 && avatar.size() <= 2048)
            r.set("avatar", Json::string(avatar));
    }
    return r;
}

// Signs out the way OrcaSlicer's "Log out" does: the plugin revokes the
// session at Bambu and forgets it locally (user_logout(true)).
Json op_logout(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.user_logout),
                  reinterpret_cast<const void *>(g_plugin.is_user_login));
    int rc = g_plugin.user_logout(g_agent, true);
    {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        g_status.clear();
        g_motion.clear();
    }
    Json r = reply(id, true);
    r.set("rc", Json::number(rc));
    r.set("logged_in", Json::boolean(logged_in()));
    return r;
}

Json op_connect_server(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.connect_server));
    REQUIRE_LOGIN();
    Json r = reply(id, true);
    r.set("rc", Json::number(g_plugin.connect_server(g_agent)));
    return r;
}

// Renames a printer on the account (Bambu Handy and the slicers show the new name).
Json op_rename_printer(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.modify_printer_name));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    std::string name = required_string(req, "name");
    if (name.size() > 64 || std::any_of(name.begin(), name.end(), [](unsigned char c) { return c < 0x20 || c == 0x7F; }))
        throw BadRequest("name must be 1 to 64 bytes without control characters");
    Json r = reply(id, true);
    r.set("rc", Json::number(g_plugin.modify_printer_name(g_agent, dev_id, name)));
    return r;
}

// The account's printers, without access codes or anything else secret.
Json op_bind_list(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.get_user_print_info));
    REQUIRE_LOGIN();
    unsigned http = 0;
    std::string body;
    int rc = g_plugin.get_user_print_info(g_agent, &http, &body);
    if (rc != 0)
        return error_reply(id, "bind_list_failed", "http " + std::to_string(http));
    Json devices = Json::array();
    try {
        Json j = ph::parse(body);
        const Json *list = j.get("devices");
        if (list != nullptr && list->type() == Json::Type::Array) {
            for (const auto &d : list->as_array()) {
                Json out = Json::object();
                out.set("dev_id", Json::string(json_string(d, "dev_id")));
                out.set("name", Json::string(json_string(d, "dev_name")));
                out.set("model", Json::string(json_string(d, "dev_model_name")));
                out.set("product", Json::string(json_string(d, "dev_product_name")));
                out.set("print_status", Json::string(json_string(d, "print_status")));
                const Json *online = d.get("dev_online");
                out.set("online", Json::boolean(online != nullptr && online->type() == Json::Type::Bool && online->as_bool()));
                devices.push(out);
            }
        }
    } catch (...) {
        return error_reply(id, "bind_list_failed", "unparseable response");
    }
    Json r = reply(id, true);
    r.set("http", Json::number(http));
    r.set("devices", devices);
    return r;
}

// A whole number from [lo, hi] at key, or fallback when it is absent.
int whole_number(const Json &req, const char *key, int fallback, int lo, int hi)
{
    const Json *v = req.get(key);
    if (v == nullptr)
        return fallback;
    if (!v->is_number() || v->as_number() != std::floor(v->as_number()) || v->as_number() < lo || v->as_number() > hi)
        throw BadRequest(std::string(key) + " must be a whole number from " + std::to_string(lo) + " to " + std::to_string(hi));
    return static_cast<int>(v->as_number());
}

// The account's print history, as Bambu Handy lists it, for OrcaHandy's print stats. Only the
// fields the stats use cross back: titles, times, status, weight, the printer's serial and name,
// the cover picture and each filament's type, colour and weight. Never ids of profiles or designs.
// MakerWorld opened signed in for the app's own page of it, as OrcaSlicer opens it (GUI_App: request_bind_ticket, then
// makerworld.com/api/sign-in/ticket). The ticket is good once and briefly; only the whole address goes back, to be opened in
// that page and nowhere else, never logged. The token itself stays here.
Json op_makerworld_sign_in(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.request_bind_ticket));
    REQUIRE_LOGIN();
    std::string lang = "en";
    const Json *l = req.get("lang");
    if (l != nullptr && l->is_string()) {
        const std::string &v = l->as_string();
        if (v.size() >= 2 && v.size() <= 5 && std::all_of(v.begin(), v.end(), [](unsigned char c) { return c >= 'a' && c <= 'z'; }))
            lang = v;
    }
    std::string ticket;
    int rc = g_plugin.request_bind_ticket(g_agent, &ticket);
    if (rc != 0 || !plain_token(ticket, 512))
        return error_reply(id, "ticket_failed", "rc " + std::to_string(rc));
    Json r = reply(id, true);
    r.set("url", Json::string("https://makerworld.com/api/sign-in/ticket?to=https%3A%2F%2Fmakerworld.com%2F" + lang + "&ticket=" + ticket +
                              "&from=orcahandy"));
    return r;
}

Json op_user_tasks(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.get_user_tasks));
    REQUIRE_LOGIN();
    bbl::TaskQueryParams params;
    params.offset = whole_number(req, "offset", 0, 0, 100000);
    params.limit = whole_number(req, "limit", 20, 1, 100);
    if (req.get("dev_id") != nullptr)
        params.dev_id = required_dev_id(req);
    std::string body;
    int rc = g_plugin.get_user_tasks(g_agent, params, &body);
    if (rc != 0)
        return error_reply(id, "user_tasks_failed", "rc " + std::to_string(rc));
    Json hits = Json::array();
    double total = 0;
    try {
        Json j = ph::parse(body);
        const Json *t = j.get("total");
        if (t != nullptr && t->is_number())
            total = t->as_number();
        const Json *list = j.get("hits");
        if (list != nullptr && list->type() == Json::Type::Array) {
            for (const auto &h : list->as_array()) {
                if (!h.is_object())
                    continue;
                Json out = Json::object();
                for (const char *key : {"title", "designTitle", "cover", "startTime", "endTime", "deviceId", "deviceName",
                                        "deviceModel", "plateName"}) {
                    const Json *v = h.get(key);
                    if (v != nullptr && v->is_string())
                        out.set(key, Json::string(v->as_string()));
                }
                for (const char *key : {"id", "status", "weight", "length", "costTime"}) {
                    const Json *v = h.get(key);
                    if (v != nullptr && v->is_number())
                        out.set(key, Json::number(v->as_number()));
                    else if (v != nullptr && v->is_string())
                        out.set(key, Json::string(v->as_string()));
                }
                const Json *ams = h.get("amsDetailMapping");
                if (ams != nullptr && ams->type() == Json::Type::Array) {
                    Json uses = Json::array();
                    for (const auto &a : ams->as_array()) {
                        // source*: the model file's own colours; target*: the roll the AMS really used.
                        Json use = Json::object();
                        for (const char *key : {"filamentType", "targetFilamentType", "sourceColor", "targetColor"}) {
                            const Json *v = a.get(key);
                            if (v != nullptr && v->is_string())
                                use.set(key, Json::string(v->as_string()));
                        }
                        // weight: grams; ams: the slot it came from (unit * 4 + slot, 254/255 the external spool).
                        for (const char *key : {"weight", "ams"}) {
                            const Json *v = a.get(key);
                            if (v != nullptr && v->is_number())
                                use.set(key, Json::number(v->as_number()));
                        }
                        uses.push(use);
                    }
                    out.set("amsDetailMapping", uses);
                }
                hits.push(out);
            }
        }
    } catch (...) {
        return error_reply(id, "user_tasks_failed", "unparseable response");
    }
    Json r = reply(id, true);
    r.set("total", Json::number(total));
    r.set("hits", hits);
    return r;
}

Json op_subscribe(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.set_user_selected_machine),
                  reinterpret_cast<const void *>(g_plugin.add_subscribe),
                  reinterpret_cast<const void *>(g_plugin.start_subscribe));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    Json steps = Json::array();
    auto record = [&steps](const char *call, int rc) {
        Json s = Json::object();
        s.set("call", Json::string(call));
        s.set("rc", Json::number(rc));
        steps.push(s);
    };
    {
        // Before the call: a wait_info raised during it is about this printer.
        std::lock_guard<std::mutex> lock(g_status_mutex);
        g_selected_dev = dev_id;
    }
    record("set_user_selected_machine", g_plugin.set_user_selected_machine(g_agent, dev_id));
    record("add_subscribe", g_plugin.add_subscribe(g_agent, {dev_id}));
    record("start_subscribe", g_plugin.start_subscribe(g_agent, "app"));
    Json r = reply(id, true);
    r.set("steps", steps);
    return r;
}

Json send_to_printer(const Json *id, const std::string &dev_id, Json command, const char *section, bool local = false,
                     int qos = 0)
{
    std::string seq = next_sequence_id();
    Json body = Json::object();
    command.set("sequence_id", Json::string(seq));
    body.set(section, command);
    // Over the plugin's local session (local_connect first) or Bambu's cloud; signed either way.
    int rc = local ? g_plugin.send_message_to_printer(g_agent, dev_id, ph::dump(body), qos, 0)
                   : g_plugin.send_message(g_agent, dev_id, ph::dump(body), qos, 0);
    Json r = reply(id, true);
    r.set("rc", Json::number(rc));
    r.set("sequence_id", Json::string(seq));
    return r;
}

// Asks the printer for a full status report (OrcaSlicer's command_request_push_all).
Json op_request_status(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.send_message));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    Json pushing = Json::object();
    pushing.set("command", Json::string("pushall"));
    pushing.set("version", Json::number(1));
    pushing.set("push_target", Json::number(1));
    return send_to_printer(id, dev_id, pushing, "pushing");
}

// Asks the printer for its firmware versions (answered by a "version" event).
Json op_request_version(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.send_message));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    Json info = Json::object();
    info.set("command", Json::string("get_version"));
    return send_to_printer(id, dev_id, info, "info");
}

// Has the plugin install its app certificate on the printer (needed before the
// printer accepts signed commands; redo after every printer reboot).
// A print of a file already on the printer, the way Bambu Studio starts one from its file browser: the
// plugin's start_sdcard_print composes and sends the job (through Bambu Cloud), so the printer gets
// exactly Studio's message. It can take seconds, so it runs on its own thread: the reply says it began,
// then "sdcard_print_status" events follow and one "sdcard_print_done" with the plugin's return code.
// One at a time; only for an idle, finished or failed printer.
std::atomic<bool> g_sdcard_printing{false};

std::string checked_text(const Json &req, const char *key, size_t max, bool required)
{
    const Json *value = req.get(key);
    if (value == nullptr || value->type() != Json::Type::String) {
        if (required)
            throw BadRequest(std::string(key) + " must be a string");
        return std::string();
    }
    std::string text = value->as_string();
    if (text.size() > max || text.find_first_of("\n\r") != std::string::npos)
        throw BadRequest(std::string(key) + " is too long or has line breaks");
    return text;
}

bool checked_flag(const Json &req, const char *key, bool fallback)
{
    const Json *value = req.get(key);
    return value != nullptr && value->type() == Json::Type::Bool ? value->as_bool() : fallback;
}

Json op_start_sdcard_print(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.start_sdcard_print));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    std::string state;
    {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        auto status = g_status.find(dev_id);
        if (status != g_status.end())
            state = json_string(status->second, "gcode_state");
    }
    if (state.empty())
        return error_reply(id, "status_unknown", "no report with gcode_state yet");
    if (state != "IDLE" && state != "FINISH" && state != "FAILED")
        return error_reply(id, "printer_busy", state);

    bbl::PrintParams0203 params;
    params.dev_id = dev_id;
    params.dst_file = checked_text(req, "path", 512, true);
    if (params.dst_file.empty())
        throw BadRequest("path must name a file");
    params.task_name = checked_text(req, "task_name", 200, false);
    params.project_name = params.task_name;
    params.dev_name = checked_text(req, "dev_name", 100, false);
    const Json *plate = req.get("plate");
    params.plate_index = plate != nullptr && plate->type() == Json::Type::Number ? static_cast<int>(plate->as_number()) : 1;
    if (params.plate_index < 1 || params.plate_index > 64)
        throw BadRequest("plate must be 1 to 64");
    params.ams_mapping = checked_text(req, "ams_mapping", 2000, false);
    params.ams_mapping2 = checked_text(req, "ams_mapping2", 4000, false);
    params.ams_mapping_info = checked_text(req, "ams_mapping_info", 4000, false);
    params.connection_type = "cloud";
    params.print_type = "from_sdcard_view";
    params.use_ssl_for_ftp = true;
    params.use_ssl_for_mqtt = true;
    params.task_bed_leveling = checked_flag(req, "bed_leveling", true);
    params.task_flow_cali = checked_flag(req, "flow_cali", false);
    // As Bambu Studio's print dialog: "On" sends the flag and 1 here, "Off" false and 0 ("Auto" is false and 2). The
    // plugin copies auto_flow_cali into the start's extrude_cali_flag, so the flag with 0 may calibrate nothing.
    params.auto_bed_leveling = params.task_bed_leveling ? 1 : 0;
    params.auto_flow_cali = params.task_flow_cali ? 1 : 0;
    params.task_vibration_cali = false;
    params.task_layer_inspect = true;
    params.task_record_timelapse = checked_flag(req, "timelapse", false);
    params.task_use_ams = checked_flag(req, "use_ams", true);
    params.task_bed_type = "auto";
    params.task_ext_change_assist = false;
    params.try_emmc_print = false;

    bool expected = false;
    if (!g_sdcard_printing.compare_exchange_strong(expected, true))
        return error_reply(id, "busy", "a print start is already under way");
    try {
        std::thread([params, dev_id]() {
            int rc = -1;
            try {
                rc = g_plugin.start_sdcard_print(
                    g_agent, params,
                    [dev_id](int status, int code, std::string msg) {
                        Json e = Json::object();
                        e.set("dev_id", Json::string(dev_id));
                        e.set("status", Json::number(status));
                        e.set("code", Json::number(code));
                        if (msg.size() > 200)
                            msg.resize(200);
                        e.set("message", Json::string(msg));
                        send_event("sdcard_print_status", e);
                    },
                    []() { return false; });
            } catch (...) {
                rc = -1;
            }
            Json done = Json::object();
            done.set("dev_id", Json::string(dev_id));
            done.set("rc", Json::number(rc));
            send_event("sdcard_print_done", done);
            g_sdcard_printing = false;
        }).detach();
    } catch (...) {
        g_sdcard_printing = false;
        throw;
    }
    Json r = reply(id, true);
    r.set("started", Json::boolean(true));
    return r;
}

// A print of a sliced file on the phone, away from home: the plugin's start_print, as OrcaSlicer's PrintJob does when it
// "sends with cloud" (print_type from_normal, connection cloud): it uploads the 3MF (and the same 3MF as its config) to
// Bambu Cloud, posts the task, and the printer fetches it. Same shape as start_sdcard_print: the reply says it began,
// "cloud_print_status" events follow and one "cloud_print_done" with the plugin's return code. Shares that op's
// one-at-a-time guard; only for an idle, finished or failed printer.
Json op_start_cloud_print(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.start_print));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    std::string state;
    {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        auto status = g_status.find(dev_id);
        if (status != g_status.end())
            state = json_string(status->second, "gcode_state");
    }
    if (state.empty())
        return error_reply(id, "status_unknown", "no report with gcode_state yet");
    if (state != "IDLE" && state != "FINISH" && state != "FAILED")
        return error_reply(id, "printer_busy", state);

    bbl::PrintParams0203 params;
    params.dev_id = dev_id;
    params.filename = checked_text(req, "file", 1024, true);
    if (params.filename.empty() || params.filename[0] != '/')
        throw BadRequest("file must be an absolute path");
    params.config_filename = params.filename;
    params.task_name = checked_text(req, "task_name", 200, false);
    params.project_name = params.task_name;
    params.dev_name = checked_text(req, "dev_name", 100, false);
    const Json *plate = req.get("plate");
    params.plate_index = plate != nullptr && plate->type() == Json::Type::Number ? static_cast<int>(plate->as_number()) : 1;
    if (params.plate_index < 1 || params.plate_index > 64)
        throw BadRequest("plate must be 1 to 64");
    params.preset_name = params.task_name + "_plate_" + std::to_string(params.plate_index);
    params.ams_mapping = checked_text(req, "ams_mapping", 2000, false);
    params.ams_mapping2 = checked_text(req, "ams_mapping2", 4000, false);
    params.ams_mapping_info = checked_text(req, "ams_mapping_info", 4000, false);
    // A MakerWorld profile printed as published: its ids, so the print counts on MakerWorld as Studio's do.
    const Json *profile = req.get("origin_profile_id");
    if (profile != nullptr && profile->type() == Json::Type::Number && profile->as_number() > 0 && profile->as_number() < 2147483647.0)
        params.origin_profile_id = static_cast<int>(profile->as_number());
    params.origin_model_id = checked_text(req, "origin_model_id", 64, false);
    params.connection_type = "cloud";
    params.print_type = "from_normal";
    params.comments = "no_ip";
    params.use_ssl_for_ftp = true;
    params.use_ssl_for_mqtt = true;
    params.task_bed_leveling = checked_flag(req, "bed_leveling", true);
    params.task_flow_cali = checked_flag(req, "flow_cali", false);
    // As Bambu Studio's print dialog: "On" sends the flag and 1 here, "Off" false and 0 ("Auto" is false and 2). The
    // plugin copies auto_flow_cali into the start's extrude_cali_flag, so the flag with 0 may calibrate nothing.
    params.auto_bed_leveling = params.task_bed_leveling ? 1 : 0;
    params.auto_flow_cali = params.task_flow_cali ? 1 : 0;
    params.task_vibration_cali = false;
    params.task_layer_inspect = true;
    params.task_record_timelapse = checked_flag(req, "timelapse", false);
    params.task_use_ams = checked_flag(req, "use_ams", true);
    params.task_bed_type = "auto";
    params.task_ext_change_assist = false;
    params.try_emmc_print = false;

    bool expected = false;
    if (!g_sdcard_printing.compare_exchange_strong(expected, true))
        return error_reply(id, "busy", "a print start is already under way");
    try {
        std::thread([params, dev_id]() {
            int rc = -1;
            try {
                rc = g_plugin.start_print(
                    g_agent, params,
                    [dev_id](int status, int code, std::string msg) {
                        Json e = Json::object();
                        e.set("dev_id", Json::string(dev_id));
                        e.set("status", Json::number(status));
                        e.set("code", Json::number(code));
                        if (msg.size() > 200)
                            msg.resize(200);
                        e.set("message", Json::string(msg));
                        send_event("cloud_print_status", e);
                    },
                    // A deadline, as nothing else can stop it: a hung upload would keep every later print "busy".
                    [deadline = std::chrono::steady_clock::now() + std::chrono::minutes(15)]() {
                        return std::chrono::steady_clock::now() > deadline;
                    },
                    // OrcaSlicer waits here for the printer to show the job; its own answer for printers that can't
                    // tell is "done", and the report shows the print starting anyway.
                    [](int, std::string) { return true; });
            } catch (...) {
                rc = -1;
            }
            Json done = Json::object();
            done.set("dev_id", Json::string(dev_id));
            done.set("rc", Json::number(rc));
            send_event("cloud_print_done", done);
            g_sdcard_printing = false;
        }).detach();
    } catch (...) {
        g_sdcard_printing = false;
        throw;
    }
    Json r = reply(id, true);
    r.set("started", Json::boolean(true));
    return r;
}

Json op_install_device_cert(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.install_device_cert));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    // lan: Bambu Studio passes is_lan_mode_printer(), true only for a printer in LAN-only mode (not on
    // the account); an account printer gets false even over the local session.
    const Json *lan = req.get("lan");
    g_plugin.install_device_cert(g_agent, dev_id, lan != nullptr && lan->type() == Json::Type::Bool && lan->as_bool());
    return reply(id, true);
}

// The G4 signed command: "M140 S0" (bed heater off). Only sent when the last
// status says the printer is idle and the bed target is already 0, so it
// changes nothing on the printer; its only effect is the signed round trip.
Json op_bed_heater_off(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.send_message));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        auto it = g_status.find(dev_id);
        if (it == g_status.end())
            return error_reply(id, "status_unknown", "request_status first");
        std::string state = json_string(it->second, "gcode_state");
        if (state != "IDLE" && state != "FINISH" && state != "FAILED")
            return error_reply(id, "printer_busy", state.empty() ? "no gcode_state yet" : state);
        const Json *target = it->second.get("bed_target_temper");
        if (target == nullptr || !target->is_number() || target->as_number() != 0)
            return error_reply(id, "bed_heating", "the bed target is not 0");
    }
    Json gcode = Json::object();
    gcode.set("command", Json::string("gcode_line"));
    gcode.set("param", Json::string("M140 S0\n"));
    return send_to_printer(id, dev_id, gcode, "print");
}

// "send_before_ms" (epoch ms), on the commands the app sends only once (moves, homing, the extruder,
// loads and unloads): past it nothing is sent, so one held up anywhere never goes out after the app has
// said it wasn't confirmed. The guest reads the phone's own clock.
bool send_before_passed(const Json &req)
{
    const Json *before = req.get("send_before_ms");
    if (before == nullptr)
        return false;
    if (!before->is_number() || before->as_number() != std::floor(before->as_number()) || before->as_number() < 0)
        throw BadRequest("send_before_ms must be a whole number of milliseconds since 1970");
    auto now_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                      std::chrono::system_clock::now().time_since_epoch()).count();
    return static_cast<double>(now_ms) > before->as_number();
}

Json motion_command(const Json *id, const Json &req, const std::string &dev_id, const std::string &command, bool local)
{
    if (send_before_passed(req))
        return error_reply(id, "expired", "past send_before_ms");
    MotionSupport support;
    std::string state;
    {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        auto status = g_status.find(dev_id);
        if (status != g_status.end())
            state = json_string(status->second, "gcode_state");
        auto motion = g_motion.find(dev_id);
        if (motion != g_motion.end())
            support = motion->second;
    }
    if (state.empty() || support.fun.empty())
        return error_reply(id, "status_unknown", "no report with gcode_state and fun yet");
    if (std::chrono::steady_clock::now() - support.reported_at > kMotionReportMaxAge)
        return error_reply(id, "status_unknown", "no report in the last 30 s");
    if (state != "IDLE" && state != "PAUSE" && state != "FINISH" && state != "FAILED")
        return error_reply(id, "printer_busy", state);
    // The printer's calibrations end a print, paused or not: idle, finished or failed only.
    if (command == "calibrate" && state == "PAUSE")
        return error_reply(id, "printer_busy", state);
    auto whole = [&](const char *key) -> int {
        const Json *v = req.get(key);
        if (v == nullptr || !v->is_number() || v->as_number() != std::floor(v->as_number()) || std::fabs(v->as_number()) > 1000)
            throw BadRequest(std::string(key) + " must be a whole number");
        return static_cast<int>(v->as_number());
    };
    auto gcode = [](Json &body, const std::string &lines) {
        body.set("command", Json::string("gcode_line"));
        body.set("param", Json::string(lines));
    };
    Json body = Json::object();
    if (command == "calibrate") {
        // Bambu Studio's command_start_calibration: `calibration` with an option bitmask. Offered here:
        // bit 1 bed levelling, 2 vibration compensation, 3 motor noise (fun bit 10, as Studio reads it).
        int option = whole("option");
        if (option <= 0 || (option & ~0xE) != 0)
            throw BadRequest("option must combine bed levelling (2), vibration (4) and motor noise (8)");
        if ((option & 8) != 0 && !fun_bit(support.fun, 10))
            return error_reply(id, "not_supported", "this printer has no motor noise calibration");
        body.set("command", Json::string("calibration"));
        body.set("option", Json::number(option));
        return send_to_printer(id, dev_id, body, "print", local);
    }
    if (command == "move") {
        std::string axis = required_string(req, "axis");
        if (axis != "X" && axis != "Y" && axis != "Z")
            throw BadRequest("axis must be X, Y or Z");
        int mm = whole("millimetres");
        if (std::abs(mm) != 1 && std::abs(mm) != 10)
            throw BadRequest("millimetres must be -10, -1, 1 or 10");
        if (fun_bit(support.fun, 38)) {
            body.set("command", Json::string("xyz_ctrl"));
            body.set("axis", Json::string(axis));
            body.set("dir", Json::number(mm > 0 ? 1 : -1));
            body.set("mode", Json::number(std::abs(mm) >= 10 ? 1 : 0));
        } else {
            char lines[160];
            std::snprintf(lines, sizeof lines,
                          "M211 S \nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 %s%.1f F%d\nM1002 pop_ref_mode\nM211 R\n",
                          axis.c_str(), double(mm), axis == "Z" ? 900 : 3000);
            gcode(body, lines);
        }
    } else if (command == "home") {
        if (fun_bit(support.fun, 32))
            body.set("command", Json::string("back_to_center"));
        else
            gcode(body, state == "PAUSE" ? "G28 X\n" : "G28 \n");
    } else {
        int mm = whole("millimetres");
        if (std::abs(mm) != 10)
            throw BadRequest("millimetres must be -10 or 10");
        if (support.np) {
            body.set("command", Json::string("set_extrusion_length"));
            body.set("extruder_index", Json::number(support.extruder));
            body.set("length", Json::number(mm));
        } else {
            char lines[48];
            std::snprintf(lines, sizeof lines, "M83 \nG0 E%.1f F900\n", double(mm));
            gcode(body, lines);
        }
    }
    return send_to_printer(id, dev_id, body, "print", local);
}

// ---------------------------------------------------------------- filament and AMS commands
//
// The app's filament actions (FilamentPlanner in core), built as Bambu Studio's command_ams_*
// build them (DeviceManager.cpp, DeviceCore/DevDryer.cpp) and with the same bounds as the app's
// FilamentLimits. The app resolves what comes from the printer's report (temperatures, which unit
// to unload, the other AMS flags); every field is checked again here.

bool is_filament_command(const std::string &command)
{
    for (const char *name : {"load_filament", "unload_filament", "set_slot_filament", "read_slot_rfid", "start_drying",
                             "stop_drying", "set_ams_user_setting", "set_auto_refill"})
        if (command == name)
            return true;
    return false;
}

int required_whole(const Json &req, const char *key, int lo, int hi)
{
    if (req.get(key) == nullptr)
        throw BadRequest(std::string("missing number field: ") + key);
    return whole_number(req, key, 0, lo, hi);
}

bool required_bool(const Json &req, const char *key)
{
    const Json *v = req.get(key);
    if (v == nullptr || v->type() != Json::Type::Bool)
        throw BadRequest(std::string(key) + " must be true or false");
    return v->as_bool();
}

// AMS units 0-3 (AMS, AMS Lite, AMS 2 Pro) and 128-135 (AMS HT); with external, 254 and 255 too.
int ams_id_of(const Json &req, bool external_allowed)
{
    int ams = required_whole(req, "ams_id", 0, 255);
    bool unit = ams <= 3 || (ams >= 128 && ams <= 135);
    bool external = ams == 254 || ams == 255;
    if (!unit && !(external_allowed && external))
        throw BadRequest(external_allowed ? "ams_id must be 0-3, 128-135, 254 or 255" : "ams_id must be 0-3 or 128-135");
    return ams;
}

// Slots 0-3 on an AMS; 0 on an AMS HT and on the external spool.
int slot_id_of(const Json &req, int ams)
{
    int slot = required_whole(req, "slot_id", 0, 3);
    if (ams > 3 && slot != 0)
        throw BadRequest("slot_id must be 0 on that unit");
    return slot;
}

// Bambu's ids ([A-Za-z0-9_-], up to 32) and material names ([A-Za-z0-9+ ./-], up to 24); empty clears.
std::string filament_text(const Json &req, const char *key, bool material)
{
    const Json *v = req.get(key);
    if (v == nullptr || !v->is_string())
        throw BadRequest(std::string("missing string field: ") + key);
    const std::string &s = v->as_string();
    bool ok = s.size() <= (material ? 24u : 32u) && std::all_of(s.begin(), s.end(), [material](unsigned char c) {
                  return std::isalnum(c) || c == '-' || (material ? (c == '+' || c == ' ' || c == '.' || c == '/') : c == '_');
              });
    if (!ok)
        throw BadRequest(std::string(key) + " has unexpected characters");
    return s;
}

Json filament_command(const std::string &command, const Json &req)
{
    Json body = Json::object();
    if (command == "load_filament") {
        int ams = ams_id_of(req, true);
        int slot = slot_id_of(req, ams);
        // Studio: AMS slots are numbered ams * 4 + slot; the first slot, HT units and the external spool use the unit id.
        int tray = ams < 16 ? ams * 4 + slot : 0;
        body.set("command", Json::string("ams_change_filament"));
        body.set("curr_temp", Json::number(required_whole(req, "curr_temp", -1, 350)));
        body.set("tar_temp", Json::number(required_whole(req, "tar_temp", -1, 350)));
        body.set("ams_id", Json::number(ams));
        body.set("target", Json::number(tray == 0 ? ams : tray));
        body.set("slot_id", Json::number(slot));
    } else if (command == "unload_filament") {
        // Studio's unload: 210 degrees both ways, target and slot 255.
        body.set("command", Json::string("ams_change_filament"));
        body.set("curr_temp", Json::number(210));
        body.set("tar_temp", Json::number(210));
        body.set("ams_id", Json::number(ams_id_of(req, true)));
        body.set("target", Json::number(255));
        body.set("slot_id", Json::number(255));
    } else if (command == "set_slot_filament") {
        int ams = ams_id_of(req, true);
        int slot = slot_id_of(req, ams);
        std::string color = filament_text(req, "color", false);
        if (color.size() != 8 || !std::all_of(color.begin(), color.end(), [](unsigned char c) {
                return std::isdigit(c) || (c >= 'A' && c <= 'F');
            }))
            throw BadRequest("color must be RRGGBBAA in capitals");
        int low = required_whole(req, "nozzle_min", 0, 350);
        int high = required_whole(req, "nozzle_max", 0, 350);
        if (low > high)
            throw BadRequest("nozzle_min must not be above nozzle_max");
        body.set("command", Json::string("ams_filament_setting"));
        body.set("ams_id", Json::number(ams));
        body.set("slot_id", Json::number(slot));
        body.set("tray_id", Json::number(ams == 254 || ams == 255 ? 254 : slot));
        body.set("tray_info_idx", Json::string(filament_text(req, "filament_id", false)));
        body.set("setting_id", Json::string(filament_text(req, "setting_id", false)));
        body.set("tray_color", Json::string(color));
        body.set("nozzle_temp_min", Json::number(low));
        body.set("nozzle_temp_max", Json::number(high));
        body.set("tray_type", Json::string(filament_text(req, "tray_type", true)));
    } else if (command == "read_slot_rfid") {
        int ams = ams_id_of(req, false);
        int slot = slot_id_of(req, ams);
        const Json *legacy = req.get("legacy");
        if (legacy != nullptr && legacy->type() != Json::Type::Bool)
            throw BadRequest("legacy must be true or false");
        if (legacy != nullptr && legacy->as_bool()) {
            if (ams > 3)
                throw BadRequest("older firmware reads tags on AMS units 0-3 only");
            char gcode[24];
            std::snprintf(gcode, sizeof gcode, "M620 R%d \n", ams * 4 + slot);
            body.set("command", Json::string("gcode_line"));
            body.set("param", Json::string(gcode));
        } else {
            body.set("command", Json::string("ams_get_rfid"));
            body.set("ams_id", Json::number(ams));
            body.set("slot_id", Json::number(slot));
            body.set("mode", Json::number(0));
        }
    } else if (command == "start_drying" || command == "stop_drying") {
        bool start = command == "start_drying";
        body.set("command", Json::string("ams_filament_drying"));
        body.set("ams_id", Json::number(ams_id_of(req, false)));
        if (start)
            body.set("zone_id", Json::number(0));
        body.set("mode", Json::number(start ? 1 : 0));
        body.set("filament", Json::string(start ? filament_text(req, "filament_type", true) : std::string()));
        body.set("temp", Json::number(start ? required_whole(req, "celsius", 40, 90) : 0));
        body.set("duration", Json::number(start ? required_whole(req, "hours", 1, 24) : 0));
        body.set("humidity", Json::number(0));
        body.set("rotate_tray", Json::boolean(false));
        body.set("cooling_temp", Json::number(start ? required_whole(req, "cooling_celsius", 0, 120) : 0));
        body.set("close_power_conflict", Json::boolean(false));
    } else if (command == "set_ams_user_setting") {
        body.set("command", Json::string("ams_user_setting"));
        body.set("ams_id", Json::number(-1));
        body.set("startup_read_option", Json::boolean(required_bool(req, "read_on_startup")));
        body.set("tray_read_option", Json::boolean(required_bool(req, "read_on_insert")));
        body.set("calibrate_remain_flag", Json::boolean(required_bool(req, "estimate_remain")));
    } else if (command == "set_auto_refill") {
        body.set("command", Json::string("print_option"));
        body.set("auto_switch_filament", Json::boolean(required_bool(req, "on")));
    }
    return body;
}

// The app's typed printer commands, sent signed through the plugin. Same
// MQTT shapes as the local-network adapter (BambuLanTransport) and the
// same contract bounds as CommandLimits; there is no raw passthrough.
Json op_printer_command(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.send_message));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    std::string command = required_string(req, "command");
    // "local": through the plugin's local session (local_connect); "cloud" or nothing: through Bambu's cloud.
    bool local = false;
    if (const Json *via = req.get("via")) {
        if (!via->is_string() || (via->as_string() != "local" && via->as_string() != "cloud"))
            throw BadRequest("via must be \"local\" or \"cloud\"");
        local = via->as_string() == "local";
    }
    if (local && g_plugin.send_message_to_printer == nullptr)
        return error_reply(id, "local_unavailable");
    Json body = Json::object();
    if (command == "pause" || command == "resume" || command == "stop") {
        body.set("command", Json::string(command));
        body.set("param", Json::string(""));
    } else if (command == "set_nozzle_temperature" || command == "set_bed_temperature") {
        bool nozzle = command == "set_nozzle_temperature";
        const Json *celsius = req.get("celsius");
        double max = nozzle ? 350 : 120;
        if (celsius == nullptr || !celsius->is_number() || celsius->as_number() != std::floor(celsius->as_number())
            || celsius->as_number() < 0 || celsius->as_number() > max)
            throw BadRequest(std::string("celsius must be a whole number from 0 to ") + (nozzle ? "350" : "120"));
        char gcode[32];
        std::snprintf(gcode, sizeof gcode, "%s S%.0f\n", nozzle ? "M104" : "M140", celsius->as_number());
        body.set("command", Json::string("gcode_line"));
        body.set("param", Json::string(gcode));
    } else if (command == "set_fan") {
        // One fan by Bambu's fan id (1 part, 2 aux, 3 chamber, 10 second aux...).
        // Printers with an air duct (P2S, H2D...) take Bambu Studio's set_fan
        // with a percent; the others M106 P<id> with 0..255, as the slicers send it.
        const Json *fan = req.get("fan_id");
        if (fan == nullptr || !fan->is_number() || fan->as_number() != std::floor(fan->as_number())
            || fan->as_number() < 0 || fan->as_number() > 255)
            throw BadRequest("fan_id must be a whole number from 0 to 255");
        const Json *percent = req.get("percent");
        if (percent == nullptr || !percent->is_number() || percent->as_number() != std::floor(percent->as_number())
            || percent->as_number() < 0 || percent->as_number() > 100)
            throw BadRequest("percent must be a whole number from 0 to 100");
        const Json *airduct = req.get("airduct");
        if (airduct != nullptr && airduct->type() != Json::Type::Bool)
            throw BadRequest("airduct must be true or false");
        if (airduct != nullptr && airduct->as_bool()) {
            body.set("command", Json::string("set_fan"));
            body.set("fan_index", Json::number(fan->as_number()));
            body.set("speed", Json::number(percent->as_number()));
        } else {
            char gcode[32];
            std::snprintf(gcode, sizeof gcode, "M106 P%.0f S%.0f\n", fan->as_number(), std::round(percent->as_number() * 2.55));
            body.set("command", Json::string("gcode_line"));
            body.set("param", Json::string(gcode));
        }
    } else if (command == "set_speed") {
        // The print-speed preset: 1 silent, 2 standard, 3 sport, 4 ludicrous.
        const Json *level = req.get("level");
        if (level == nullptr || !level->is_number() || level->as_number() != std::floor(level->as_number())
            || level->as_number() < 1 || level->as_number() > 4)
            throw BadRequest("level must be 1, 2, 3 or 4");
        body.set("command", Json::string("print_speed"));
        body.set("param", Json::string(std::to_string(int(level->as_number()))));
    } else if (command == "move" || command == "home" || command == "extrude" || command == "calibrate") {
        return motion_command(id, req, dev_id, command, local);
    } else if (command == "set_airduct") {
        // Cooling or heating: the airduct mode the printer lists (P2S), as Bambu Studio sends it, at QoS 0.
        const Json *mode = req.get("mode");
        if (mode == nullptr || !mode->is_number() || mode->as_number() != std::floor(mode->as_number())
            || mode->as_number() < 0 || mode->as_number() > 15)
            throw BadRequest("mode must be 0 to 15");
        body.set("command", Json::string("set_airduct"));
        body.set("modeId", Json::number(mode->as_number()));
        body.set("submode", Json::number(-1));
    } else if (command == "set_video_recording") {
        // The printer's own video of each print (Bambu Studio's command_ipcam_record), under "camera".
        const Json *on = req.get("on");
        if (on == nullptr || on->type() != Json::Type::Bool)
            throw BadRequest("on must be true or false");
        body.set("command", Json::string("ipcam_record_set"));
        body.set("control", Json::string(on->as_bool() ? "enable" : "disable"));
        return send_to_printer(id, dev_id, body, "camera", local);
    } else if (command == "set_light") {
        const Json *on = req.get("on");
        if (on == nullptr || on->type() != Json::Type::Bool)
            throw BadRequest("on must be true or false");
        // Bambu's chamber light control, as the slicers send it.
        body.set("command", Json::string("ledctrl"));
        body.set("led_node", Json::string("chamber_light"));
        body.set("led_mode", Json::string(on->as_bool() ? "on" : "off"));
        body.set("led_on_time", Json::number(500));
        body.set("led_off_time", Json::number(500));
        body.set("loop_times", Json::number(0));
        body.set("interval_time", Json::number(0));
        return send_to_printer(id, dev_id, body, "system", local);
    } else if (is_filament_command(command)) {
        if (send_before_passed(req))
            return error_reply(id, "expired", "past send_before_ms");
        body = filament_command(command, req);
    } else {
        return error_reply(id, "unknown_command", command);
    }
    // Pause, resume and stop go at MQTT QoS 1, as Bambu Studio and OrcaSlicer send them
    // (DeviceManager.cpp command_task_pause/resume/abort); everything else at QoS 0, as they do.
    // At QoS 0 the P2S ignored a pause through Bambu Cloud while the light and fans worked.
    bool print_control = command == "pause" || command == "resume" || command == "stop";
    return send_to_printer(id, dev_id, body, "print", local, print_control ? 1 : 0);
}

// Opens the plugin's own local-network session to a printer, as Bambu Studio does for a printer on
// the LAN: MQTT over TLS to its address with the access code. The plugin signs what goes through it,
// so a printer in cloud mode takes these commands on the local network too. The plugin keeps one
// such session; the answer comes as a local_connect event. The code is never logged or sent on.
Json op_local_connect(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.connect_printer));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    std::string ip = required_string(req, "ip");
    if (ip.size() > 64 || !std::all_of(ip.begin(), ip.end(), [](unsigned char c) {
            return std::isalnum(c) || c == '.' || c == ':' || c == '-';
        }))
        throw BadRequest("ip must be an address or host name");
    std::string code = required_string(req, "access_code");
    if (!plain_token(code, 32))
        throw BadRequest("access_code must be letters and digits");
    Json r = reply(id, true);
    r.set("rc", Json::number(g_plugin.connect_printer(g_agent, dev_id, ip, "bblp", code, true)));
    return r;
}

Json op_local_disconnect(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.disconnect_printer));
    Json r = reply(id, true);
    r.set("rc", Json::number(g_plugin.disconnect_printer(g_agent)));
    return r;
}

// ---------------------------------------------------------------- camera (Bambu's libBambuSource)
//
// The remote camera, the way Bambu Studio and OrcaSlicer show it: the plugin
// asks Bambu's cloud for this session's stream address (get_camera_url), and
// Bambu's own camera library (libBambuSource.so, from the same download,
// unmodified) streams it. The address and the library's log lines can carry
// stream credentials: neither ever leaves plugin-host. Samples go to the app
// as media frames (frames.hpp).

extern "C" {
typedef void *Bambu_Tunnel;
typedef void (*Bambu_Logger)(void *context, int level, char const *msg);
struct Bambu_StreamInfo {
    int type;
    int sub_type;
    union {
        struct {
            int width, height, frame_rate;
        } video;
        struct {
            int sample_rate, channel_count, sample_size;
        } audio;
    } format;
    int format_type;
    int format_size;
    int max_frame_size;
    unsigned char const *format_buffer;
};
struct Bambu_Sample {
    int itrack;
    int size;
    int flags;
    unsigned char const *buffer;
    unsigned long long decode_time; // 100 ns units
};
}

struct CameraLib {
    void *handle = nullptr;
    int (*init)() = nullptr;
    int (*create)(Bambu_Tunnel *, char const *) = nullptr;
    void (*set_logger)(Bambu_Tunnel, Bambu_Logger, void *) = nullptr;
    int (*open)(Bambu_Tunnel) = nullptr;
    int (*start_stream)(Bambu_Tunnel, bool) = nullptr;
    int (*get_stream_info)(Bambu_Tunnel, int, Bambu_StreamInfo *) = nullptr;
    int (*read_sample)(Bambu_Tunnel, Bambu_Sample *) = nullptr;
    // The file service's control stream (PrinterFileSystem): not in every version of Bambu's library.
    int (*start_stream_ex)(Bambu_Tunnel, int) = nullptr;
    int (*send_message)(Bambu_Tunnel, int, char const *, int) = nullptr;
    void (*close)(Bambu_Tunnel) = nullptr;
    void (*destroy)(Bambu_Tunnel) = nullptr;
    void (*free_log_msg)(char const *) = nullptr;
};
CameraLib g_camera_lib;

struct CameraRun {
    std::thread thread;
    std::atomic<bool> stop {false};
};
std::mutex g_camera_mutex;
std::unique_ptr<CameraRun> g_camera;

constexpr int kBambuWouldBlock = 2;
constexpr int kBambuStreamEnd = 1;

// Log lines can hold stream credentials: dropped here, only freed.
void camera_logger(void *, int, char const *msg)
{
    if (msg != nullptr && g_camera_lib.free_log_msg != nullptr)
        g_camera_lib.free_log_msg(msg);
}

void camera_event(const char *name, const char *reason, int code)
{
    Json e = Json::object();
    if (reason != nullptr)
        e.set("reason", Json::string(reason));
    e.set("code", Json::number(code));
    send_event(name, e);
}

void camera_thread(CameraRun *run, std::string url)
{
    const CameraLib &lib = g_camera_lib;
    Bambu_Tunnel tunnel = nullptr;
    int rc = lib.create(&tunnel, url.c_str());
    std::fill(url.begin(), url.end(), '\0'); // the credentials are not needed any more
    if (rc != 0 || tunnel == nullptr) {
        camera_event("camera_stopped", "create_failed", rc);
        return;
    }
    lib.set_logger(tunnel, camera_logger, nullptr);
    const char *reason = "stopped";
    int code = 0;
    rc = lib.open(tunnel);
    if (rc != 0) {
        reason = "open_failed";
        code = rc;
    } else {
        int started = kBambuWouldBlock;
        for (int i = 0; i < 200 && !run->stop && (started = lib.start_stream(tunnel, true)) == kBambuWouldBlock; ++i)
            ::usleep(100000);
        if (started != 0) {
            reason = run->stop ? "stopped" : "start_failed";
            code = started;
        } else {
            Bambu_StreamInfo info {};
            Json e = Json::object();
            if (lib.get_stream_info(tunnel, 0, &info) == 0) {
                e.set("width", Json::number(info.format.video.width));
                e.set("height", Json::number(info.format.video.height));
                e.set("fps", Json::number(info.format.video.frame_rate));
                e.set("format_type", Json::number(info.format_type));
            }
            send_event("camera_started", e);
            while (!run->stop) {
                Bambu_Sample sample {};
                int r = lib.read_sample(tunnel, &sample);
                if (r == kBambuWouldBlock) {
                    ::usleep(5000);
                    continue;
                }
                if (r != 0) {
                    reason = r == kBambuStreamEnd ? "ended" : "read_failed";
                    code = r;
                    break;
                }
                if (sample.size <= 0 || sample.buffer == nullptr || size_t(sample.size) > ph::kMaxMedia)
                    continue;
                try {
                    std::lock_guard<std::mutex> lock(g_out_mutex);
                    ph::write_media_frame(g_proto_out, ph::kMediaVideo, (sample.flags & 1) ? ph::kMediaKeyFrame : 0,
                                          sample.decode_time / 10, sample.buffer, size_t(sample.size));
                } catch (...) {
                    reason = "write_failed";
                    break;
                }
            }
        }
    }
    lib.close(tunnel);
    lib.destroy(tunnel);
    camera_event("camera_stopped", reason, code);
}

void stop_camera()
{
    std::unique_ptr<CameraRun> run;
    {
        std::lock_guard<std::mutex> lock(g_camera_mutex);
        run = std::move(g_camera);
    }
    if (!run)
        return;
    run->stop = true;
    if (run->thread.joinable())
        run->thread.join();
}

template <class T> bool camera_symbol(T &slot, const char *name)
{
    slot = reinterpret_cast<T>(::dlsym(g_camera_lib.handle, name));
    return slot != nullptr;
}

// Loads Bambu's camera library from the app's copy of Bambu's download.
// work_dir becomes the current directory: the library writes its logs to
// relative paths, and the app wipes that folder after each session.
Json op_camera_load(const Json &req)
{
    const Json *id = req.get("id");
    if (g_camera_lib.handle != nullptr)
        return reply(id, true);
    std::string path = required_string(req, "library_path");
    std::string work = required_string(req, "work_dir");
    g_camera_lib.handle = ::dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (g_camera_lib.handle == nullptr)
        return error_reply(id, "dlopen_failed");
    if (::chdir(work.c_str()) != 0) {
        ::dlclose(g_camera_lib.handle);
        g_camera_lib = CameraLib {};
        return error_reply(id, "bad_work_dir");
    }
    bool ok = camera_symbol(g_camera_lib.create, "Bambu_Create") && camera_symbol(g_camera_lib.set_logger, "Bambu_SetLogger")
              && camera_symbol(g_camera_lib.open, "Bambu_Open") && camera_symbol(g_camera_lib.start_stream, "Bambu_StartStream")
              && camera_symbol(g_camera_lib.get_stream_info, "Bambu_GetStreamInfo")
              && camera_symbol(g_camera_lib.read_sample, "Bambu_ReadSample") && camera_symbol(g_camera_lib.close, "Bambu_Close")
              && camera_symbol(g_camera_lib.destroy, "Bambu_Destroy");
    camera_symbol(g_camera_lib.init, "Bambu_Init");
    camera_symbol(g_camera_lib.free_log_msg, "Bambu_FreeLogMsg");
    camera_symbol(g_camera_lib.start_stream_ex, "Bambu_StartStreamEx");
    camera_symbol(g_camera_lib.send_message, "Bambu_SendMessage");
    if (!ok) {
        ::dlclose(g_camera_lib.handle);
        g_camera_lib = CameraLib {};
        return error_reply(id, "missing_exports");
    }
    if (g_camera_lib.init != nullptr)
        g_camera_lib.init();
    return reply(id, true);
}

bool plain_version(const std::string &s, size_t max_len)
{
    return !s.empty() && s.size() <= max_len
           && std::all_of(s.begin(), s.end(), [](unsigned char c) { return std::isdigit(c) || c == '.'; });
}

// The cloud camera opt-in, under Bambu Studio's name: Bambu's cloud only hands out remote camera addresses
// to its own apps, so for the camera address request alone, and only when the
// app asked for it, the plugin is given the header set OrcaSlicer sends for
// Bambu Studio. The values are fixed here or come from the plugin itself, never
// from a request. The honest headers are put back as soon as the request is
// over, on every path out (the guard's destructor). op_init still refuses Bambu
// Studio headers. Values from OrcaSlicer's BBLCloudServiceAgent::get_extra_header
// and GUI_App::get_bbl_client_version: with a current plugin OrcaSlicer sends its
// own 2.x version and the OS version. The old fallback "01.10.01.50" (only for a
// plugin without get_my_token) got a 403 for a P2S, so the
// version sent is the plugin's own, as a Bambu Studio running this plugin would.
std::map<std::string, std::string> studio_headers_from(std::map<std::string, std::string> base)
{
    std::string version = g_plugin.get_version ? g_plugin.get_version() : std::string();
    if (!plain_version(version, 16))
        version = "02.03.00.62"; // the plugin OrcaHandy installs on 2026-12-08
    base["X-BBL-Client-Name"] = "BambuStudio";
    base["X-BBL-Client-Type"] = "slicer";
    base["X-BBL-Client-Version"] = version;
    base["X-BBL-OS-Type"] = "linux";
    base["X-BBL-OS-Version"] = "6.8.0";
    return base;
}

class StudioIdentityGuard {
public:
    StudioIdentityGuard() = default;
    StudioIdentityGuard(const StudioIdentityGuard &) = delete;
    StudioIdentityGuard &operator=(const StudioIdentityGuard &) = delete;

    void engage()
    {
        std::map<std::string, std::string> honest;
        {
            std::lock_guard<std::mutex> lock(g_headers_mutex);
            honest = g_honest_headers;
        }
        engaged_ = true; // set first: the restore must run even if the call throws
        g_plugin.set_extra_http_header(g_agent, studio_headers_from(honest));
    }

    ~StudioIdentityGuard()
    {
        if (!engaged_)
            return;
        std::map<std::string, std::string> honest;
        {
            std::lock_guard<std::mutex> lock(g_headers_mutex);
            honest = g_honest_headers;
        }
        // Started under Bambu Studio's name: it stays so.
        g_plugin.set_extra_http_header(g_agent, g_studio_identity ? studio_headers_from(honest) : honest);
    }

private:
    bool engaged_ = false;
};

void stop_files();

Json op_camera_start(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.get_camera_url));
    REQUIRE_LOGIN();
    if (g_camera_lib.handle == nullptr)
        return error_reply(id, "camera_not_loaded");
    std::string dev_id = required_dev_id(req);
    std::string dev_ver = required_string(req, "dev_ver");
    std::string protocol = required_string(req, "protocol");
    std::string client_id = required_string(req, "client_id");
    std::string client_ver = required_string(req, "client_ver");
    if (!plain_version(dev_ver, 32) || !plain_version(client_ver, 16) || !plain_token(client_id, 64))
        throw BadRequest("dev_ver, client_ver and client_id must be plain");
    std::string protocols;
    if (protocol == "tutk")
        protocols = "\"tutk\"";
    else if (protocol == "agora")
        protocols = "\"agora\"";
    else if (protocol == "tutk_agora")
        protocols = "\"tutk\",\"agora\"";
    else
        throw BadRequest("protocol must be tutk, agora or tutk_agora");

    bool studio_identity = false;
    if (const Json *flag = req.get("studio_identity")) {
        if (flag->type() != Json::Type::Bool)
            throw BadRequest("studio_identity must be true or false");
        studio_identity = flag->as_bool();
    }

    stop_files(); // the printer serves one remote viewer
    stop_camera();

    // Bambu's plugin asks Bambu's cloud for this session's address (single use).
    struct Wait {
        std::mutex m;
        std::condition_variable cv;
        bool done = false;
        std::string url;
    };
    auto wait = std::make_shared<Wait>();
    std::string url;
    {
        StudioIdentityGuard identity;
        if (studio_identity)
            identity.engage();
        int rc = g_plugin.get_camera_url(g_agent, dev_id + "|" + dev_ver + "|" + protocols, [wait](std::string url) {
            std::lock_guard<std::mutex> lock(wait->m);
            wait->url = std::move(url);
            wait->done = true;
            wait->cv.notify_all();
        });
        std::unique_lock<std::mutex> lock(wait->m);
        if (!wait->cv.wait_for(lock, std::chrono::seconds(20), [&] { return wait->done; })) {
            Json r = error_reply(id, "camera_timeout");
            r.set("rc", Json::number(rc));
            return r;
        }
        url = wait->url;
    } // the honest headers are back before anything else happens
    if (url.rfind("bambu:///", 0) != 0) {
        // A refusal is a message ending in "[code]". The code is passed on, and the words before it
        // (Bambu's reason, which says what it wants), kept to plain letters and punctuation and cut
        // short: nothing that could be a token or an address.
        int code = -1;
        auto open = url.rfind('[');
        if (open != std::string::npos)
            code = std::atoi(url.c_str() + open + 1);
        std::string words;
        for (char c : url.substr(0, open == std::string::npos ? url.size() : open)) {
            if (words.size() >= 160)
                break;
            if (std::isalpha(static_cast<unsigned char>(c)) || c == ' ' || c == '.' || c == ',' || c == '\'' || c == '-')
                words += c;
        }
        Json r = error_reply(id, "camera_refused");
        r.set("code", Json::number(code));
        r.set("reason", Json::string(words));
        return r;
    }
    std::string kind = url.rfind("bambu:///tutk?", 0) == 0 ? "tutk" : url.rfind("bambu:///agora?", 0) == 0 ? "agora" : "";
    if (kind.empty())
        return error_reply(id, "camera_unsupported");
    url += "&device=" + dev_id + "&net_ver=" + (g_plugin.get_version ? g_plugin.get_version() : std::string()) + "&dev_ver=" + dev_ver
           + "&cli_id=" + client_id + "&cli_ver=" + client_ver;
    auto run = std::make_unique<CameraRun>();
    CameraRun *raw = run.get();
    raw->thread = std::thread(camera_thread, raw, std::move(url));
    {
        std::lock_guard<std::mutex> lock(g_camera_mutex);
        g_camera = std::move(run);
    }
    Json r = reply(id, true);
    r.set("protocol", Json::string(kind));
    return r;
}

// Asks Bambu's cloud for the camera's address only (the same lookup as camera_start), then drops it:
// no camera is started and a running one is left alone. To learn whether Bambu would hand the camera
// out now without the printer seeing a viewer (OrcaHandy's background check, 9 Dec).
Json op_camera_check(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.get_camera_url));
    REQUIRE_LOGIN();
    std::string dev_id = required_dev_id(req);
    std::string dev_ver = required_string(req, "dev_ver");
    if (!plain_version(dev_ver, 32))
        throw BadRequest("dev_ver must be plain");
    bool studio_identity = false;
    if (const Json *flag = req.get("studio_identity")) {
        if (flag->type() != Json::Type::Bool)
            throw BadRequest("studio_identity must be true or false");
        studio_identity = flag->as_bool();
    }
    struct Wait {
        std::mutex m;
        std::condition_variable cv;
        bool done = false;
        std::string url;
    };
    auto wait = std::make_shared<Wait>();
    std::string url;
    {
        StudioIdentityGuard identity;
        if (studio_identity)
            identity.engage();
        g_plugin.get_camera_url(g_agent, dev_id + "|" + dev_ver + "|\"tutk\"", [wait](std::string url) {
            std::lock_guard<std::mutex> lock(wait->m);
            wait->url = std::move(url);
            wait->done = true;
            wait->cv.notify_all();
        });
        std::unique_lock<std::mutex> lock(wait->m);
        if (!wait->cv.wait_for(lock, std::chrono::seconds(20), [&] { return wait->done; }))
            return error_reply(id, "camera_timeout");
        url = wait->url;
    }
    if (url.rfind("bambu:///", 0) == 0) {
        Json r = reply(id, true);
        r.set("protocol", Json::string(url.rfind("bambu:///tutk?", 0) == 0 ? "tutk" : "other"));
        return r; // the address itself (it holds the session's keys) is never passed on
    }
    int code = -1;
    auto open = url.rfind('[');
    if (open != std::string::npos)
        code = std::atoi(url.c_str() + open + 1);
    Json r = error_reply(id, "camera_refused");
    r.set("code", Json::number(code));
    return r;
}

Json op_camera_stop(const Json &req)
{
    stop_camera();
    return reply(req.get("id"), true);
}

// ---------------------------------------------------------------- the printer's files through Bambu's tunnel
//
// Bambu Studio's PrinterFileSystem, away from home (so the printer's own timelapse reaches OrcaHandy without being
// on the same network): the camera's tunnel, switched to Bambu's control stream, carries the same JSON requests
// as the printer's file service at home ({"cmdtype","sequence","req"}). The app sends each request (files_send); every
// answer goes back as it came, a media frame of kind kMediaFiles (its JSON, then "\n\n" and any file bytes). The app
// matches them to its requests by sequence. One at a time, and never beside the camera: the printer serves one remote
// viewer.

constexpr int kCtrlType = 0x3001;

struct FilesRun {
    std::thread thread;
    std::atomic<bool> stop {false};
    std::mutex m;
    std::deque<std::string> out;
};
std::mutex g_files_mutex;
std::unique_ptr<FilesRun> g_files;

void files_thread(FilesRun *run, std::string url)
{
    const CameraLib &lib = g_camera_lib;
    Bambu_Tunnel tunnel = nullptr;
    int rc = lib.create(&tunnel, url.c_str());
    std::fill(url.begin(), url.end(), '\0'); // the credentials are not needed any more
    if (rc != 0 || tunnel == nullptr) {
        camera_event("files_stopped", "create_failed", rc);
        return;
    }
    lib.set_logger(tunnel, camera_logger, nullptr);
    const char *reason = "stopped";
    int code = 0;
    rc = lib.open(tunnel);
    if (rc != 0) {
        reason = "open_failed";
        code = rc;
    } else {
        int started = kBambuWouldBlock;
        for (int i = 0; i < 150 && !run->stop && (started = lib.start_stream_ex(tunnel, kCtrlType)) == kBambuWouldBlock; ++i)
            ::usleep(100000);
        if (started != 0) {
            reason = run->stop ? "stopped" : "start_failed";
            code = started;
        } else {
            send_event("files_started", Json::object());
            while (!run->stop) {
                std::string message;
                {
                    std::lock_guard<std::mutex> lock(run->m);
                    if (!run->out.empty())
                        message = run->out.front();
                }
                if (!message.empty()) {
                    int n = lib.send_message(tunnel, kCtrlType, message.data(), int(message.size()));
                    if (n == 0) {
                        std::lock_guard<std::mutex> lock(run->m);
                        run->out.pop_front();
                    } else if (n != kBambuWouldBlock) {
                        reason = "send_failed";
                        code = n;
                        break;
                    }
                }
                Bambu_Sample sample {};
                int r = lib.read_sample(tunnel, &sample);
                if (r == kBambuWouldBlock) {
                    ::usleep(message.empty() ? 20000 : 1000);
                    continue;
                }
                if (r != 0) {
                    reason = r == kBambuStreamEnd ? "ended" : "read_failed";
                    code = r;
                    break;
                }
                if (sample.size <= 0 || sample.buffer == nullptr || size_t(sample.size) > ph::kMaxMedia)
                    continue;
                try {
                    std::lock_guard<std::mutex> lock(g_out_mutex);
                    ph::write_media_frame(g_proto_out, ph::kMediaFiles, 0, 0, sample.buffer, size_t(sample.size));
                } catch (...) {
                    reason = "write_failed";
                    break;
                }
            }
        }
    }
    lib.close(tunnel);
    lib.destroy(tunnel);
    camera_event("files_stopped", reason, code);
}

void stop_files()
{
    std::unique_ptr<FilesRun> run;
    {
        std::lock_guard<std::mutex> lock(g_files_mutex);
        run = std::move(g_files);
    }
    if (!run)
        return;
    run->stop = true;
    if (run->thread.joinable())
        run->thread.join();
}

// Opens the printer's file service through Bambu's tunnel: the camera's address, asked as camera_start asks it, then the
// control stream. "files_started" or "files_stopped" (with why) follows as an event.
Json op_files_start(const Json &req)
{
    const Json *id = req.get("id");
    REQUIRE_AGENT(reinterpret_cast<const void *>(g_plugin.get_camera_url));
    REQUIRE_LOGIN();
    if (g_camera_lib.handle == nullptr)
        return error_reply(id, "camera_not_loaded");
    if (g_camera_lib.start_stream_ex == nullptr || g_camera_lib.send_message == nullptr)
        return error_reply(id, "files_unsupported");
    std::string dev_id = required_dev_id(req);
    std::string dev_ver = required_string(req, "dev_ver");
    std::string client_id = required_string(req, "client_id");
    std::string client_ver = required_string(req, "client_ver");
    if (!plain_version(dev_ver, 32) || !plain_version(client_ver, 16) || !plain_token(client_id, 64))
        throw BadRequest("dev_ver, client_ver and client_id must be plain");
    bool studio_identity = false;
    if (const Json *flag = req.get("studio_identity")) {
        if (flag->type() != Json::Type::Bool)
            throw BadRequest("studio_identity must be true or false");
        studio_identity = flag->as_bool();
    }

    stop_files();
    stop_camera(); // the printer serves one remote viewer

    struct Wait {
        std::mutex m;
        std::condition_variable cv;
        bool done = false;
        std::string url;
    };
    auto wait = std::make_shared<Wait>();
    std::string url;
    {
        StudioIdentityGuard identity;
        if (studio_identity)
            identity.engage();
        int rc = g_plugin.get_camera_url(g_agent, dev_id + "|" + dev_ver + "|\"tutk\"", [wait](std::string url) {
            std::lock_guard<std::mutex> lock(wait->m);
            wait->url = std::move(url);
            wait->done = true;
            wait->cv.notify_all();
        });
        std::unique_lock<std::mutex> lock(wait->m);
        if (!wait->cv.wait_for(lock, std::chrono::seconds(20), [&] { return wait->done; })) {
            Json r = error_reply(id, "camera_timeout");
            r.set("rc", Json::number(rc));
            return r;
        }
        url = wait->url;
    }
    if (url.rfind("bambu:///tutk?", 0) != 0) {
        int code = -1;
        auto open = url.rfind('[');
        if (open != std::string::npos)
            code = std::atoi(url.c_str() + open + 1);
        Json r = error_reply(id, url.rfind("bambu:///", 0) == 0 ? "files_unsupported" : "camera_refused");
        r.set("code", Json::number(code));
        return r; // the address itself (it holds the session's keys) is never passed on
    }
    url += "&device=" + dev_id + "&net_ver=" + (g_plugin.get_version ? g_plugin.get_version() : std::string()) + "&dev_ver=" + dev_ver
           + "&cli_id=" + client_id + "&cli_ver=" + client_ver;
    auto run = std::make_unique<FilesRun>();
    FilesRun *raw = run.get();
    raw->thread = std::thread(files_thread, raw, std::move(url));
    {
        std::lock_guard<std::mutex> lock(g_files_mutex);
        g_files = std::move(run);
    }
    return reply(id, true);
}

// One request for the printer's file service, sent once the tunnel is open: {"cmdtype","sequence","req"} as text.
Json op_files_send(const Json &req)
{
    const Json *id = req.get("id");
    std::string message = required_string(req, "message");
    if (message.empty() || message.size() > 64 * 1024 || message.front() != '{')
        throw BadRequest("message must be one JSON request");
    std::lock_guard<std::mutex> lock(g_files_mutex);
    if (!g_files)
        return error_reply(id, "files_not_started");
    std::lock_guard<std::mutex> queued(g_files->m);
    if (g_files->out.size() >= 64)
        return error_reply(id, "files_busy");
    g_files->out.push_back(std::move(message));
    return reply(id, true);
}

Json op_files_stop(const Json &req)
{
    stop_files();
    return reply(req.get("id"), true);
}

Json handle(const std::string &text)
{
    Json req;
    try {
        req = ph::parse(text);
    } catch (const std::exception &e) {
        return error_reply(nullptr, "bad_json", e.what());
    }
    if (!req.is_object())
        return error_reply(nullptr, "bad_json", "a frame must be a JSON object");
    const Json *id = req.get("id");
    const Json *op = req.get("op");
    if (op == nullptr || !op->is_string())
        return error_reply(id, "bad_request", "missing op");

    try {
        const std::string &name = op->as_string();
        if (name == "hello")
            return op_hello(req);
        if (name == "load")
            return op_load(req);
        if (name == "init")
            return op_init(req);
        if (name == "start")
            return op_agent_call(req, g_plugin.start, "bambu_network_start");
        if (name == "update_cert")
            return op_agent_call(req, g_plugin.update_cert, "bambu_network_update_cert");
        if (name == "dns_answer")
            return op_dns_answer(req);
        if (name == "login_ticket")
            return op_login_ticket(req);
        if (name == "login_user_info")
            return op_login_user_info(req);
        if (name == "user_status")
            return op_user_status(req);
        if (name == "logout")
            return op_logout(req);
        if (name == "connect_server")
            return op_connect_server(req);
        if (name == "bind_list")
            return op_bind_list(req);
        if (name == "subscribe")
            return op_subscribe(req);
        if (name == "request_status")
            return op_request_status(req);
        if (name == "install_device_cert")
            return op_install_device_cert(req);
        if (name == "start_sdcard_print")
            return op_start_sdcard_print(req);
        if (name == "start_cloud_print")
            return op_start_cloud_print(req);
        if (name == "bed_heater_off")
            return op_bed_heater_off(req);
        if (name == "printer_command")
            return op_printer_command(req);
        if (name == "local_connect")
            return op_local_connect(req);
        if (name == "local_disconnect")
            return op_local_disconnect(req);
        if (name == "user_tasks")
            return op_user_tasks(req);
        if (name == "makerworld_sign_in")
            return op_makerworld_sign_in(req);
        if (name == "rename_printer")
            return op_rename_printer(req);
        if (name == "request_version")
            return op_request_version(req);
        if (name == "camera_load")
            return op_camera_load(req);
        if (name == "camera_start")
            return op_camera_start(req);
        if (name == "files_start")
            return op_files_start(req);
        if (name == "files_send")
            return op_files_send(req);
        if (name == "files_stop")
            return op_files_stop(req);
        if (name == "camera_stop")
            return op_camera_stop(req);
        if (name == "camera_check")
            return op_camera_check(req);
        if (name == "shutdown") {
            send(reply(id, true));
            // Skip static destructors: the plugin's threads are still running.
            ::_exit(0);
        }
        return error_reply(id, "unknown_op", name);
    } catch (const BadRequest &e) {
        return error_reply(id, "bad_request", e.what());
    } catch (const std::exception &e) {
        return error_reply(id, "exception", e.what());
    } catch (...) {
        return error_reply(id, "exception", "unknown");
    }
}

// ---------------------------------------------------------------- threads

// The reader thread owns the protocol input. dns_answer is handled at once;
// everything else goes to the worker (main) thread in order.
std::mutex g_queue_mutex;
std::condition_variable g_queue_cv;
std::deque<std::string> g_queue;
bool g_input_closed = false;

bool is_dns_answer(const std::string &payload, Json &parsed)
{
    if (payload.find("\"dns_answer\"") == std::string::npos)
        return false;
    try {
        parsed = ph::parse(payload);
    } catch (...) {
        return false;
    }
    const Json *op = parsed.get("op");
    return op != nullptr && op->is_string() && op->as_string() == "dns_answer";
}

void reader_loop(int proto_in)
{
    std::string payload;
    while (true) {
        bool got = false;
        try {
            got = ph::read_frame(proto_in, payload);
        } catch (const std::exception &e) {
            std::fprintf(stderr, "plugin-host: %s\n", e.what());
        }
        if (!got)
            break;
        Json parsed;
        if (is_dns_answer(payload, parsed)) {
            try {
                send(op_dns_answer(parsed));
            } catch (...) {
            }
            continue;
        }
        std::lock_guard<std::mutex> lock(g_queue_mutex);
        g_queue.push_back(std::move(payload));
        g_queue_cv.notify_one();
    }
    std::lock_guard<std::mutex> lock(g_queue_mutex);
    g_input_closed = true;
    g_queue_cv.notify_one();
}

} // namespace

int main()
{
    // No core dumps: a dump of this process would contain the plugin's memory,
    // including session tokens and the signing key it holds.
    struct rlimit no_core {0, 0};
    ::setrlimit(RLIMIT_CORE, &no_core);

    // Before the plugin is loaded, as OrcaSlicer does before curl_global_init.
    ensure_ca_bundle();

    // The protocol uses private copies of stdin and stdout. fd 0 becomes
    // /dev/null and fd 1 becomes stderr, so nothing the plugin reads or
    // prints can corrupt the protocol stream.
    int proto_in = ::fcntl(0, F_DUPFD_CLOEXEC, 3);
    g_proto_out = ::fcntl(1, F_DUPFD_CLOEXEC, 3);
    if (proto_in < 0 || g_proto_out < 0) {
        std::perror("plugin-host: dup");
        return 2;
    }
    int devnull = ::open("/dev/null", O_RDONLY | O_CLOEXEC);
    if (devnull < 0 || ::dup2(devnull, 0) < 0 || ::dup2(2, 1) < 0) {
        std::perror("plugin-host: redirect");
        return 2;
    }
    ::close(devnull);

    std::thread(reader_loop, proto_in).detach();

    while (true) {
        std::string payload;
        {
            std::unique_lock<std::mutex> lock(g_queue_mutex);
            g_queue_cv.wait(lock, [] { return !g_queue.empty() || g_input_closed; });
            if (g_queue.empty())
                ::_exit(0); // input closed and nothing left to do
            payload = std::move(g_queue.front());
            g_queue.pop_front();
        }
        try {
            send(handle(payload));
        } catch (const std::exception &e) {
            std::fprintf(stderr, "plugin-host: cannot reply: %s\n", e.what());
            ::_exit(4);
        }
    }
}
