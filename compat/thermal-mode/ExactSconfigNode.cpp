#include "ThermalSceneLease.h"

#include <cerrno>
#include <charconv>
#include <fcntl.h>
#include <linux/magic.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <unistd.h>

namespace athens::thermal {
namespace {

constexpr char kSconfigPath[] = "/sys/devices/virtual/thermal/thermal_message/sconfig";

int openSconfig(int mode) {
    int fd;
    do {
        fd = open(kSconfigPath, mode | O_CLOEXEC | O_NOFOLLOW);
    } while (fd < 0 && errno == EINTR);
    if (fd < 0) return -1;

    struct stat file = {};
    struct statfs filesystem = {};
    if (fstat(fd, &file) != 0 || !S_ISREG(file.st_mode) || fstatfs(fd, &filesystem) != 0 ||
        filesystem.f_type != SYSFS_MAGIC) {
        close(fd);
        return -1;
    }
    return fd;
}

}  // namespace

std::optional<int> ExactSconfigNode::Read() {
    const int fd = openSconfig(O_RDONLY);
    if (fd < 0) return std::nullopt;

    char buffer[32];
    ssize_t size;
    do {
        size = read(fd, buffer, sizeof(buffer));
    } while (size < 0 && errno == EINTR);
    close(fd);
    if (size <= 0 || static_cast<size_t>(size) == sizeof(buffer)) return std::nullopt;

    return Parse(std::string_view(buffer, static_cast<size_t>(size)));
}

std::optional<int> ExactSconfigNode::Parse(std::string_view input) {
    if (input.ends_with('\n')) input.remove_suffix(1);
    if (input == "-1") return kResetSconfig;
    if (input.empty() || input.front() < '0' || input.front() > '9') return std::nullopt;

    const char* end = input.data() + input.size();
    int value = 0;
    const auto result = std::from_chars(input.data(), end, value);
    if (result.ec != std::errc() || result.ptr != end) return std::nullopt;
    return value;
}

bool ExactSconfigNode::Write(Scene scene) {
    const char* value;
    switch (scene) {
        case Scene::kBalanced: value = "19"; break;
        case Scene::kPerformance: value = "18"; break;
        case Scene::kPerformance20: value = "20"; break;
        case Scene::kPerformance25: value = "25"; break;
        default: return false;
    }
    const int fd = openSconfig(O_WRONLY);
    if (fd < 0) return false;

    ssize_t size;
    do {
        size = write(fd, value, 2);
    } while (size < 0 && errno == EINTR);
    close(fd);
    return size == 2;
}

}  // namespace athens::thermal
