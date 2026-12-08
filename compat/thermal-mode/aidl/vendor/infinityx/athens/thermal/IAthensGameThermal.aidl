package vendor.infinityx.athens.thermal;

import vendor.infinityx.athens.thermal.ThermalGameScope;

@VintfStability
interface IAthensGameThermal {
    const int RELEASE_STALE = 0;
    const int RELEASE_BALANCED = 1;
    const int RELEASE_PENDING = 2;
    const int RELEASE_DISPLACED = 3;

    const int MODE_UNCONFIRMED = 0;
    const int MODE_PERFORMANCE = 18;
    const int MODE_BALANCED = 19;
    const int VERSION_WITH_PERFORMANCE_SCENE = 2;

    // Only system_server may call the service. It must resolve the current arguments from WM.
    // A positive token confirms sconfig readback. Firmware application has separate evidence.
    long acquire(in ThermalGameScope game);
    boolean renew(long token, in ThermalGameScope game);
    int release(long token, in ThermalGameScope game);
    int getMode(in ThermalGameScope game);
}
