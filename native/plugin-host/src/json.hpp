#pragma once

// A small JSON value, parser and writer for plugin-host's protocol frames.
// It has no dependencies, so it builds the same against any x86-64 sysroot.

#include <map>
#include <memory>
#include <string>
#include <vector>

namespace ph {

class Json {
public:
    enum class Type { Null, Bool, Number, String, Array, Object };
    using Array = std::vector<Json>;
    using Object = std::map<std::string, Json>;

    Json() = default;
    static Json boolean(bool value);
    static Json number(double value);
    static Json string(std::string value);
    static Json array();
    static Json object();

    Type type() const { return type_; }
    bool is_string() const { return type_ == Type::String; }
    bool is_object() const { return type_ == Type::Object; }
    bool is_number() const { return type_ == Type::Number; }

    bool as_bool() const { return bool_; }
    double as_number() const { return number_; }
    const std::string &as_string() const { return string_; }
    const Array &as_array() const { return *array_; }
    const Object &as_object() const { return *object_; }

    // Object access. get() returns nullptr when the key is absent or this is
    // not an object.
    const Json *get(const std::string &key) const;
    Json &set(const std::string &key, Json value);

    // Array append.
    Json &push(Json value);

private:
    Type type_ = Type::Null;
    bool bool_ = false;
    double number_ = 0;
    std::string string_;
    std::shared_ptr<Array> array_;
    std::shared_ptr<Object> object_;
};

// Throws std::runtime_error on malformed input.
Json parse(const std::string &text);
std::string dump(const Json &value);

} // namespace ph
