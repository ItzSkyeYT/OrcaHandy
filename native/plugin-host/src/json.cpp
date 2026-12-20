#include "json.hpp"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>

namespace ph {

Json Json::boolean(bool value)
{
    Json j;
    j.type_ = Type::Bool;
    j.bool_ = value;
    return j;
}

Json Json::number(double value)
{
    Json j;
    j.type_ = Type::Number;
    j.number_ = value;
    return j;
}

Json Json::string(std::string value)
{
    Json j;
    j.type_ = Type::String;
    j.string_ = std::move(value);
    return j;
}

Json Json::array()
{
    Json j;
    j.type_ = Type::Array;
    j.array_ = std::make_shared<Array>();
    return j;
}

Json Json::object()
{
    Json j;
    j.type_ = Type::Object;
    j.object_ = std::make_shared<Object>();
    return j;
}

const Json *Json::get(const std::string &key) const
{
    if (type_ != Type::Object)
        return nullptr;
    auto it = object_->find(key);
    return it == object_->end() ? nullptr : &it->second;
}

Json &Json::set(const std::string &key, Json value)
{
    if (type_ != Type::Object)
        throw std::logic_error("json: set() on a non-object");
    (*object_)[key] = std::move(value);
    return *this;
}

Json &Json::push(Json value)
{
    if (type_ != Type::Array)
        throw std::logic_error("json: push() on a non-array");
    array_->push_back(std::move(value));
    return *this;
}

namespace {

class Parser {
public:
    explicit Parser(const std::string &text) : text_(text) {}

    Json parse_document()
    {
        skip_ws();
        Json value = parse_value(0);
        skip_ws();
        if (pos_ != text_.size())
            fail("trailing data");
        return value;
    }

private:
    const std::string &text_;
    size_t pos_ = 0;

    [[noreturn]] void fail(const char *what) const
    {
        throw std::runtime_error(std::string("json: ") + what + " at offset " + std::to_string(pos_));
    }

    bool at_end() const { return pos_ >= text_.size(); }
    char peek() const { return text_[pos_]; }

    void skip_ws()
    {
        while (!at_end() && (peek() == ' ' || peek() == '\t' || peek() == '\n' || peek() == '\r'))
            ++pos_;
    }

    void expect(char c)
    {
        if (at_end() || peek() != c)
            fail("unexpected character");
        ++pos_;
    }

    void expect_literal(const char *literal)
    {
        for (const char *p = literal; *p; ++p)
            expect(*p);
    }

    Json parse_value(int depth)
    {
        if (depth > 32)
            fail("nesting too deep");
        if (at_end())
            fail("unexpected end");
        switch (peek()) {
        case '{':
            return parse_object(depth);
        case '[':
            return parse_array(depth);
        case '"':
            return Json::string(parse_string());
        case 't':
            expect_literal("true");
            return Json::boolean(true);
        case 'f':
            expect_literal("false");
            return Json::boolean(false);
        case 'n':
            expect_literal("null");
            return Json();
        default:
            return parse_number();
        }
    }

    Json parse_object(int depth)
    {
        expect('{');
        Json object = Json::object();
        skip_ws();
        if (!at_end() && peek() == '}') {
            ++pos_;
            return object;
        }
        while (true) {
            skip_ws();
            if (at_end() || peek() != '"')
                fail("expected a key");
            std::string key = parse_string();
            skip_ws();
            expect(':');
            skip_ws();
            object.set(key, parse_value(depth + 1));
            skip_ws();
            if (!at_end() && peek() == ',') {
                ++pos_;
                continue;
            }
            expect('}');
            return object;
        }
    }

    Json parse_array(int depth)
    {
        expect('[');
        Json array = Json::array();
        skip_ws();
        if (!at_end() && peek() == ']') {
            ++pos_;
            return array;
        }
        while (true) {
            skip_ws();
            array.push(parse_value(depth + 1));
            skip_ws();
            if (!at_end() && peek() == ',') {
                ++pos_;
                continue;
            }
            expect(']');
            return array;
        }
    }

    unsigned parse_hex4()
    {
        if (pos_ + 4 > text_.size())
            fail("short \\u escape");
        unsigned value = 0;
        for (int i = 0; i < 4; ++i) {
            char c = text_[pos_++];
            value <<= 4;
            if (c >= '0' && c <= '9')
                value |= unsigned(c - '0');
            else if (c >= 'a' && c <= 'f')
                value |= unsigned(c - 'a' + 10);
            else if (c >= 'A' && c <= 'F')
                value |= unsigned(c - 'A' + 10);
            else
                fail("bad \\u escape");
        }
        return value;
    }

    static void append_utf8(std::string &out, unsigned cp)
    {
        if (cp < 0x80) {
            out += char(cp);
        } else if (cp < 0x800) {
            out += char(0xC0 | (cp >> 6));
            out += char(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += char(0xE0 | (cp >> 12));
            out += char(0x80 | ((cp >> 6) & 0x3F));
            out += char(0x80 | (cp & 0x3F));
        } else {
            out += char(0xF0 | (cp >> 18));
            out += char(0x80 | ((cp >> 12) & 0x3F));
            out += char(0x80 | ((cp >> 6) & 0x3F));
            out += char(0x80 | (cp & 0x3F));
        }
    }

    std::string parse_string()
    {
        expect('"');
        std::string out;
        while (true) {
            if (at_end())
                fail("unterminated string");
            char c = text_[pos_++];
            if (c == '"')
                return out;
            if (static_cast<unsigned char>(c) < 0x20)
                fail("control character in string");
            if (c != '\\') {
                out += c;
                continue;
            }
            if (at_end())
                fail("unterminated escape");
            char e = text_[pos_++];
            switch (e) {
            case '"': out += '"'; break;
            case '\\': out += '\\'; break;
            case '/': out += '/'; break;
            case 'b': out += '\b'; break;
            case 'f': out += '\f'; break;
            case 'n': out += '\n'; break;
            case 'r': out += '\r'; break;
            case 't': out += '\t'; break;
            case 'u': {
                unsigned cp = parse_hex4();
                if (cp >= 0xD800 && cp <= 0xDBFF) {
                    expect('\\');
                    expect('u');
                    unsigned low = parse_hex4();
                    if (low < 0xDC00 || low > 0xDFFF)
                        fail("bad surrogate pair");
                    cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
                    fail("lone low surrogate");
                }
                append_utf8(out, cp);
                break;
            }
            default:
                fail("bad escape");
            }
        }
    }

    Json parse_number()
    {
        size_t start = pos_;
        if (!at_end() && peek() == '-')
            ++pos_;
        bool digits = false;
        while (!at_end() && ((peek() >= '0' && peek() <= '9') || peek() == '.' || peek() == 'e'
                             || peek() == 'E' || peek() == '+' || peek() == '-')) {
            digits = digits || (peek() >= '0' && peek() <= '9');
            ++pos_;
        }
        if (!digits)
            fail("unexpected character");
        std::string token = text_.substr(start, pos_ - start);
        char *end = nullptr;
        double value = std::strtod(token.c_str(), &end);
        if (end == nullptr || *end != '\0' || !std::isfinite(value))
            fail("bad number");
        return Json::number(value);
    }
};

void dump_string(std::string &out, const std::string &s)
{
    out += '"';
    for (unsigned char c : s) {
        switch (c) {
        case '"': out += "\\\""; break;
        case '\\': out += "\\\\"; break;
        case '\n': out += "\\n"; break;
        case '\r': out += "\\r"; break;
        case '\t': out += "\\t"; break;
        default:
            if (c < 0x20) {
                char buf[8];
                std::snprintf(buf, sizeof buf, "\\u%04x", c);
                out += buf;
            } else {
                out += char(c);
            }
        }
    }
    out += '"';
}

void dump_value(std::string &out, const Json &v)
{
    switch (v.type()) {
    case Json::Type::Null:
        out += "null";
        break;
    case Json::Type::Bool:
        out += v.as_bool() ? "true" : "false";
        break;
    case Json::Type::Number: {
        double n = v.as_number();
        char buf[32];
        if (n == std::floor(n) && std::fabs(n) < 9007199254740992.0)
            std::snprintf(buf, sizeof buf, "%.0f", n);
        else
            std::snprintf(buf, sizeof buf, "%.17g", n);
        out += buf;
        break;
    }
    case Json::Type::String:
        dump_string(out, v.as_string());
        break;
    case Json::Type::Array: {
        out += '[';
        bool first = true;
        for (const auto &item : v.as_array()) {
            if (!first)
                out += ',';
            first = false;
            dump_value(out, item);
        }
        out += ']';
        break;
    }
    case Json::Type::Object: {
        out += '{';
        bool first = true;
        for (const auto &kv : v.as_object()) {
            if (!first)
                out += ',';
            first = false;
            dump_string(out, kv.first);
            out += ':';
            dump_value(out, kv.second);
        }
        out += '}';
        break;
    }
    }
}

} // namespace

Json parse(const std::string &text) { return Parser(text).parse_document(); }

std::string dump(const Json &value)
{
    std::string out;
    dump_value(out, value);
    return out;
}

} // namespace ph
