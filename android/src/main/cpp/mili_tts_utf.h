#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace mili_tts::jni_utf {

inline bool utf16_to_utf8(const uint16_t* input, size_t length, std::string& output) {
    output.clear();
    output.reserve(length * 3);
    auto append = [&output](uint32_t cp) {
        if (cp <= 0x7f) output.push_back(static_cast<char>(cp));
        else if (cp <= 0x7ff) {
            output.push_back(static_cast<char>(0xc0 | (cp >> 6)));
            output.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
        } else if (cp <= 0xffff) {
            output.push_back(static_cast<char>(0xe0 | (cp >> 12)));
            output.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
            output.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
        } else {
            output.push_back(static_cast<char>(0xf0 | (cp >> 18)));
            output.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3f)));
            output.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
            output.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
        }
    };

    for (size_t i = 0; i < length; ++i) {
        uint32_t cp = input[i];
        if (cp >= 0xd800 && cp <= 0xdbff) {
            if (i + 1 >= length || input[i + 1] < 0xdc00 || input[i + 1] > 0xdfff) return false;
            cp = 0x10000 + ((cp - 0xd800) << 10) + (input[++i] - 0xdc00);
        } else if (cp >= 0xdc00 && cp <= 0xdfff) {
            return false;
        }
        // The C ABI uses NUL-terminated strings, so embedded NUL cannot be represented.
        if (cp == 0) return false;
        append(cp);
    }
    return true;
}

inline bool utf8_to_utf16(const std::string& input, std::vector<uint16_t>& output) {
    output.clear();
    const auto* bytes = reinterpret_cast<const unsigned char*>(input.data());
    size_t offset = 0;
    while (offset < input.size()) {
        uint32_t cp;
        size_t extra;
        const unsigned char lead = bytes[offset++];
        if (lead < 0x80) { cp = lead; extra = 0; }
        else if ((lead & 0xe0) == 0xc0) { cp = lead & 0x1f; extra = 1; }
        else if ((lead & 0xf0) == 0xe0) { cp = lead & 0x0f; extra = 2; }
        else if ((lead & 0xf8) == 0xf0) { cp = lead & 0x07; extra = 3; }
        else return false;

        if (extra > input.size() - offset) return false;
        for (size_t i = 0; i < extra; ++i) {
            if ((bytes[offset + i] & 0xc0) != 0x80) return false;
            cp = (cp << 6) | (bytes[offset + i] & 0x3f);
        }
        offset += extra;
        if ((extra == 1 && cp < 0x80) || (extra == 2 && cp < 0x800) ||
            (extra == 3 && cp < 0x10000) || cp > 0x10ffff ||
            (cp >= 0xd800 && cp <= 0xdfff)) return false;

        if (cp <= 0xffff) output.push_back(static_cast<uint16_t>(cp));
        else {
            cp -= 0x10000;
            output.push_back(static_cast<uint16_t>(0xd800 + (cp >> 10)));
            output.push_back(static_cast<uint16_t>(0xdc00 + (cp & 0x3ff)));
        }
    }
    return true;
}

}  // namespace mili_tts::jni_utf
