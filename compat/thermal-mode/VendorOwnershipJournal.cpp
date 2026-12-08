#include "ThermalSceneLease.h"

#include <android-base/properties.h>

namespace athens::thermal {
namespace {

constexpr char kOwnerProperty[] = "vendor.athens.thermal.scene_state";

}  // namespace

std::optional<Ownership> VendorOwnershipJournal::Read() {
    const std::string value = android::base::GetProperty(kOwnerProperty, "");
    if (value == "uninitialized") return Ownership::kUninitialized;
    if (value == "idle") return Ownership::kIdle;
    if (value == "owned") return Ownership::kOwned;
    if (value == "owned20") return Ownership::kOwned20;
    if (value == "owned25") return Ownership::kOwned25;
    return std::nullopt;
}

bool VendorOwnershipJournal::Write(Ownership state) {
    switch (state) {
        case Ownership::kIdle: return android::base::SetProperty(kOwnerProperty, "idle");
        case Ownership::kOwned: return android::base::SetProperty(kOwnerProperty, "owned");
        case Ownership::kOwned20: return android::base::SetProperty(kOwnerProperty, "owned20");
        case Ownership::kOwned25: return android::base::SetProperty(kOwnerProperty, "owned25");
        case Ownership::kUninitialized: return false;
    }
    return false;
}

}  // namespace athens::thermal
