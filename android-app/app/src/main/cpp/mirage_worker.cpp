#include "cactus.h"
#include <cstdint>
#include <fstream>
#include <iostream>
#include <iterator>
#include <string>
#include <vector>

static bool read_u32(uint32_t &v) {
    unsigned char b[4];
    if (!std::cin.read(reinterpret_cast<char*>(b), 4)) return false;
    v = (uint32_t(b[0]) << 24) | (uint32_t(b[1]) << 16) |
        (uint32_t(b[2]) << 8) | uint32_t(b[3]);
    return true;
}

static std::string escape_json(const char *s) {
    std::string out;
    if (!s) return "unknown error";
    for (; *s; ++s) {
        if (*s == '"' || *s == '\\') { out += '\\'; out += *s; }
        else if (*s == '\n') out += "\\n";
        else if (*s == '\r') out += "\\r";
        else if (*s == '\t') out += "\\t";
        else if (static_cast<unsigned char>(*s) >= 32) out += *s;
    }
    return out;
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;

    std::ifstream file(argv[1], std::ios::binary);
    if (!file) return 3;
    std::vector<unsigned char> model(
        (std::istreambuf_iterator<char>(file)),
        std::istreambuf_iterator<char>()
    );
    if (model.empty()) return 4;

    cactus_load(model.data(), model.size());
    if (!(cactus_models() & CACTUS_VISION)) {
        std::cerr << "Mirage vision model failed to load: "
                  << (cactus_last_error() ? cactus_last_error() : "unknown")
                  << std::endl;
        return 5;
    }

    std::cout << "{\"ready\":true,\"model\":\"mirage\"}" << std::endl;

    while (true) {
        uint32_t width, height, length;
        if (!read_u32(width)) break;
        if (!read_u32(height) || !read_u32(length)) break;

        if (!width || !height || width > 1024 || height > 1024 ||
            length != width * height * 3 || length > 4 * 1024 * 1024) {
            std::cout << "{\"ok\":false,\"error\":\"invalid image dimensions\"}"
                      << std::endl;
            continue;
        }

        std::vector<unsigned char> rgb(length);
        if (!std::cin.read(reinterpret_cast<char*>(rgb.data()), length)) break;

        char output[131072] = {};
        cactus_describe(
            rgb.data(), static_cast<int>(width), static_cast<int>(height),
            nullptr, nullptr, nullptr, output, sizeof(output)
        );

        if (!output[0]) {
            std::cout << "{\"ok\":false,\"error\":\""
                      << escape_json(cactus_last_error()) << "\"}" << std::endl;
        } else {
            std::cout << output << std::endl;
        }
    }
    return 0;
}
