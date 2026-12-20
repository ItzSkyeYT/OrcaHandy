// A stand-in for Bambu's libBambuSource.so in tests: streams five tiny
// Annex-B samples (the first a keyframe) for any bambu:///tutk? address,
// and refuses everything else. It checks that plugin-host passes the
// address it got from the plugin, and logs through the host's logger.
#include <cstdlib>
#include <cstring>
#include <deque>
#include <string>

extern "C" {
typedef void *Bambu_Tunnel;
typedef void (*Logger)(void *context, int level, char const *msg);
struct Bambu_StreamInfo {
    int type, sub_type;
    union {
        struct {
            int width, height, frame_rate;
        } video;
        struct {
            int a, b, c;
        } audio;
    } format;
    int format_type, format_size, max_frame_size;
    unsigned char const *format_buffer;
};
struct Bambu_Sample {
    int itrack, size, flags;
    unsigned char const *buffer;
    unsigned long long decode_time;
};

struct Tunnel {
    std::string url;
    int read = 0;
    Logger logger = nullptr;
    void *context = nullptr;
    // The file service's control stream (Bambu_StartStreamEx 0x3001): each request answered with its sequence.
    bool control = false;
    std::deque<std::string> replies;
    std::string current;
};

static const unsigned char kSample[] = {0, 0, 0, 1, 0x65, 0x88, 0x84, 0x00, 0x33};

int Bambu_Init() { return 0; }

int Bambu_Create(Bambu_Tunnel *tunnel, char const *path)
{
    std::string url = path ? path : "";
    if (url.rfind("bambu:///tutk?uid=FAKEUID&authkey=SECRET-AUTHKEY", 0) != 0 || url.find("&device=FAKESERIAL0001") == std::string::npos)
        return -1;
    auto *t = new Tunnel();
    t->url = url;
    *tunnel = t;
    return 0;
}

void Bambu_SetLogger(Bambu_Tunnel tunnel, Logger logger, void *context)
{
    auto *t = static_cast<Tunnel *>(tunnel);
    t->logger = logger;
    t->context = context;
    // Real log lines can carry credentials: plugin-host must drop them.
    if (logger)
        logger(context, 1, strdup("connecting with authkey SECRET-AUTHKEY"));
}

int Bambu_Open(Bambu_Tunnel) { return 0; }
int Bambu_StartStream(Bambu_Tunnel, bool) { return 0; }

int Bambu_StartStreamEx(Bambu_Tunnel tunnel, int type)
{
    if (type != 0x3001)
        return -1;
    static_cast<Tunnel *>(tunnel)->control = true;
    return 0;
}

// A request ({"cmdtype":N,"sequence":S,...}) is answered {"result":0,"sequence":S,"reply":{"cmdtype":N}}, then "\n\n"
// and four bytes, as a file's piece would come.
int Bambu_SendMessage(Bambu_Tunnel tunnel, int ctrl, char const *data, int len)
{
    auto *t = static_cast<Tunnel *>(tunnel);
    if (!t->control || ctrl != 0x3001 || data == nullptr || len <= 0)
        return -1;
    std::string text(data, size_t(len));
    auto number = [&](const char *key) {
        auto at = text.find(key);
        return at == std::string::npos ? std::string("-1") : std::to_string(std::atol(text.c_str() + at + std::strlen(key)));
    };
    t->replies.push_back("{\"result\":0,\"sequence\":" + number("\"sequence\":") + ",\"reply\":{\"cmdtype\":" + number("\"cmdtype\":") + "}}\n\nDATA");
    return 0;
}

int Bambu_GetStreamInfo(Bambu_Tunnel, int, Bambu_StreamInfo *info)
{
    std::memset(info, 0, sizeof *info);
    info->format.video.width = 1920;
    info->format.video.height = 1080;
    info->format.video.frame_rate = 30;
    info->format_type = 1; // video_avc_byte_stream
    return 0;
}

int Bambu_ReadSample(Bambu_Tunnel tunnel, Bambu_Sample *sample)
{
    auto *t = static_cast<Tunnel *>(tunnel);
    if (t->control) {
        if (t->replies.empty())
            return 2; // would block
        t->current = t->replies.front();
        t->replies.pop_front();
        std::memset(sample, 0, sizeof *sample);
        sample->size = int(t->current.size());
        sample->buffer = reinterpret_cast<unsigned char const *>(t->current.data());
        return 0;
    }
    if (t->read >= 5)
        return 1; // stream end
    sample->itrack = 0;
    sample->size = sizeof kSample;
    sample->flags = t->read == 0 ? 1 : 0;
    sample->buffer = kSample;
    sample->decode_time = (unsigned long long)t->read * 333333ULL; // 100 ns units
    ++t->read;
    return 0;
}

void Bambu_Close(Bambu_Tunnel) {}
void Bambu_Destroy(Bambu_Tunnel tunnel) { delete static_cast<Tunnel *>(tunnel); }
void Bambu_FreeLogMsg(char const *msg) { free(const_cast<char *>(msg)); }
}
