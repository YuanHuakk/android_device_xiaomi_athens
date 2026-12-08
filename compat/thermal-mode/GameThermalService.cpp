#include "ThermalSceneLease.h"

#include <aidl/vendor/infinityx/athens/thermal/BnAthensGameThermal.h>
#include <android-base/logging.h>
#include <android-base/unique_fd.h>
#include <android/binder_ibinder.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <pwd.h>
#include <sys/eventfd.h>
#include <sys/random.h>
#include <sys/timerfd.h>

#include <cerrno>
#include <chrono>
#include <iterator>
#include <poll.h>
#include <thread>
#include <time.h>
#include <unistd.h>

namespace athens::thermal {
namespace {

using aidl::vendor::infinityx::athens::thermal::BnAthensGameThermal;
using aidl::vendor::infinityx::athens::thermal::IAthensGameThermal;
using aidl::vendor::infinityx::athens::thermal::ThermalGameScope;
using ndk::ScopedAStatus;

constexpr BootMillis kMillisPerSecond = 1000;

BootMillis nowMillis() {
    timespec now = {};
    if (clock_gettime(CLOCK_BOOTTIME, &now) != 0) PLOG(FATAL) << "Reading Athens boot time";
    return static_cast<BootMillis>(now.tv_sec) * kMillisPerSecond + now.tv_nsec / 1000000;
}

uint64_t tokenSeed() {
    uint64_t value = 0;
    const ssize_t bytes = TEMP_FAILURE_RETRY(getrandom(&value, sizeof(value), 0));
    if (bytes != static_cast<ssize_t>(sizeof(value))) PLOG(FATAL) << "Generating Athens thermal lease token";
    return (value & ((uint64_t{1} << 62) - 1)) + 1;
}

ForegroundGame foreground(const ThermalGameScope& scope) {
    return {scope.userId, scope.leafTaskId, scope.packageUid, scope.packageName,
            scope.performanceScene};
}

class DeadlineWorker {
  public:
    explicit DeadlineWorker(ThermalSceneLease& lease)
        : lease_(lease), timer_(timerfd_create(CLOCK_BOOTTIME, TFD_CLOEXEC | TFD_NONBLOCK)),
          wake_(eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK)) {
        if (timer_ < 0 || wake_ < 0) PLOG(FATAL) << "Opening Athens thermal watchdog";
    }

    void Notify() const {
        const uint64_t increment = 1;
        const ssize_t bytes = TEMP_FAILURE_RETRY(write(wake_, &increment, sizeof(increment)));
        if (bytes != static_cast<ssize_t>(sizeof(increment)) && errno != EAGAIN) {
            PLOG(FATAL) << "Waking Athens watchdog";
        }
    }

    void Run() {
        pollfd events[] = {{timer_, POLLIN, 0}, {wake_, POLLIN, 0}};
        for (;;) {
            lease_.Tick(nowMillis());
            itimerspec next = {};
            if (const auto deadline = lease_.NextDeadline()) {
                next.it_value.tv_sec = *deadline / kMillisPerSecond;
                next.it_value.tv_nsec = (*deadline % kMillisPerSecond) * 1000000;
            }
            if (timerfd_settime(timer_, TFD_TIMER_ABSTIME, &next, nullptr) != 0) {
                PLOG(FATAL) << "Arming Athens thermal watchdog";
            }
            if (TEMP_FAILURE_RETRY(poll(events, std::size(events), -1)) < 0) {
                PLOG(FATAL) << "Waiting for Athens thermal watchdog";
            }
            for (const auto& event : events) {
                if (event.revents & (POLLERR | POLLHUP | POLLNVAL)) {
                    LOG(FATAL) << "Athens thermal watchdog descriptor failed";
                }
                if (event.revents & POLLIN) {
                    uint64_t elapsed = 0;
                    const ssize_t bytes = TEMP_FAILURE_RETRY(read(event.fd, &elapsed, sizeof(elapsed)));
                    if (bytes != static_cast<ssize_t>(sizeof(elapsed)) && errno != EAGAIN) {
                        PLOG(FATAL) << "Reading Athens thermal watchdog";
                    }
                }
            }
        }
    }

  private:
    ThermalSceneLease& lease_;
    android::base::unique_fd timer_;
    android::base::unique_fd wake_;
};

class GameThermalService final : public BnAthensGameThermal {
  public:
    explicit GameThermalService(uid_t systemUid) : systemUid_(systemUid) {}

    bool Initialize() { return lease_.Initialize(nowMillis()); }

    void RunWatchdog() { deadline_.Run(); }

    ScopedAStatus acquire(const ThermalGameScope& scope, int64_t* token) override {
        if (AIBinder_getCallingUid() != systemUid_) return ScopedAStatus::fromExceptionCode(EX_SECURITY);
        const auto grant = lease_.Acquire(foreground(scope), nowMillis());
        *token = grant ? static_cast<int64_t>(grant->token) : 0;
        deadline_.Notify();
        return ScopedAStatus::ok();
    }

    ScopedAStatus renew(int64_t token, const ThermalGameScope& scope, bool* renewed) override {
        if (AIBinder_getCallingUid() != systemUid_) return ScopedAStatus::fromExceptionCode(EX_SECURITY);
        *renewed = token > 0 && lease_.Renew(token, foreground(scope), nowMillis()).has_value();
        deadline_.Notify();
        return ScopedAStatus::ok();
    }

    ScopedAStatus release(int64_t token, const ThermalGameScope& scope, int32_t* result) override {
        if (AIBinder_getCallingUid() != systemUid_) return ScopedAStatus::fromExceptionCode(EX_SECURITY);
        const Release state = token <= 0 ? Release::kStale
                : lease_.ReleaseGame(token, foreground(scope), nowMillis());
        switch (state) {
            case Release::kStale: *result = RELEASE_STALE; break;
            case Release::kBalanced: *result = RELEASE_BALANCED; break;
            case Release::kPending: *result = RELEASE_PENDING; break;
            case Release::kDisplaced: *result = RELEASE_DISPLACED; break;
        }
        deadline_.Notify();
        return ScopedAStatus::ok();
    }

    ScopedAStatus getMode(const ThermalGameScope& scope, int32_t* mode) override {
        if (AIBinder_getCallingUid() != systemUid_) return ScopedAStatus::fromExceptionCode(EX_SECURITY);
        const auto actual = lease_.Observe(foreground(scope), nowMillis());
        *mode = actual ? static_cast<int32_t>(*actual) : MODE_UNCONFIRMED;
        deadline_.Notify();
        return ScopedAStatus::ok();
    }

  private:
    const uid_t systemUid_;
    ExactSconfigNode node_;
    VendorOwnershipJournal journal_;
    ThermalSceneLease lease_{node_, journal_, tokenSeed()};
    DeadlineWorker deadline_{lease_};
};

}  // namespace
}  // namespace athens::thermal

int main() {
    using namespace athens::thermal;
    const passwd* system = getpwnam("system");
    if (system == nullptr || system->pw_uid == 0 || system->pw_uid != getuid()) {
        LOG(ERROR) << "Athens thermal service must run under the Android system account";
        return 1;
    }
    const uid_t systemUid = system->pw_uid;
    ABinderProcess_setThreadPoolMaxThreadCount(1);
    auto service = ndk::SharedRefBase::make<GameThermalService>(systemUid);
    if (!service->Initialize()) {
        LOG(WARNING) << "Athens thermal baseline unavailable, waiting for a readable state";
        do {
            std::this_thread::sleep_for(std::chrono::seconds(5));
        } while (!service->Initialize());
    }
    const std::string name = std::string(IAthensGameThermal::descriptor) + "/default";
    if (AServiceManager_addService(service->asBinder().get(), name.c_str()) != EX_NONE) {
        LOG(ERROR) << "Could not register Athens thermal service";
        return 1;
    }
    std::thread([service] { service->RunWatchdog(); }).detach();
    ABinderProcess_joinThreadPool();
    return 1;
}
