// SPDX-License-Identifier: AGPL-3.0-or-later
//
// OrcaHandy's slicing engine driver. It runs OrcaSlicer's libslic3r the way OrcaSlicer's own
// command line does (src/OrcaSlicer.cpp, CLI::run) for one model, one plate and one filament,
// without the desktop GUI classes that command line depends on. The preset merge follows
// OrcaMicro's engine (github.com/whoxllm/OrcaMicro, native/bridge/engine.cpp, AGPL-3.0); the
// Bambu .gcode.3mf follows OrcaSlicer's PartPlateList::store_to_3mf_structure and
// CLI::export_project.
//
// One request in, one result out, as JSON:
//   orcahandy-slicer request.json
// Progress goes to stdout as JSON lines ({"event":"progress",...}); the last line is
// {"event":"done","ok":true,...} or {"event":"done","ok":false,"stage":...,"error":...}.
// The engine's own log goes to <work_dir>/engine.log.
//
// Version 1 requests slice one `model`, centred on the plate, with one `filament`. Version 2
// adds `objects` (each placed by its own transform, with a spool and settings
// of its own), `filaments` (several spools, merged as OrcaSlicer's PresetBundle does), the prime
// tower's place, flushing volumes and `output_preview` (preview.bin, the layer preview's moves).
//
// The same file builds the command line (for the QEMU stepping stone) and,
// later, the library behind the native Android engine.

#include <algorithm>
#include <array>
#include <cctype>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <exception>
#include <fstream>
#include <iostream>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <sstream>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#include <boost/filesystem.hpp>
#include <boost/log/expressions.hpp>
#include <boost/log/trivial.hpp>
#include <boost/log/utility/setup/console.hpp>
#include <boost/regex.hpp>
#include <nlohmann/json.hpp>

#include "libslic3r/libslic3r.h"
#include "libslic3r/Config.hpp"
#include "libslic3r/ExtrusionEntity.hpp"
#include "libslic3r/FlushVolCalc.hpp"
#include "libslic3r/Format/bbs_3mf.hpp"
#include "libslic3r/GCode/GCodeProcessor.hpp"
#include "libslic3r/GCode/ThumbnailData.hpp"
#include "libslic3r/Geometry.hpp"
#include "libslic3r/Model.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/PrintConfig.hpp"
#include "libslic3r/Thread.hpp"
#include "libslic3r/Utils.hpp"
#include "libslic3r_version.h"

#if defined(__linux__) && defined(__x86_64__)
#include <asm/unistd.h>
#include <csignal>
#include <ucontext.h>

// Android's app sandbox (seccomp) kills a process with SIGSYS for system calls apps may not make,
// and glibc makes a few of those, some already while it starts, before any constructor runs. The
// program answers them itself, in the signal handler (see translate()).
// The guard is installed by the program's own entry point (orcahandy_entry, -e at link time), before
// glibc's _start: so only raw system calls, no TLS, no stack protector. Each refused call is written
// to stderr once, which the app keeps with a failed slice. Seen on the x86-64 emulator (Android 17):
// set_robust_list (273) and mkdir (83).
extern "C" {
__attribute__((no_stack_protector)) static long raw_syscall4(long n, long a, long b, long c, long d)
{
    long ret;
    register long r10 asm("r10") = d;
    asm volatile("syscall" : "=a"(ret) : "a"(n), "D"(a), "S"(b), "d"(c), "r"(r10) : "rcx", "r11", "memory");
    return ret;
}

// glibc on x86-64 still makes the old path calls (mkdir, open, access, unlink…), which Android lets
// apps make only in their "…at" form. Those are made here in that form; anything else answers ENOSYS
// (set_robust_list, rseq, clone3, faccessat2…), which glibc copes with.
__attribute__((no_stack_protector)) static long translate(long nr, const greg_t *r, bool &done)
{
    const long AT_FDCWD = -100, AT_SYMLINK_NOFOLLOW = 0x100, AT_REMOVEDIR = 0x200;
    const long a = r[REG_RDI], b = r[REG_RSI], c = r[REG_RDX], d = r[REG_R10];
    done = true;
    switch (nr) {
    case __NR_open: return raw_syscall4(__NR_openat, AT_FDCWD, a, b, c);
    case __NR_creat: return raw_syscall4(__NR_openat, AT_FDCWD, a, 01 | 0100 | 01000 /* O_WRONLY|O_CREAT|O_TRUNC */, b);
    case __NR_stat: return raw_syscall4(__NR_newfstatat, AT_FDCWD, a, b, 0);
    case __NR_lstat: return raw_syscall4(__NR_newfstatat, AT_FDCWD, a, b, AT_SYMLINK_NOFOLLOW);
    case __NR_access: return raw_syscall4(__NR_faccessat, AT_FDCWD, a, b, 0);
    case __NR_mkdir: return raw_syscall4(__NR_mkdirat, AT_FDCWD, a, b, 0);
    case __NR_rmdir: return raw_syscall4(__NR_unlinkat, AT_FDCWD, a, AT_REMOVEDIR, 0);
    case __NR_unlink: return raw_syscall4(__NR_unlinkat, AT_FDCWD, a, 0, 0);
    case __NR_rename: return raw_syscall4(__NR_renameat, AT_FDCWD, a, AT_FDCWD, b);
    case __NR_link: {
        long ret;
        register long r10 asm("r10") = b;
        register long r8 asm("r8") = 0;
        asm volatile("syscall" : "=a"(ret) : "a"(long(__NR_linkat)), "D"(AT_FDCWD), "S"(a), "d"(AT_FDCWD), "r"(r10), "r"(r8) : "rcx", "r11", "memory");
        return ret;
    }
    case __NR_symlink: return raw_syscall4(__NR_symlinkat, a, AT_FDCWD, b, 0);
    case __NR_readlink: return raw_syscall4(__NR_readlinkat, AT_FDCWD, a, b, c);
    case __NR_chmod: return raw_syscall4(__NR_fchmodat, AT_FDCWD, a, b, 0);
    case __NR_chown: case __NR_lchown: {
        long ret;
        register long r10 asm("r10") = c;
        register long r8 asm("r8") = nr == __NR_lchown ? AT_SYMLINK_NOFOLLOW : 0;
        asm volatile("syscall" : "=a"(ret) : "a"(long(__NR_fchownat)), "D"(AT_FDCWD), "S"(a), "d"(b), "r"(r10), "r"(r8) : "rcx", "r11", "memory");
        return ret;
    }
    case __NR_pipe: return raw_syscall4(__NR_pipe2, a, 0, 0, 0);
    case __NR_dup2:
        if (a == b) // dup2 onto itself only checks the descriptor
            return raw_syscall4(__NR_fcntl, a, 1 /* F_GETFD */, 0, 0) < 0 ? -EBADF : b;
        return raw_syscall4(__NR_dup3, a, b, 0, 0);
    case __NR_poll: {
        struct { long sec, nsec; } ts = {c / 1000, (c % 1000) * 1000000};
        long ret;
        register long r10 asm("r10") = 0;
        register long r8 asm("r8") = 8;
        asm volatile("syscall" : "=a"(ret) : "a"(long(__NR_ppoll)), "D"(a), "S"(b), "d"(c < 0 ? 0 : long(&ts)), "r"(r10), "r"(r8) : "rcx", "r11", "memory");
        return ret;
    }
    case __NR_epoll_create: return raw_syscall4(__NR_epoll_create1, 0, 0, 0, 0);
    case __NR_epoll_wait: {
        long ret;
        register long r10 asm("r10") = d;
        register long r8 asm("r8") = 0;
        register long r9 asm("r9") = 8;
        asm volatile("syscall" : "=a"(ret) : "a"(long(__NR_epoll_pwait)), "D"(a), "S"(b), "d"(c), "r"(r10), "r"(r8), "r"(r9) : "rcx", "r11", "memory");
        return ret;
    }
    case __NR_inotify_init: return raw_syscall4(__NR_inotify_init1, 0, 0, 0, 0);
    case __NR_eventfd: return raw_syscall4(__NR_eventfd2, a, 0, 0, 0);
    default: done = false; return -ENOSYS;
    }
}

__attribute__((no_stack_protector)) static void on_sigsys(int, siginfo_t *info, void *context)
{
    greg_t *regs = static_cast<ucontext_t *>(context)->uc_mcontext.gregs;
    const long nr = info->si_syscall;
    bool translated = false;
    regs[REG_RAX] = translate(nr, regs, translated);
    // Each refused call is noted once: "seccomp: syscall 83 made in its *at form" or "… answered ENOSYS".
    static unsigned char seen[512];
    if (nr < 0 || nr >= 512 || seen[nr])
        return;
    seen[nr] = 1;
    char line[64] = {'s', 'e', 'c', 'c', 'o', 'm', 'p', ':', ' ', 's', 'y', 's', 'c', 'a', 'l', 'l', ' '};
    long n = 17;
    char digits[12];
    int d = 0;
    for (unsigned long v = unsigned(nr); d == 0 || v != 0; v /= 10)
        digits[d++] = char('0' + v % 10);
    while (d > 0)
        line[n++] = digits[--d];
    const char *tail = translated ? " made in its *at form\n" : " answered ENOSYS\n";
    while (*tail)
        line[n++] = *tail++;
    raw_syscall4(__NR_write, 2, long(line), n, 0);
}

void orcahandy_sigreturn();
asm(".text\n.globl orcahandy_sigreturn\n.type orcahandy_sigreturn,@function\norcahandy_sigreturn:\n"
    "  mov $15, %rax\n  syscall\n");  // rt_sigreturn

__attribute__((no_stack_protector, used)) void orcahandy_install_guard()
{
    struct {
        void (*action)(int, siginfo_t *, void *);
        unsigned long flags;
        void (*restorer)();
        unsigned long mask;
    } sa = {on_sigsys, SA_SIGINFO | SA_NODEFER | 0x04000000 /* SA_RESTORER */, orcahandy_sigreturn, 0};
    raw_syscall4(__NR_rt_sigaction, SIGSYS, long(&sa), 0, 8);
}

// glibc's pthread_create and posix_spawn call clone3 with every signal blocked, so the guard can't
// answer it there: a refused clone3 kills the process (seen on the emulator). This program's own
// __clone3 replaces glibc's (clone3.o in libc.a) and answers ENOSYS without asking the kernel, so
// glibc makes the thread with clone, as on kernels older than 5.3.
int __clone3(void *, unsigned long, int (*)(void *), void *) __attribute__((used));
int __clone3(void *, unsigned long, int (*)(void *), void *)
{
    errno = ENOSYS;
    return -1;
}

// TBB starts its workers with every signal blocked and leaves them so; a refused call in a worker
// would then kill the process too. Linked with --wrap, these let any code outside glibc block every
// signal but SIGSYS, so the guard always gets its say.
int __real_pthread_sigmask(int how, const sigset_t *set, sigset_t *old);
int __real_sigprocmask(int how, const sigset_t *set, sigset_t *old);
int __wrap_pthread_sigmask(int how, const sigset_t *set, sigset_t *old)
{
    if (set == nullptr || how == SIG_UNBLOCK)
        return __real_pthread_sigmask(how, set, old);
    sigset_t without_sigsys = *set;
    sigdelset(&without_sigsys, SIGSYS);
    return __real_pthread_sigmask(how, &without_sigsys, old);
}
int __wrap_sigprocmask(int how, const sigset_t *set, sigset_t *old)
{
    if (set == nullptr || how == SIG_UNBLOCK)
        return __real_sigprocmask(how, set, old);
    sigset_t without_sigsys = *set;
    sigdelset(&without_sigsys, SIGSYS);
    return __real_sigprocmask(how, &without_sigsys, old);
}

// The real entry point: keep the stack and %rdx exactly as the kernel left them for glibc's _start.
asm(".text\n.globl orcahandy_entry\n.type orcahandy_entry,@function\norcahandy_entry:\n"
    "  mov %rsp, %r14\n  mov %rdx, %r15\n  and $-16, %rsp\n  call orcahandy_install_guard\n"
    "  mov %r14, %rsp\n  mov %r15, %rdx\n  xor %ebp, %ebp\n  jmp _start\n");
}
#endif

// libslic3r's flushing-volume formula (FlushVolCalc.cpp) calls this colour conversion, which
// OrcaSlicer compiles into its GUI (src/slic3r/Utils/ColorSpaceConvert.cpp); a copy of it.
// r, g and b from 0 to 1; h from 0 to 360, s and v from 0 to 1.
void RGB2HSV(float r, float g, float b, float *h, float *s, float *v)
{
    float Cmax = std::max(std::max(r, g), b);
    float Cmin = std::min(std::min(r, g), b);
    float delta = Cmax - Cmin;

    if (std::abs(delta) < 0.001)
        *h = 0.f;
    else if (Cmax == r)
        *h = 60.f * std::fmod((g - b) / delta, 6.f);
    else if (Cmax == g)
        *h = 60.f * ((b - r) / delta + 2);
    else
        *h = 60.f * ((r - g) / delta + 4);

    if (std::abs(Cmax) < 0.001)
        *s = 0.f;
    else
        *s = delta / Cmax;

    *v = Cmax;
}

namespace orcahandy {
namespace {

using json = nlohmann::json;
namespace fs = boost::filesystem;
using namespace Slic3r;

std::mutex g_out_mutex;

void emit(const json &line)
{
    std::lock_guard<std::mutex> lock(g_out_mutex);
    std::cout << line.dump() << std::endl;
}

void progress(int percent, const std::string &text)
{
    emit(json{{"event", "progress"}, {"percent", std::clamp(percent, 0, 100)}, {"text", text}});
}

// An error tagged with the stage it came from, so the app can explain it.
class EngineError : public std::runtime_error
{
public:
    EngineError(std::string stage, const std::string &message) : std::runtime_error(message), stage(std::move(stage)) {}
    std::string stage;
};

struct LoadedPreset
{
    DynamicPrintConfig config;
    std::string name;
    std::string filament_id;
    std::string setting_id;
};

// Presets arrive flattened (tools/slicer/flatten_profiles.py resolves `inherits` and `include`
// the way PresetBundle does), so each file stands alone.
LoadedPreset load_preset(const std::string &path, const std::string &expected_type)
{
    if (!fs::exists(path))
        throw EngineError("config", "The " + expected_type + " preset file is missing: " + path);
    LoadedPreset preset;
    std::map<std::string, std::string> key_values;
    std::string reason;
    preset.config.load_from_json(path, ForwardCompatibilitySubstitutionRule::Enable, key_values, reason);
    if (!reason.empty())
        throw EngineError("config", "Could not read the " + expected_type + " preset: " + reason);
    if (key_values["type"] != expected_type)
        throw EngineError("config", "Expected a " + expected_type + " preset, but " + path + " is a '" + key_values["type"] + "' preset");
    preset.name = key_values["name"];
    preset.filament_id = key_values["filament_id"];
    preset.setting_id = key_values["setting_id"];
    preset.config.normalize_fdm();
    return preset;
}

const std::set<std::string> &bookkeeping_keys()
{
    static const std::set<std::string> keys = {"compatible_prints", "compatible_printers", "model_id", "inherits", "include",
                                               "dev_model_name", "name", "from", "type", "version", "setting_id", "instantiation",
                                               "filament_id", "description", "renamed_from"};
    return keys;
}

// As the CLI's update_full_config() for a freshly loaded printer or process preset.
void apply_preset(DynamicPrintConfig &full, const DynamicPrintConfig &preset)
{
    for (const std::string &key : preset.keys()) {
        if (bookkeeping_keys().count(key) > 0)
            continue;
        const ConfigOption *source = preset.option(key);
        ConfigOption *target = full.option(key, true);
        if (source == nullptr || target == nullptr)
            throw EngineError("config", "Unknown setting in preset: " + key);
        target->set(source);
    }
}

// As the CLI's filament merge for filament slot 1: vector options are copied, scalars ignored.
void apply_filament(DynamicPrintConfig &full, const DynamicPrintConfig &filament)
{
    for (const std::string &key : filament.keys()) {
        if (bookkeeping_keys().count(key) > 0 || key == "filament_settings_id")
            continue;
        const ConfigOption *source = filament.option(key);
        if (source == nullptr || source->is_scalar())
            continue;
        ConfigOption *target = full.option(key, true);
        if (target == nullptr)
            throw EngineError("config", "Unknown setting in filament preset: " + key);
        target->set(source);
    }
}

void add_unique(std::vector<std::string> &list, const std::string &text)
{
    if (!text.empty() && std::find(list.begin(), list.end(), text) == list.end())
        list.push_back(text);
}

struct BuiltConfig
{
    DynamicPrintConfig config;
    std::string printer_name;
    std::string process_name;
    std::string filament_name;
    // Version 2's `filaments`: several spools, merged as OrcaSlicer's PresetBundle does.
    bool multi_filament = false;
    size_t filament_count = 1;
    // Bambu's id of each filament ("GFA00"), for the AMS mapping; empty: the preset's own id.
    std::vector<std::string> bambu_ids;
};

// "#RRGGBB" or "#RRGGBBAA", as BitmapCache::parse_color4 reads it (alpha 255 when left out).
bool parse_colour(const std::string &text, std::array<unsigned char, 4> &rgba)
{
    rgba = {0, 0, 0, 255};
    if ((text.size() != 7 && text.size() != 9) || text.front() != '#')
        return false;
    const auto digit = [](char c) -> int {
        if (c >= '0' && c <= '9')
            return c - '0';
        if (c >= 'a' && c <= 'f')
            return c - 'a' + 10;
        if (c >= 'A' && c <= 'F')
            return c - 'A' + 10;
        return -1;
    };
    for (size_t i = 0; i < text.size() / 2; ++i) {
        const int high = digit(text[1 + 2 * i]), low = digit(text[2 + 2 * i]);
        if (high < 0 || low < 0)
            return false;
        rgba[i] = static_cast<unsigned char>(high * 16 + low);
    }
    return true;
}

std::string upper(std::string text)
{
    for (char &c : text)
        c = char(std::toupper(static_cast<unsigned char>(c)));
    return text;
}

// Version 1: one filament, as the CLI's filament merge for slot 1.
void apply_single_filament(DynamicPrintConfig &config, const LoadedPreset &filament, const json &request, BuiltConfig &built)
{
    apply_filament(config, filament.config);
    config.option<ConfigOptionStrings>("filament_settings_id", true)->values = {filament.name};
    config.option<ConfigOptionStrings>("filament_ids", true)->values = {filament.filament_id};

    // One filament: every extruder variant of it belongs to filament 1, on extruder 1.
    const size_t variants = std::max<size_t>(1, config.option<ConfigOptionStrings>("filament_extruder_variant", true)->values.size());
    config.option<ConfigOptionInts>("filament_self_index", true)->values.assign(variants, 1);
    config.option<ConfigOptionInts>("filament_map", true)->values = {1};
    if (!config.has("nozzle_volume_type"))
        config.option<ConfigOptionEnumsGeneric>("nozzle_volume_type", true)->values.resize(1, nvtStandard);

    // The spool's own colour (from the AMS slot) rather than the preset's.
    if (request.contains("filament_colour") && request["filament_colour"].is_string())
        config.option<ConfigOptionStrings>("filament_colour", true)->values = {request["filament_colour"].get<std::string>()};

    built.filament_name = filament.name;
    built.filament_count = 1;
    built.bambu_ids = {request.value("filament_bambu_id", std::string())};
}

// One filament's values of a per-filament option, laid out for the merged config: `count` values
// (one per extruder variant the filament defines, or one), or all of them when count is 0. A
// filament preset without the option gets OrcaSlicer's default, an override of a printer setting
// left unset ("nil"), as PresetBundle's default filament preset has it.
std::unique_ptr<ConfigOptionVectorBase> filament_values(const DynamicPrintConfig &filament, const std::string &key, size_t count)
{
    std::unique_ptr<ConfigOptionVectorBase> values;
    const ConfigOption *own = filament.option(key);
    if (own != nullptr && (count == 0 || !static_cast<const ConfigOptionVectorBase *>(own)->empty()))
        values.reset(static_cast<ConfigOptionVectorBase *>(own->clone()));
    else {
        const ConfigOptionDef *def = print_config_def.get(key);
        if (def == nullptr || def->default_value.get() == nullptr)
            throw EngineError("config", "Unknown setting in filament preset: " + key);
        values.reset(static_cast<ConfigOptionVectorBase *>(def->default_value->clone()));
        if (values->nullable() && is_filament_extruder_override_key(key))
            for (size_t i = 0; i < values->size(); ++i)
                values->set_at_to_nil(i);
    }
    if (count == 0 || values->empty())
        return values;
    if (values->size() > count)
        values->resize(count);
    else if (values->size() < count) {
        // The variants the preset leaves out take its first value.
        std::unique_ptr<ConfigOption> first(values->clone());
        values->set_at(first.get(), count - 1, 0);
    }
    return values;
}

// A relative preset path is read from the presets' folder: the one above the machine preset's.
std::string preset_path(const std::string &given, const std::string &machine_path)
{
    const fs::path path(given);
    if (path.is_absolute())
        return given;
    return (fs::path(machine_path).parent_path().parent_path() / path).string();
}

// Version 2: several filaments, merged as PresetBundle::construct_full_config does for slicing
// (apply_extruder false, Plater's background process): every per-filament option holds each
// filament's values one after the other, all its extruder variants included, and
// filament_self_index says which filament each value belongs to. Print::apply then keeps each
// filament's variant for the printer's extruder, as in OrcaSlicer. As in OrcaSlicer's CLI (and
// version 1 here), scalar filament options are left out, and an option that has one value per
// filament takes the preset's first.
void apply_filaments(DynamicPrintConfig &config, const json &list, const std::string &machine_path, BuiltConfig &built)
{
    if (!list.is_array() || list.empty())
        throw EngineError("config", "filaments must list at least one filament");
    const size_t n = list.size();
    if (n > 64)
        throw EngineError("config", "At most 64 filaments can be used, not " + std::to_string(n));

    std::vector<LoadedPreset> presets;
    std::vector<std::string> colours;
    for (size_t i = 0; i < n; ++i) {
        const json &entry = list[i];
        if (!entry.is_object() || !entry.contains("preset") || !entry["preset"].is_string())
            throw EngineError("config", "Filament " + std::to_string(i + 1) + " needs a preset file");
        presets.push_back(load_preset(preset_path(entry["preset"].get<std::string>(), machine_path), "filament"));
        std::string colour = entry.value("colour", std::string());
        if (colour.empty()) {
            const auto *own = presets.back().config.option<ConfigOptionStrings>("default_filament_colour");
            colour = own != nullptr && !own->values.empty() && !own->values.front().empty() ? own->values.front() : "#FFFFFF";
        }
        std::array<unsigned char, 4> rgba;
        if (!parse_colour(colour, rgba))
            throw EngineError("config", "Filament " + std::to_string(i + 1) + ": '" + colour + "' is not a colour like #00AE42");
        colours.push_back(upper(colour));
        built.bambu_ids.push_back(entry.value("bambu_id", std::string()));
    }

    // How many extruder variants each filament defines ("Direct Drive Standard", "… High Flow"…).
    std::vector<size_t> variant_counts(n, 1);
    for (size_t i = 0; i < n; ++i)
        if (const auto *variants = presets[i].config.option<ConfigOptionStrings>("filament_extruder_variant"); variants != nullptr && !variants->values.empty())
            variant_counts[i] = variants->values.size();

    std::set<std::string> keys = {"filament_extruder_variant"};
    for (const LoadedPreset &preset : presets)
        for (const std::string &key : preset.config.keys()) {
            const ConfigOption *option = preset.config.option(key);
            if (bookkeeping_keys().count(key) == 0 && key != "filament_settings_id" && option != nullptr && !option->is_scalar())
                keys.insert(key);
        }
    for (const std::string &key : keys) {
        ConfigOption *target = config.option(key, true);
        if (target == nullptr)
            throw EngineError("config", "Unknown setting in filament preset: " + key);
        auto *merged = dynamic_cast<ConfigOptionVectorBase *>(target);
        if (merged == nullptr)
            continue;
        // The AMS drying data has its own length per filament (set_filament_dev_options).
        const bool as_is = filament_dev_options.count(key) > 0;
        const bool per_variant = filament_options_with_variant.count(key) > 0;
        bool first = true;
        for (size_t i = 0; i < n; ++i) {
            const std::unique_ptr<ConfigOptionVectorBase> values = filament_values(presets[i].config, key, as_is ? 0 : per_variant ? variant_counts[i] : 1);
            if (values->empty())
                continue;
            if (first)
                merged->set(values.get());
            else
                merged->append(values.get());
            first = false;
        }
        if (first)
            merged->clear();
    }

    std::vector<std::string> names, ids;
    std::vector<int> self_index;
    for (size_t i = 0; i < n; ++i) {
        names.push_back(presets[i].name);
        ids.push_back(presets[i].filament_id);
        self_index.insert(self_index.end(), variant_counts[i], int(i + 1));
    }
    config.option<ConfigOptionStrings>("filament_settings_id", true)->values = names;
    config.option<ConfigOptionStrings>("filament_ids", true)->values = ids;
    config.option<ConfigOptionInts>("filament_self_index", true)->values = self_index;

    // The project's per-filament options, as PresetBundle::set_num_filaments sizes them: every
    // filament on extruder 1, standard flow, its colour; none of them a mixed-colour slot.
    config.option<ConfigOptionStrings>("filament_colour", true)->values = colours;
    if (auto *multi = config.option<ConfigOptionStrings>("filament_multi_colour", true))
        multi->values = colours;
    if (auto *types = config.option<ConfigOptionStrings>("filament_colour_type", true))
        types->values.assign(n, "1");
    config.option<ConfigOptionInts>("filament_map", true)->values.assign(n, 1);
    if (auto *nozzles = config.option<ConfigOptionInts>("filament_nozzle_map", true))
        nozzles->values.assign(n, 0);
    if (auto *volumes = config.option<ConfigOptionInts>("filament_volume_map", true))
        volumes->values.assign(n, int(nvtStandard));
    resize_mixed_filament_metadata(config, 0, n);
    for (const char *key : {"support_filament", "support_interface_filament", "wipe_tower_filament"})
        if (auto *filament = dynamic_cast<ConfigOptionInt *>(config.option(key, false)))
            filament->value = std::clamp(filament->value, 0, int(n));

    built.multi_filament = true;
    built.filament_count = n;
    built.filament_name = names.front();
}

std::vector<double> floats_of(const DynamicPrintConfig &config, const std::string &key)
{
    const ConfigOption *option = config.option(key);
    if (const auto *values = dynamic_cast<const ConfigOptionFloatsNullable *>(option))
        return values->values;
    if (const auto *values = dynamic_cast<const ConfigOptionFloats *>(option))
        return values->values;
    return {};
}

std::vector<unsigned char> bools_of(const DynamicPrintConfig &config, const std::string &key)
{
    const ConfigOption *option = config.option(key);
    if (const auto *values = dynamic_cast<const ConfigOptionBoolsNullable *>(option))
        return values->values;
    if (const auto *values = dynamic_cast<const ConfigOptionBools *>(option))
        return values->values;
    return {};
}

std::vector<int> ints_of(const DynamicPrintConfig &config, const std::string &key)
{
    const ConfigOption *option = config.option(key);
    if (const auto *values = dynamic_cast<const ConfigOptionIntsNullable *>(option))
        return values->values;
    if (const auto *values = dynamic_cast<const ConfigOptionInts *>(option))
        return values->values;
    return {};
}

// The merged config with each filament's values for the printer's extruder, as Print::apply and
// the GUI's full_config() have them.
DynamicPrintConfig with_filament_variants(const DynamicPrintConfig &config)
{
    DynamicPrintConfig resolved = config;
    int extruder_count = 1;
    const bool different_extruders = resolved.support_different_extruders(extruder_count);
    std::vector<std::vector<NozzleVolumeType>> volume_types;
    const int volume_type_count = resolved.get_extruder_nozzle_volume_count(extruder_count, volume_types);
    if (extruder_count > 1 || different_extruders || resolved.has_multi_variant_filament()) {
        DynamicPrintConfig original = resolved;
        std::set<std::string> keys = filament_options_with_variant;
        keys.insert("filament_self_index");
        resolved.update_values_to_printer_extruders_for_multiple_filaments(original, extruder_count, volume_type_count, keys, "filament_self_index",
                                                                          "filament_extruder_variant");
    }
    return resolved;
}

// What every flush from a filament starts with: the nozzle's volume, less the filament a long
// retraction at the cutter saves (OrcaSlicer's get_min_flush_volumes, Plater.cpp).
std::vector<int> min_flush_volumes(const DynamicPrintConfig &config, size_t nozzle, size_t filament_count)
{
    const std::vector<double> nozzle_volume = floats_of(config, "nozzle_volume");
    const int nozzle_volume_value = nozzle_volume.empty() ? 0 : int(nozzle_volume[std::min(nozzle, nozzle_volume.size() - 1)]);
    const auto *level = config.option<ConfigOptionInt>("enable_long_retraction_when_cut");
    const int machine_level = level != nullptr ? level->value : 0;
    const std::vector<unsigned char> machine_long = bools_of(config, "long_retractions_when_cut");
    const bool machine_activated = !machine_long.empty() && machine_long[std::min(nozzle, machine_long.size() - 1)] == 1;
    std::vector<double> printer_distance = floats_of(config, "retraction_distances_when_cut");
    if (printer_distance.empty())
        printer_distance.assign(1, 18.0);
    std::vector<double> filament_distance = floats_of(config, "filament_retraction_distances_when_cut");
    std::vector<unsigned char> filament_long = bools_of(config, "filament_long_retractions_when_cut");
    filament_distance.resize(filament_count, filament_distance.empty() ? 18.0 : filament_distance.front());
    filament_long.resize(filament_count, filament_long.empty() ? 0 : filament_long.front());

    std::vector<int> volumes;
    for (size_t i = 0; i < filament_count; ++i) {
        const double printer_length = printer_distance[std::min(nozzle, printer_distance.size() - 1)];
        int retract_length = machine_level && machine_activated ? int(printer_length) : 0;
        if (filament_long[i] == 0)
            retract_length = 0;
        else if (filament_long[i] == 1 && machine_level == LongRectrationLevel::EnableFilament)
            retract_length = !std::isnan(filament_distance[i]) ? int(filament_distance[i]) : int(printer_length);
        volumes.push_back(int(nozzle_volume_value - PI * 1.75 * 1.75 / 4 * retract_length));
    }
    return volumes;
}

// Flushing volumes between the filaments (flush_volumes_matrix, a row per filament flushed out, a
// column per filament flushed in) and their multiplier. Without `flush_volumes` the engine works
// them out from the colours the way OrcaSlicer does for a new project
// (Sidebar::auto_calc_flushing_volumes, the CLI's own copy of it), since no P2S preset carries a matrix.
void apply_flush_volumes(DynamicPrintConfig &config, const json &request, size_t n)
{
    const auto *diameters = config.option<ConfigOptionFloats>("nozzle_diameter");
    const size_t nozzles = std::max<size_t>(1, diameters != nullptr ? diameters->values.size() : 1);
    auto *multiplier = config.option<ConfigOptionFloats>("flush_multiplier", true);
    if (request.contains("flush_multiplier") && !request["flush_multiplier"].is_null()) {
        if (!request["flush_multiplier"].is_number() || request["flush_multiplier"].get<double>() < 0)
            throw EngineError("config", "flush_multiplier must be a number, 0 or more");
        multiplier->values.assign(nozzles, request["flush_multiplier"].get<double>());
    } else
        multiplier->values.resize(nozzles, multiplier->values.empty() ? 1.0 : multiplier->values.front());

    std::vector<double> matrix;
    if (request.contains("flush_volumes") && !request["flush_volumes"].is_null()) {
        const json &given = request["flush_volumes"];
        if (!given.is_array() || given.size() != n * n)
            throw EngineError("config", "flush_volumes must hold " + std::to_string(n * n) + " numbers (" + std::to_string(n) + " × " + std::to_string(n) +
                                            ", a row per filament flushed out)");
        std::vector<double> one;
        for (const json &value : given) {
            if (!value.is_number() || value.get<double>() < 0)
                throw EngineError("config", "flush_volumes must be numbers, 0 or more");
            one.push_back(value.get<double>());
        }
        for (size_t nozzle = 0; nozzle < nozzles; ++nozzle)
            matrix.insert(matrix.end(), one.begin(), one.end());
    } else {
        const DynamicPrintConfig resolved = with_filament_variants(config);
        const std::vector<std::string> colours = config.option<ConfigOptionStrings>("filament_colour", true)->values;
        std::vector<unsigned char> support = bools_of(resolved, "filament_is_support");
        support.resize(n, support.empty() ? 0 : support.front());
        const std::vector<int> datasets = ints_of(config, "nozzle_flush_dataset");
        for (size_t nozzle = 0; nozzle < nozzles; ++nozzle) {
            const std::vector<int> minimum = min_flush_volumes(resolved, nozzle, n);
            const int dataset = datasets.empty() ? 0 : datasets[std::min(nozzle, datasets.size() - 1)];
            for (size_t from = 0; from < n; ++from) {
                std::array<unsigned char, 4> from_rgba;
                parse_colour(colours[std::min(from, colours.size() - 1)], from_rgba);
                for (size_t to = 0; to < n; ++to) {
                    int volume = 0;
                    if (from != to) {
                        if (support[to] == 1)
                            volume = g_flush_volume_to_support;
                        else {
                            std::array<unsigned char, 4> to_rgba;
                            parse_colour(colours[std::min(to, colours.size() - 1)], to_rgba);
                            FlushVolCalculator calculator(minimum[from], g_max_flush_volume, dataset);
                            volume = calculator.calc_flush_vol(from_rgba[3], from_rgba[0], from_rgba[1], from_rgba[2], to_rgba[3], to_rgba[0], to_rgba[1], to_rgba[2]);
                            if (support[from] == 1)
                                volume = std::max(g_min_flush_volume_from_support, volume);
                        }
                    }
                    matrix.push_back(volume);
                }
            }
        }
    }
    config.option<ConfigOptionFloats>("flush_volumes_matrix", true)->values = matrix;
}

BuiltConfig build_config(const json &request, std::vector<std::string> &warnings)
{
    const std::string machine_path = request.at("machine").get<std::string>();
    const LoadedPreset machine = load_preset(machine_path, "machine");
    const LoadedPreset process = load_preset(request.at("process").get<std::string>(), "process");
    // With `filaments` (version 2) the top-level filament, filament_colour and filament_bambu_id are not used.
    const bool several = request.contains("filaments") && !request["filaments"].is_null();
    LoadedPreset filament;
    if (!several)
        filament = load_preset(request.at("filament").get<std::string>(), "filament");

    BuiltConfig built;
    DynamicPrintConfig &config = built.config;
    config = DynamicPrintConfig::full_print_config();

    apply_preset(config, machine.config);
    config.set("printer_settings_id", machine.name, true);
    apply_preset(config, process.config);
    config.set("print_settings_id", process.name, true);
    if (several) {
        apply_filaments(config, request["filaments"], machine_path, built);
        if (!config.has("nozzle_volume_type"))
            config.option<ConfigOptionEnumsGeneric>("nozzle_volume_type", true)->values.resize(1, nvtStandard);
    } else
        apply_single_filament(config, filament, request, built);

    // The prime tower's place on the (first) plate, its front left corner.
    if (request.contains("wipe_tower") && !request["wipe_tower"].is_null()) {
        const json &tower = request["wipe_tower"];
        if (!tower.is_object() || !tower.contains("x") || !tower.contains("y") || !tower["x"].is_number() || !tower["y"].is_number())
            throw EngineError("config", "wipe_tower needs x and y in millimetres");
        for (const char *axis : {"x", "y"}) {
            auto *position = config.option<ConfigOptionFloats>(std::string("wipe_tower_") + axis, true);
            if (position->values.empty())
                position->values = {tower[axis].get<double>()};
            else
                position->values.front() = tower[axis].get<double>();
        }
    }

    // The plate on the printer, e.g. "Textured PEI Plate".
    if (request.contains("bed_type") && request["bed_type"].is_string()) {
        try {
            config.set_deserialize_strict("curr_bed_type", request["bed_type"].get<std::string>());
        } catch (const std::exception &e) {
            throw EngineError("config", "Unknown build plate '" + request["bed_type"].get<std::string>() + "': " + e.what());
        }
    }

    // The settings changed on the phone, as OrcaSlicer's own text values ("15%", "tree(auto)", "3").
    if (request.contains("overrides") && request["overrides"].is_object()) {
        for (const auto &[key, value] : request["overrides"].items()) {
            if (!value.is_string())
                throw EngineError("config", "Setting " + key + " must be given as text");
            try {
                config.set_deserialize_strict(key, value.get<std::string>());
            } catch (const std::exception &e) {
                throw EngineError("config", "Could not use " + key + " = " + value.get<std::string>() + ": " + e.what());
            }
        }
    }

    config.normalize_fdm();
    config.option<ConfigOptionEnum<PrinterTechnology>>("printer_technology", true)->value = ptFFF;

    // Fill every option the presets left out with OrcaSlicer's defaults.
    FullPrintConfig defaults;
    defaults.apply(config, true);
    config.apply(defaults, true);

    if (several || request.contains("flush_volumes") || request.contains("flush_multiplier"))
        apply_flush_volumes(config, request, built.filament_count);

    // OrcaSlicer's GUI only range-checks settings loaded from 3MF files; system presets slice as is.
    for (const auto &[key, problem] : config.validate(true))
        add_unique(warnings, "Preset setting used as is: " + key + ": " + problem);

    built.printer_name = machine.name;
    built.process_name = process.name;
    return built;
}

// The printable area's centre: the P2S's is (128, 128).
Vec2d bed_centre(const DynamicPrintConfig &config)
{
    const auto *area = config.option<ConfigOptionPoints>("printable_area");
    if (area == nullptr || area->values.empty())
        return Vec2d(128., 128.);
    BoundingBoxf box;
    for (const Vec2d &p : area->values)
        box.merge(p);
    return box.center();
}

Model load_model(const std::string &path, const Vec2d &centre, const json &request)
{
    Model model;
    try {
        model = Model::read_from_file(path, nullptr, nullptr, LoadStrategy::LoadModel | LoadStrategy::AddDefaultInstances);
    } catch (const std::exception &e) {
        throw EngineError("model", std::string("Could not read the model: ") + e.what());
    }
    if (model.objects.empty())
        throw EngineError("model", "The model file contains no objects");

    // Name the objects after the file the phone gave, not its temporary copy.
    const std::string display_name = request.value("model_name", std::string());
    if (!display_name.empty())
        for (ModelObject *object : model.objects)
            if (model.objects.size() == 1)
                object->name = display_name;

    model.add_default_instances();
    const double scale = request.value("scale", 1.0);
    if (std::abs(scale - 1.0) > 1e-9)
        for (ModelObject *object : model.objects)
            object->scale(scale);
    model.center_instances_around_point(centre);
    for (ModelObject *object : model.objects)
        object->ensure_on_bed();
    return model;
}

// The settings OrcaSlicer lets an object have of its own (SettingsFactory::get_options for an
// object: the region's and the object's).
const std::set<std::string> &object_setting_keys()
{
    static const std::set<std::string> keys = [] {
        std::set<std::string> out;
        for (const std::string &key : PrintRegionConfig().keys())
            out.insert(key);
        for (const std::string &key : PrintObjectConfig().keys())
            out.insert(key);
        return out;
    }();
    return keys;
}

std::string millimetres(double value)
{
    char text[32];
    std::snprintf(text, sizeof(text), "%.2f", value);
    return text;
}

// 16 numbers, column major, applied to the file's own vertices.
Transform3d read_transform(const json &value, const std::string &label)
{
    if (!value.is_array() || value.size() != 16)
        throw EngineError("model", label + ": transform must be 16 numbers (a 4 × 4 matrix, column major)");
    Transform3d transform = Transform3d::Identity();
    for (int column = 0; column < 4; ++column)
        for (int row = 0; row < 4; ++row) {
            const json &number = value[column * 4 + row];
            if (!number.is_number() || !std::isfinite(number.get<double>()))
                throw EngineError("model", label + ": transform must be 16 numbers (a 4 × 4 matrix, column major)");
            transform.matrix()(row, column) = number.get<double>();
        }
    const auto &m = transform.matrix();
    if (std::abs(m(3, 0)) > 1e-9 || std::abs(m(3, 1)) > 1e-9 || std::abs(m(3, 2)) > 1e-9 || std::abs(m(3, 3) - 1.0) > 1e-9)
        throw EngineError("model", label + ": transform's last row must be 0 0 0 1 (numbers 4, 8, 12 and 16)");
    if (std::abs(transform.linear().determinant()) < 1e-12)
        throw EngineError("model", label + ": transform flattens the object");
    return transform;
}

// Every object must rest on the plate (lowest point at z = 0) and lie inside its printable area:
// the engine doesn't move objects that come with a transform.
void check_on_plate(const ModelObject &object, const std::string &label, const DynamicPrintConfig &config)
{
    const double tolerance = 0.05;
    BoundingBoxf area;
    if (const auto *points = config.option<ConfigOptionPoints>("printable_area"); points != nullptr)
        for (const Vec2d &p : points->values)
            area.merge(p);
    const double height = config.has("printable_height") ? config.opt_float("printable_height") : 0.0;
    for (size_t i = 0; i < object.instances.size(); ++i) {
        const BoundingBoxf3 box = object.instance_bounding_box(i);
        if (std::abs(box.min.z()) > tolerance)
            throw EngineError("validate", label + " isn't resting on the plate: its lowest point is at z = " + millimetres(box.min.z()) +
                                              " mm, and must be at 0");
        if (area.defined && (box.min.x() < area.min.x() - tolerance || box.min.y() < area.min.y() - tolerance ||
                             box.max.x() > area.max.x() + tolerance || box.max.y() > area.max.y() + tolerance))
            throw EngineError("validate", label + " lies outside the printable area: it spans x " + millimetres(box.min.x()) + " to " +
                                              millimetres(box.max.x()) + ", y " + millimetres(box.min.y()) + " to " + millimetres(box.max.y()) +
                                              " mm; the plate is x " + millimetres(area.min.x()) + " to " + millimetres(area.max.x()) + ", y " +
                                              millimetres(area.min.y()) + " to " + millimetres(area.max.y()) + " mm");
        if (height > 0 && box.max.z() > height + tolerance)
            throw EngineError("validate", label + " is " + millimetres(box.max.z()) + " mm tall; this printer prints up to " + millimetres(height) + " mm");
    }
}

// Version 2: each object from its own file, placed by its transform (the instance's
// transformation, applied to the file's vertices), with its spool (`extruder`, 1-based) and its
// own settings. An object without a transform is centred on the plate and dropped onto it, as in
// version 1.
Model load_objects(const json &objects, const DynamicPrintConfig &config, size_t filament_count)
{
    if (!objects.is_array() || objects.empty())
        throw EngineError("model", "objects must list at least one object");
    Model model;
    for (size_t index = 0; index < objects.size(); ++index) {
        const json &entry = objects[index];
        if (!entry.is_object() || !entry.contains("model") || !entry["model"].is_string())
            throw EngineError("model", "Object " + std::to_string(index + 1) + " needs a model file");
        const std::string path = entry["model"].get<std::string>();
        const std::string name = entry.value("name", std::string());
        const std::string label = "Object " + std::to_string(index + 1) + (name.empty() ? std::string() : " (" + name + ")");

        int extruder = 1;
        if (entry.contains("extruder") && !entry["extruder"].is_null()) {
            if (!entry["extruder"].is_number_integer())
                throw EngineError("config", label + ": extruder must be a filament number, 1 for the first");
            extruder = entry["extruder"].get<int>();
        }
        if (extruder < 1 || extruder > int(filament_count))
            throw EngineError("config", label + ": there is no filament " + std::to_string(extruder) + " (the request has " +
                                            std::to_string(filament_count) + (filament_count == 1 ? " filament)" : " filaments)"));

        DynamicPrintConfig settings;
        if (entry.contains("overrides") && !entry["overrides"].is_null()) {
            if (!entry["overrides"].is_object())
                throw EngineError("config", label + ": overrides must be setting names with text values");
            for (const auto &[key, value] : entry["overrides"].items()) {
                if (object_setting_keys().count(key) == 0)
                    throw EngineError("config", label + ": " + key + " is not a setting an object can have of its own" +
                                                    (key == "extruder" ? " (the object's filament is its extruder field)" : ""));
                if (!value.is_string())
                    throw EngineError("config", label + ": setting " + key + " must be given as text");
                try {
                    settings.set_deserialize_strict(key, value.get<std::string>());
                } catch (const std::exception &e) {
                    throw EngineError("config", label + ": could not use " + key + " = " + value.get<std::string>() + ": " + e.what());
                }
            }
        }

        const bool placed = entry.contains("transform") && !entry["transform"].is_null();
        const Transform3d transform = placed ? read_transform(entry["transform"], label) : Transform3d::Identity();

        if (!fs::exists(path))
            throw EngineError("model", label + ": the model file is missing: " + path);
        Model file;
        try {
            file = Model::read_from_file(path, nullptr, nullptr, LoadStrategy::LoadModel | LoadStrategy::AddDefaultInstances);
        } catch (const std::exception &e) {
            throw EngineError("model", label + ": could not read the model: " + e.what());
        }
        if (file.objects.empty())
            throw EngineError("model", label + ": the model file contains no objects");

        for (const ModelObject *source : file.objects) {
            ModelObject *object = model.add_object(*source);
            if (!name.empty() && file.objects.size() == 1)
                object->name = name;
            if (object->instances.empty())
                object->add_instance();
            // A plain mesh file's object comes with one instance that doesn't move it, so the
            // instance's transformation becomes the request's.
            for (ModelInstance *instance : object->instances)
                instance->set_transformation(Geometry::Transformation(transform * instance->get_matrix()));
            object->config.set("extruder", extruder);
            if (!settings.empty())
                object->config.apply(settings);
            object->invalidate_bounding_box();
            if (!placed) {
                const Vec2d centre = bed_centre(config);
                const BoundingBoxf3 box = object->instance_bounding_box(0);
                const Vec3d shift(centre.x() - box.center().x(), centre.y() - box.center().y(), 0.0);
                for (ModelInstance *instance : object->instances)
                    instance->set_offset(instance->get_offset() + shift);
                object->invalidate_bounding_box();
                object->ensure_on_bed();
            }
            check_on_plate(*object, label, config);
        }
    }
    return model;
}

// libvgcode's EGCodeExtrusionRole numbers (OrcaSlicer's LibVGCodeWrapper.cpp, convert()), which
// preview.bin uses for its line types.
uint8_t preview_role(ExtrusionRole role)
{
    switch (role) {
    case erNone: return 0;
    case erPerimeter: return 1;
    case erExternalPerimeter: return 2;
    case erOverhangPerimeter: return 3;
    case erInternalInfill: return 4;
    case erSolidInfill: return 5;
    case erTopSolidInfill: return 6;
    case erIroning: return 7;
    case erBridgeInfill: return 8;
    case erGapFill: return 9;
    case erSkirt: return 10;
    case erSupportMaterial: return 11;
    case erSupportMaterialInterface: return 12;
    case erWipeTower: return 13;
    case erCustom: return 14;
    case erBottomSurface: return 15;
    case erInternalBridgeInfill: return 16;
    case erBrim: return 17;
    case erSupportTransition: return 18;
    case erMixed: return 19;
    default: return 0;
    }
}

#if !defined(__BYTE_ORDER__) || __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
#error "preview.bin is written in this machine's byte order, which must be little endian"
#endif

struct PreviewSize
{
    size_t moves = 0;
    size_t layers = 0;
};

// preview.bin: the G-code's moves as the processor read them after export.
// Arcs are already there as their interpolation points, one move each (process_G2_G3 feeds each
// segment to process_G1 as a move of its own, with the G2/G3 line's id). The points the processor
// inserts inside a move for its actual-speed view (internal_only) lie on that move's own segment
// and carry no time, so they are left out: every move written still starts where the one before
// it ended.
PreviewSize write_preview(const std::string &path, const GCodeProcessorResult &result, size_t extruder_count)
{
    using Move = GCodeProcessorResult::MoveVertex;
    const std::vector<Move> &moves = result.moves;
    const size_t normal = static_cast<size_t>(PrintEstimatedStatistics::ETimeMode::Normal);

    // Layers in the order the moves come, numbered one after the other as libvgcode does. A
    // layer's height is its highest extrusion (else its last move's).
    struct Layer
    {
        float z;
        uint32_t first;
        uint32_t count;
        bool extruded;
    };
    std::vector<Layer> layers;
    size_t kept = 0;
    unsigned int layer_id = UINT_MAX;
    for (const Move &move : moves) {
        if (move.internal_only)
            continue;
        if (layers.empty() || move.layer_id != layer_id) {
            layers.push_back({move.position.z(), uint32_t(kept), 0, false});
            layer_id = move.layer_id;
        }
        Layer &layer = layers.back();
        ++layer.count;
        if (move.type == EMoveType::Extrude) {
            if (!layer.extruded || move.position.z() > layer.z)
                layer.z = move.position.z();
            layer.extruded = true;
        } else if (!layer.extruded)
            layer.z = move.position.z();
        ++kept;
    }
    if (kept > UINT32_MAX)
        throw EngineError("export", "Too many moves for the preview");

    const std::string part = path + ".part";
    std::ofstream out(part, std::ios::binary | std::ios::trunc);
    if (!out)
        throw EngineError("export", "Could not write the preview: " + path);
    std::vector<char> buffer;
    buffer.reserve(1 << 20);
    const auto put = [&buffer](const void *data, size_t size) {
        const char *bytes = static_cast<const char *>(data);
        buffer.insert(buffer.end(), bytes, bytes + size);
    };
    const auto flush = [&buffer, &out](bool always) {
        if (always || buffer.size() >= (1 << 20) - 64) {
            out.write(buffer.data(), std::streamsize(buffer.size()));
            buffer.clear();
        }
    };

    // version, move_count, layer_count, extruder_count
    const uint32_t header[4] = {1, uint32_t(kept), uint32_t(layers.size()), uint32_t(extruder_count)};
    put("OHPV", 4);
    put(header, sizeof(header));
    const float reserved[3] = {0.f, 0.f, 0.f};
    put(reserved, sizeof(reserved));
    for (const Layer &layer : layers) {
        put(&layer.z, 4);
        put(&layer.first, 4);
        put(&layer.count, 4);
    }

    // An arc's moves share its G-code line; the first of them is marked.
    const auto arc_like = [](EMoveType type) { return type == EMoveType::Extrude || type == EMoveType::Travel || type == EMoveType::Wipe; };
    const auto next_kept = [&moves](size_t i) {
        for (++i; i < moves.size(); ++i)
            if (!moves[i].internal_only)
                return i;
        return moves.size();
    };
    double elapsed = 0.0;
    const Move *previous = nullptr;
    for (size_t i = 0; i < moves.size(); ++i) {
        const Move &move = moves[i];
        elapsed += move.time[normal];
        if (move.internal_only)
            continue;
        const size_t after = next_kept(i);
        const Move *next = after < moves.size() ? &moves[after] : nullptr;
        const bool same_as_previous = previous != nullptr && previous->gcode_id == move.gcode_id && previous->type == move.type;
        const bool same_as_next = next != nullptr && next->gcode_id == move.gcode_id && next->type == move.type;
        const bool extrusion = move.type == EMoveType::Extrude;
        const uint8_t head[4] = {uint8_t(move.type), extrusion ? preview_role(move.extrusion_role) : uint8_t(0), uint8_t(move.extruder_id),
                                 uint8_t(arc_like(move.type) && !same_as_previous && same_as_next ? 1 : 0)};
        const float values[7] = {move.position.x(), move.position.y(), move.position.z(), extrusion ? move.width : 0.f,
                                 extrusion ? move.height : 0.f, move.feedrate, float(elapsed)};
        put(head, sizeof(head));
        put(values, sizeof(values));
        flush(false);
        previous = &move;
    }
    flush(true);
    out.close();
    if (!out)
        throw EngineError("export", "Could not write the preview: " + path);
    fs::rename(part, path);
    return {kept, layers.size()};
}

// Each filament's share, from the G-code's statistics: what PlateData::parse_filament_info and
// the G-code's own totals use.
json filaments_used(const GCodeProcessorResult &result)
{
    json used = json::array();
    for (const auto &[id, volume] : result.print_statistics.total_volumes_per_extruder) {
        const double diameter = id < result.filament_diameters.size() ? result.filament_diameters[id] : 1.75;
        const double density = id < result.filament_densities.size() ? result.filament_densities[id] : 1.24;
        const double area = PI * sqr(0.5 * diameter);
        used.push_back(json{{"index", id}, {"weight_g", volume * density * 0.001}, {"length_mm", area > EPSILON ? volume / area : 0.0}});
    }
    return used;
}

void prepare_directories(const json &request)
{
    const std::string resources_dir = request.at("resources_dir").get<std::string>();
    const std::string work_dir = request.at("work_dir").get<std::string>();
    fs::create_directories(work_dir);
    fs::create_directories(fs::path(work_dir) / "data");
    fs::create_directories(fs::path(work_dir) / "tmp");

    // Boost.Log and libslic3r write to stderr; keep that with the job, stdout is for the app.
    std::freopen((fs::path(work_dir) / "engine.log").string().c_str(), "w", stderr);
    // G-code export writes temporary files; Android has no usable /tmp.
    setenv("TMPDIR", (fs::path(work_dir) / "tmp").string().c_str(), 1);

    set_resources_dir(resources_dir);
    set_var_dir((fs::path(resources_dir) / "images").string());
    set_local_dir((fs::path(resources_dir) / "i18n").string());
    set_sys_shapes_dir((fs::path(resources_dir) / "shapes").string());
    set_custom_gcodes_dir((fs::path(resources_dir) / "custom_gcodes").string());
    set_data_dir((fs::path(work_dir) / "data").string());
    set_temporary_dir((fs::path(work_dir) / "tmp").string());
}

// "; total layer number: 240" and friends, from the head of the G-code.
int read_layer_count(const std::string &gcode_path)
{
    std::ifstream in(gcode_path);
    std::string line;
    static const boost::regex layers("^; total layer number: ([0-9]+)");
    for (int i = 0; i < 400 && std::getline(in, line); ++i) {
        boost::smatch m;
        if (boost::regex_search(line, m, layers))
            return std::stoi(m[1]);
    }
    return 0;
}

PlateBBoxData *first_layer_boxes(Print &print, const DynamicPrintConfig &config)
{
    auto *boxes = new PlateBBoxData();
    boxes->is_seq_print = config.opt_enum<PrintSequence>("print_sequence") == PrintSequence::ByObject;
    boxes->first_extruder = print.get_tool_ordering().first_extruder();
    if (const auto *bed = config.option<ConfigOptionEnum<BedType>>("curr_bed_type"))
        boxes->bed_type = bed_type_to_gcode_string(bed->value);
    if (const auto *nozzles = config.option<ConfigOptionFloats>("nozzle_diameter"); nozzles != nullptr && !nozzles->values.empty())
        boxes->nozzle_diameter = float(nozzles->get_at(boxes->first_extruder));
    BoundingBoxf all;
    for (const PrintObject *object : print.objects()) {
        BBoxData data;
        const BoundingBox scaled = const_cast<PrintObject *>(object)->get_first_layer_bbox(data.area, data.layer_height, data.name);
        const auto box = unscaled(scaled);
        all.merge(BoundingBoxf(box.min, box.max));
        data.area *= float(SCALING_FACTOR * SCALING_FACTOR);
        data.id = int(object->id().id);
        data.bbox = {box.min.x(), box.min.y(), box.max.x(), box.max.y()};
        boxes->bbox_objs.emplace_back(std::move(data));
    }
    boxes->bbox_all = {all.min.x(), all.min.y(), all.max.x(), all.max.y()};
    const auto *colours = config.option<ConfigOptionStrings>("filament_colour");
    for (unsigned int extruder : print.extruders()) {
        boxes->filament_ids.push_back(int(extruder));
        if (colours != nullptr && extruder < colours->values.size())
            boxes->filament_colors.push_back(colours->values[extruder]);
    }
    return boxes;
}

// A Bambu .gcode.3mf with one sliced plate, as OrcaSlicer's CLI writes it without a display
// (no plate pictures yet: the phone will draw those).
void export_gcode_3mf(const std::string &path, Model &model, Print &print, GCodeProcessorResult &result, DynamicPrintConfig &config,
                      const std::vector<std::string> &bambu_ids, size_t filament_count)
{
    auto *plate = new PlateData();
    plate->plate_index = 0;
    plate->plate_name = "";
    plate->locked = false;
    // Every filament on the printer's one extruder.
    plate->filament_maps.assign(std::max<size_t>(1, filament_count), 1);
    for (size_t object = 0; object < model.objects.size(); ++object)
        for (size_t instance = 0; instance < model.objects[object]->instances.size(); ++instance)
            plate->objects_and_instances.emplace_back(int(object), int(instance));
    plate->gcode_file = result.filename;
    plate->is_sliced_valid = true;
    plate->gcode_prediction = std::to_string(int(result.print_statistics.modes[static_cast<size_t>(PrintEstimatedStatistics::ETimeMode::Normal)].time));
    plate->toolpath_outside = result.toolpath_outside;
    plate->timelapse_warning_code = result.timelapse_warning_code;
    plate->is_label_object_enabled = result.label_object_enabled;
    plate->limit_filament_maps = result.limit_filament_maps;
    plate->layer_filaments = result.layer_filaments;
    plate->filament_change_sequence = result.filament_change_sequence;
    plate->nozzle_change_sequence = result.nozzle_change_sequence;
    plate->optimal_assignment = result.optimal_assignment;
    plate->first_layer_time = std::to_string(result.initial_layer_time);
    const PrintStatistics &stats = print.print_statistics();
    if (stats.total_weight != 0.0) {
        char weight[32];
        std::snprintf(weight, sizeof(weight), "%.2f", stats.total_weight);
        plate->gcode_weight = weight;
    }
    plate->is_support_used = print.is_support_used();
    plate->parse_filament_info(&result);
    // As the CLI after slicing: each used filament's type, colour and id. For Bambu printers the id
    // is Bambu's ("GFA00"), which the AMS mapping uses; the phone passes it (OrcaSlicer's own ids
    // are "OF…"; OrcaSlicer's GUI converts them the same way, with its BBLPrinterAgent).
    const auto *colours = config.option<ConfigOptionStrings>("filament_colour");
    const auto *ids = config.option<ConfigOptionStrings>("filament_ids");
    for (FilamentInfo &info : plate->slice_filaments_info) {
        std::string display_type;
        info.type = config.get_filament_type(display_type, int(info.id));
        info.color = colours != nullptr && !colours->values.empty() ? colours->get_at(info.id) : "#FFFFFF";
        info.filament_id = ids != nullptr && !ids->values.empty() ? ids->get_at(info.id) : "";
        if (info.id >= 0 && size_t(info.id) < bambu_ids.size() && !bambu_ids[info.id].empty())
            info.filament_id = bambu_ids[info.id];
    }
    // As the CLI: a plate with one object gets no object labels.
    if (model.objects.size() == 1 && model.objects.front()->instances.size() == 1)
        plate->is_label_object_enabled = false;

    PlateBBoxData *boxes = first_layer_boxes(print, config);

    StoreParams params;
    params.path = path;
    params.model = &model;
    params.plate_data_list = {plate};
    params.config = &config;
    params.id_bboxes = {boxes};
    // As OrcaSlicer's GUI writes a sliced file ("Export plate sliced file", Plater.cpp, and the same
    // for sending to a printer): the G-code and its metadata, without the model's mesh. With the mesh
    // (the CLI's way) a Benchy's 225,000 triangles went in as XML: a third of the slice's time on a
    // phone. Nothing reads the mesh back from a.gcode.3mf.
    params.strategy = SaveStrategy::Silence | SaveStrategy::SplitModel | SaveStrategy::WithGcode | SaveStrategy::SkipModel;
    params.export_plate_idx = -1;
    const bool ok = store_bbs_3mf(params);
    PlateDataPtrs plates = {plate};
    release_PlateData_list(plates);
    delete boxes;
    if (!ok)
        throw EngineError("export", "Could not write the .gcode.3mf file");
}

json run_slice(const json &request)
{
    prepare_directories(request);
    set_logging_level(request.value("log_level", 2));
    static std::once_flag once;
    std::call_once(once, [] {
        name_tbb_thread_pool_threads_set_locale();
        namespace logging = boost::log;
        logging::add_console_log(std::cerr, logging::keywords::auto_flush = true,
                                 logging::keywords::format = (logging::expressions::stream << "[" << logging::trivial::severity
                                                                                            << "] " << logging::expressions::smessage));
    });
    save_main_thread_id();

    std::vector<std::string> warnings;
    progress(1, "Loading presets");
    BuiltConfig built = build_config(request, warnings);
    DynamicPrintConfig &config = built.config;

    progress(2, "Loading model");
    // Version 2's `objects`, each placed by the phone, replace version 1's one centred `model`.
    const bool placed_objects = request.contains("objects") && !request["objects"].is_null();
    Model model = placed_objects ? load_objects(request["objects"], config, built.filament_count)
                                 : load_model(request.at("model").get<std::string>(), bed_centre(config), request);

    Print print;
    // OrcaSlicer's CLI decides this from the printer model's name; it changes the G-code's
    // header, object labels and wipe tower to Bambu's.
    print.is_BBL_printer() = config.opt_string("printer_model").rfind("Bambu Lab", 0) == 0;
    print.set_plate_origin(Vec3d::Zero());
    print.apply(model, config);
    if (print.empty())
        throw EngineError("validate", "Nothing to print. The model may be empty or entirely outside the bed.");

    std::vector<StringObjectException> validate_warnings;
    const StringObjectException error = print.validate(&validate_warnings);
    if (!error.string.empty())
        throw EngineError("validate", error.string);
    for (const StringObjectException &w : validate_warnings)
        add_unique(warnings, w.string);

    print.set_status_callback([&warnings](const PrintBase::SlicingStatus &status) {
        if (status.percent >= 0)
            progress(4 + status.percent * 90 / 100, status.text);
        if (status.warning_step != -1)
            add_unique(warnings, status.text);
    });

    // The CLI sets these static tables before every slice; brims and speeds depend on them. They
    // read one value per filament, so several filaments use the config Print::apply resolved.
    if (built.multi_filament)
        Model::setExtruderParams(print.full_print_config(), int(built.filament_count));
    else
        Model::setExtruderParams(config, 1);
    Model::setPrintSpeedTable(config, print.config());

    progress(4, "Slicing");
    try {
        print.process();
    } catch (const std::exception &e) {
        throw EngineError("slice", e.what());
    }
    add_unique(warnings, print.get_conflict_string());

    progress(95, "Writing G-code");
    GCodeProcessorResult result;
    std::string gcode_path;
    try {
        gcode_path = print.export_gcode(request.at("output_gcode").get<std::string>(), &result, nullptr);
    } catch (const std::exception &e) {
        throw EngineError("export", e.what());
    }
    if (result.gcode_check_result.error_code != 0)
        throw EngineError("export", "Some toolpaths fall outside the printable area or height of this printer.");

    std::string gcode_3mf;
    if (request.contains("output_3mf") && request["output_3mf"].is_string()) {
        progress(98, "Packing the print file");
        gcode_3mf = request["output_3mf"].get<std::string>();
        export_gcode_3mf(gcode_3mf, model, print, result, config, built.bambu_ids, built.filament_count);
    }

    json preview = nullptr;
    if (request.contains("output_preview") && request["output_preview"].is_string()) {
        progress(99, "Writing the layer preview");
        const std::string preview_path = request["output_preview"].get<std::string>();
        write_preview(preview_path, result, built.filament_count);
        preview = preview_path;
    }

    const PrintStatistics &stats = print.print_statistics();
    const double seconds = result.print_statistics.modes[static_cast<size_t>(PrintEstimatedStatistics::ETimeMode::Normal)].time;
    progress(100, "Done");
    return json{{"ok", true},
                {"gcode", gcode_path},
                {"gcode_3mf", gcode_3mf},
                {"preview", preview},
                {"print_seconds", std::lround(seconds)},
                {"weight_g", stats.total_weight},
                {"filament_mm", stats.total_used_filament},
                {"filaments_used", filaments_used(result)},
                {"layers", read_layer_count(gcode_path)},
                {"support_used", print.is_support_used()},
                {"printer", built.printer_name},
                {"process", built.process_name},
                {"filament", built.filament_name},
                {"bed_type", config.option("curr_bed_type")->serialize()},
                {"warnings", warnings}};
}

} // namespace

std::string slice(const std::string &request_text)
{
    json response;
    try {
        response = run_slice(json::parse(request_text));
    } catch (const EngineError &e) {
        response = json{{"ok", false}, {"stage", e.stage}, {"error", e.what()}};
    } catch (const json::exception &e) {
        response = json{{"ok", false}, {"stage", "request"}, {"error", std::string("Bad slice request: ") + e.what()}};
    } catch (const std::exception &e) {
        response = json{{"ok", false}, {"stage", "slice"}, {"error", e.what()}};
    } catch (...) {
        response = json{{"ok", false}, {"stage", "slice"}, {"error", "Unknown engine error"}};
    }
    std::fflush(stderr);
    return response.dump();
}

std::string version()
{
    return std::string("OrcaSlicer ") + SoftFever_VERSION;
}

} // namespace orcahandy

#ifndef ORCAHANDY_SLICER_LIBRARY
int main(int argc, char **argv)
{
    if (argc == 2 && std::string(argv[1]) == "--version") {
        std::cout << nlohmann::json{{"event", "version"}, {"engine", orcahandy::version()}}.dump() << std::endl;
        return 0;
    }
    if (argc != 2) {
        std::cerr << "usage: orcahandy-slicer request.json | --version" << std::endl;
        return 2;
    }
    std::ifstream in(argv[1]);
    if (!in) {
        std::cout << nlohmann::json{{"event", "done"}, {"ok", false}, {"stage", "request"}, {"error", "Cannot read the request file"}}.dump()
                  << std::endl;
        return 1;
    }
    std::stringstream text;
    text << in.rdbuf();
    nlohmann::json done = nlohmann::json::parse(orcahandy::slice(text.str()));
    done["event"] = "done";
    std::cout << done.dump() << std::endl;
    // Leave without running static destructors: everything is written and flushed, and tearing down
    // libslic3r's thread pools at exit crashed (SIGSEGV, exit 139) inside Android's app sandbox.
    std::cout.flush();
    std::fflush(stdout);
    std::fflush(stderr);
    std::_Exit(done.value("ok", false) ? 0 : 1);
}
#endif
