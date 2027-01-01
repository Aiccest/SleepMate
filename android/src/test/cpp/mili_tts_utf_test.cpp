#include "mili_tts_utf.h"

#include <cassert>
#include <string>
#include <vector>

int main() {
    using namespace mili_tts::jni_utf;
    const std::vector<uint16_t> source = {
        0x0041, 0x4f60, 0x597d, 0xd83d, 0xde00, 0xd840, 0xdc00
    };
    std::string encoded;
    assert(utf16_to_utf8(source.data(), source.size(), encoded));
    const std::string expected = "A你好😀\xf0\xa0\x80\x80";
    assert(encoded == expected);

    std::vector<uint16_t> decoded;
    assert(utf8_to_utf16(encoded, decoded));
    assert(decoded == source);

    const uint16_t lone_high[] = {0xd800};
    const uint16_t lone_low[] = {0xdc00};
    const uint16_t embedded_nul[] = {0x0041, 0x0000, 0x0042};
    assert(!utf16_to_utf8(lone_high, 1, encoded));
    assert(!utf16_to_utf8(lone_low, 1, encoded));
    assert(!utf16_to_utf8(embedded_nul, 3, encoded));

    for (const std::string& invalid : {
        std::string("\xc0\x80", 2),       // overlong
        std::string("\xe2\x82", 2),       // truncated
        std::string("\xed\xa0\x80", 3),  // surrogate code point
        std::string("\xf4\x90\x80\x80", 4), // above U+10FFFF
        std::string("\xe2\x28\xa1", 3)   // invalid continuation
    }) {
        assert(!utf8_to_utf16(invalid, decoded));
    }
    return 0;
}
