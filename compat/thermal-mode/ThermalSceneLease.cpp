#include "ThermalSceneLease.h"

#include <limits>

namespace athens::thermal {
namespace {

constexpr BootMillis kLeaseMillis = 5000;
constexpr BootMillis kRetryMillis = 1000;
constexpr auto kBalanced = static_cast<int>(Scene::kBalanced);

BootMillis after(BootMillis now, BootMillis delay) {
    constexpr BootMillis limit = std::numeric_limits<BootMillis>::max();
    return now <= limit - delay ? now + delay : limit;
}

bool validScope(const ForegroundGame& scope) {
    return scope.userId >= 0 && scope.leafTaskId >= 0 && scope.packageUid >= 0 &&
            !scope.package.empty() && scope.package.size() <= 255 &&
            scope.package.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
                                            "0123456789_.") == std::string::npos;
}

std::optional<Ownership> ownershipForScene(int scene) {
    switch (static_cast<Scene>(scene)) {
        case Scene::kPerformance: return Ownership::kOwned;
        case Scene::kPerformance20: return Ownership::kOwned20;
        case Scene::kPerformance25: return Ownership::kOwned25;
        default: return std::nullopt;
    }
}

}  // namespace

ThermalSceneLease::ThermalSceneLease(SceneNode& node, OwnershipJournal& journal,
                                     uint64_t firstToken)
    : node_(node), journal_(journal), nextToken_(firstToken) {}

bool ThermalSceneLease::Initialize(BootMillis now) {
    const std::lock_guard guard(lock_);
    if (initialized_) return true;

    const auto ownership = journal_.Read();
    if (!ownership) return false;
    switch (*ownership) {
        case Ownership::kOwned:
        case Ownership::kOwned20:
        case Ownership::kOwned25: {
            const Release result = TryRestoreLocked(*ownership, now);
            if (result == Release::kPending || result == Release::kStale) return false;
            break;
        }
        case Ownership::kUninitialized: {
            const auto initialScene = node_.Read();
            if (!initialScene) return false;
            // Apply R2's boot default only to the kernel reset sentinel.
            if (*initialScene == kResetSconfig &&
                (!node_.Write(Scene::kBalanced) || node_.Read() != kBalanced)) {
                return false;
            }
            if (!RecordOwnershipLocked(Ownership::kIdle)) return false;
            break;
        }
        case Ownership::kIdle: break;
    }
    initialized_ = true;
    return true;
}

std::optional<Scene> ThermalSceneLease::Observe(const ForegroundGame& scope, BootMillis now) {
    const std::lock_guard guard(lock_);
    TickLocked(now);
    if (!initialized_ || pendingRestore_ || !validScope(scope) ||
        !ownershipForScene(scope.performanceScene)) {
        return std::nullopt;
    }

    const auto ownership = journal_.Read();
    const auto actual = node_.Read();
    if (active_) {
        if (active_->scope == scope && ownership == active_->ownership &&
            actual == scope.performanceScene) {
            // Report the existing logical performance mode to the caller.
            return Scene::kPerformance;
        }
        return std::nullopt;
    }
    return ownership == Ownership::kIdle && actual == kBalanced ? std::optional(Scene::kBalanced)
                                                                : std::nullopt;
}

std::optional<Grant> ThermalSceneLease::Acquire(const ForegroundGame& scope, BootMillis now) {
    const std::lock_guard guard(lock_);
    TickLocked(now);
    const BootMillis deadline = after(now, kLeaseMillis);
    const auto ownership = ownershipForScene(scope.performanceScene);
    if (!initialized_ || active_ || pendingRestore_ || !validScope(scope) || !ownership ||
        nextToken_ == 0 ||
        nextToken_ > static_cast<uint64_t>(std::numeric_limits<int64_t>::max()) ||
        deadline == now || journal_.Read() != Ownership::kIdle || node_.Read() != kBalanced) {
        return std::nullopt;
    }

    // Persist intent before writing so a service restart can recover even on interrupted IPC.
    if (RecordOwnershipLocked(*ownership) &&
        node_.Write(static_cast<Scene>(scope.performanceScene)) &&
        node_.Read() == scope.performanceScene) {
        const Grant grant{nextToken_++, deadline};
        active_ = ActiveLease{scope, grant, *ownership};
        return grant;
    }
    TryRestoreLocked(*ownership, now);
    return std::nullopt;
}

std::optional<Grant> ThermalSceneLease::Renew(uint64_t token, const ForegroundGame& scope,
                                              BootMillis now) {
    const std::lock_guard guard(lock_);
    TickLocked(now);
    if (!OwnsLocked(token, scope)) return std::nullopt;

    const Ownership ownership = active_->ownership;
    if (journal_.Read() != ownership || node_.Read() != scope.performanceScene) {
        active_.reset();
        TryRestoreLocked(ownership, now);
        return std::nullopt;
    }
    active_->grant.expiresAt = after(now, kLeaseMillis);
    return active_->grant;
}

Release ThermalSceneLease::ReleaseGame(uint64_t token, const ForegroundGame& scope,
                                        BootMillis now) {
    const std::lock_guard guard(lock_);
    if (!OwnsLocked(token, scope)) {
        TickLocked(now);
        return Release::kStale;
    }
    const Ownership ownership = active_->ownership;
    active_.reset();
    return TryRestoreLocked(ownership, now);
}

void ThermalSceneLease::Tick(BootMillis now) {
    const std::lock_guard guard(lock_);
    TickLocked(now);
}

std::optional<BootMillis> ThermalSceneLease::NextDeadline() const {
    const std::lock_guard guard(lock_);
    if (active_) return active_->grant.expiresAt;
    if (pendingRestore_) return pendingRestore_->at;
    return std::nullopt;
}

bool ThermalSceneLease::OwnsLocked(uint64_t token, const ForegroundGame& scope) const {
    return active_ && active_->grant.token == token && active_->scope == scope;
}

bool ThermalSceneLease::RecordOwnershipLocked(Ownership state) {
    return journal_.Write(state) && journal_.Read() == state;
}

Release ThermalSceneLease::TryRestoreLocked(Ownership expected, BootMillis now) {
    pendingRestore_ = PendingRestore{expected, after(now, kRetryMillis)};
    const auto ownership = journal_.Read();
    if (!ownership) return Release::kPending;
    if (*ownership != expected) {
        pendingRestore_.reset();
        return Release::kStale;
    }

    const int ownedScene = static_cast<int>(expected);
    auto actual = node_.Read();
    if (actual == ownedScene) {
        node_.Write(Scene::kBalanced);
        actual = node_.Read();
    }
    if (!actual || actual == ownedScene || !RecordOwnershipLocked(Ownership::kIdle)) {
        return Release::kPending;
    }
    pendingRestore_.reset();
    return actual == kBalanced ? Release::kBalanced : Release::kDisplaced;
}

void ThermalSceneLease::TickLocked(BootMillis now) {
    if (active_ && now >= active_->grant.expiresAt) {
        const Ownership ownership = active_->ownership;
        active_.reset();
        TryRestoreLocked(ownership, now);
    } else if (pendingRestore_ && now >= pendingRestore_->at) {
        TryRestoreLocked(pendingRestore_->ownership, now);
    }
}

}  // namespace athens::thermal
