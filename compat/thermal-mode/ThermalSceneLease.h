#pragma once

#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>

namespace athens::thermal {

// thermal_sconfig_show reports this exact kernel reset value before any scene is selected.
inline constexpr int kResetSconfig = -1;

enum class Scene : int { kPerformance = 18, kBalanced = 19, kPerformance20 = 20, kPerformance25 = 25 };
// Owned states carry the precise raw scene for recovery. kOwned preserves the legacy marker.
enum class Ownership : int {
    kUninitialized,
    kIdle,
    kOwned = static_cast<int>(Scene::kPerformance),
    kOwned20 = static_cast<int>(Scene::kPerformance20),
    kOwned25 = static_cast<int>(Scene::kPerformance25),
};

class SceneNode {
  public:
    virtual ~SceneNode() = default;
    virtual std::optional<int> Read() = 0;
    virtual bool Write(Scene scene) = 0;
};

// The property must survive a service restart, reset on reboot and allow writes only by the owner.
class OwnershipJournal {
  public:
    virtual ~OwnershipJournal() = default;
    virtual std::optional<Ownership> Read() = 0;
    virtual bool Write(Ownership state) = 0;
};

class ExactSconfigNode final : public SceneNode {
  public:
    static std::optional<int> Parse(std::string_view input);
    std::optional<int> Read() override;
    bool Write(Scene scene) override;
};

class VendorOwnershipJournal final : public OwnershipJournal {
  public:
    std::optional<Ownership> Read() override;
    bool Write(Ownership state) override;
};

struct ForegroundGame {
    int32_t userId;
    int32_t leafTaskId;
    int32_t packageUid;
    std::string package;
    int32_t performanceScene = static_cast<int32_t>(Scene::kPerformance);

    bool operator==(const ForegroundGame&) const = default;
};

using BootMillis = uint64_t;

struct Grant {
    uint64_t token;
    BootMillis expiresAt;
};

enum class Release { kStale, kBalanced, kPending, kDisplaced };

// The caller supplies CLOCK_BOOTTIME milliseconds and authenticates the exact foreground game.
// The owner must be the only process permitted to write the canonical sconfig node.
class ThermalSceneLease {
  public:
    ThermalSceneLease(SceneNode& node, OwnershipJournal& journal, uint64_t firstToken);

    bool Initialize(BootMillis now);
    std::optional<Scene> Observe(const ForegroundGame& scope, BootMillis now);
    std::optional<Grant> Acquire(const ForegroundGame& scope, BootMillis now);
    std::optional<Grant> Renew(uint64_t token, const ForegroundGame& scope, BootMillis now);
    Release ReleaseGame(uint64_t token, const ForegroundGame& scope, BootMillis now);
    void Tick(BootMillis now);
    std::optional<BootMillis> NextDeadline() const;

  private:
    struct ActiveLease {
        ForegroundGame scope;
        Grant grant;
        Ownership ownership;
    };

    struct PendingRestore {
        Ownership ownership;
        BootMillis at;
    };

    bool OwnsLocked(uint64_t token, const ForegroundGame& scope) const;
    bool RecordOwnershipLocked(Ownership state);
    Release TryRestoreLocked(Ownership expected, BootMillis now);
    void TickLocked(BootMillis now);

    SceneNode& node_;
    OwnershipJournal& journal_;
    uint64_t nextToken_;
    mutable std::mutex lock_;
    bool initialized_ = false;
    std::optional<ActiveLease> active_;
    std::optional<PendingRestore> pendingRestore_;
};

}  // namespace athens::thermal
