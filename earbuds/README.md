# Athens earbud controls

Infinity X Settings binds to `com.xiaomi.bluetooth.earbuds.EarbudsService` while
the paired, connected device's details page is resumed. There is no boot
receiver, launcher activity, cloud fetch, OTA update or voice assistant service.
The backend's package name selects the stock protocol's MIUI target-app ID;
the OEM application itself is never instantiated.

## Inputs and protocol

Run the manifest repository's `tools/prepare-earbuds.py` against the Athens 406
dump. It checks the reviewed SHA-256 hashes before copying both inputs:

| Input | SHA-256 |
| --- | --- |
| system_ext/app/BluetoothExtension/BluetoothExtension.apk | 392ef7e2265f5df7739329e27b57f20a339533bea75a0752aa0e630256bac213 |
| system_ext/lib64/libxm_bluetooth.so | b82f0c4c531e616566350741e3bd7e87ff39a319f58edd3823c22ab61c6b3c4e |

The complete APK is an immutable class container, not an installed package.
`MmaBackend` loads its SDK with `PathClassLoader`, resolving the app's native
library symlink before setting the native search path. The original
`com.xiaomi.bluetooth.mma.h.e(Context).g()` singleton must be used: the SDK's
`DataHandler` sends through `mma.i`, which obtains this same engine.
Creating a separate `BluetoothEngineImpl` would leave that transport disconnected.
The singleton keeps its own handlers and profile proxies for the process lifetime;
all access is serialized on the main looper, with socket I/O performed by SDK
threads. Per-page listeners, polling and control connections are released on close.

After authentication, the OEM router requires a registered MIUI role-1 receiver.
`MmaBackend` registers the selected control device and feeds its received packets
to that device's SDK `DataHandler`, matching the factory `g1.b` callback. Without
this receiver, authentication succeeds but valid config replies never complete
the SDK's pending commands. The registration reuses the authenticated channel
and is removed before that channel is closed.

The original native challenge/response authentication is retained. The app
first connects to the paired device's RFCOMM UUID
`0000fd2d-0000-1000-8000-00805f9b34fb`, waits for the SDK's authenticated state 4,
then queries the following alternatives in order:

If RFCOMM connection/authentication fails, a limited BLE scan uses the stock
`ParseScanData` parser to match the advertised EDR address to the selected paired
device (or the same BLE address when no EDR address is advertised). It then uses
the SDK's BLE transport with the reported vendor/product IDs and no new pairing
request. A device name or signal strength cannot select the target. This scan
uses its own Android callback, so stopping it does not cancel another app's scan.

| Read | Required response | Write |
| --- | --- | --- |
| CMD_GET_DEVICE_CONFIG (243), type 11 | CommonConfig 11, exactly [mode, level] | CMD_SET_DEVICE_CONFIG (242), same type |
| CMD_GET_DEVICE_RUN_INFO (9) | Explicit TLV type 9, one-byte mode | CMD_SET_TARGET_INFO (8), [2, 4, mode] |

Modes are 0 off, 1 ANC, 2 transparency. Config length includes its two-byte type,
so a two-byte value uses length 4. Levels previously read for each mode are
preserved; an unseen mode uses the stock UI's default level 0. This port exposes
the mode selector, not an unverified strength slider. It does not infer ANC
support from a device name, vendor ID, or the legacy response getter's default 0.
The corresponding 406 code is `g1.g` (queries/writes), `FragmentHandler`
(`saveLastAncLevel` and mode constants), `ProtocolHelper.parseDeviceRunInfo`,
`BluetoothSpp`, `BluetoothAuth` and `BluetoothEngineImpl`.
Config type 35 controls silent firmware upgrades; it is never queried, displayed
or written as an ANC mode.

Settings exchanges OPEN (1), SET_MODE (2), CLOSE (3), STATE (4) and BATTERY (5)
over the signature-protected Messenger contract. STATE contains the device
address, mode, mode mask, busy and error. The card marks a mode selected after
device readback. Late replies are rejected by generation.

For MMA, GetTargetInfo (2) supplies the initial battery snapshot and
ReportDeviceStatus (14) supplies updates. BATTERY carries the device address,
three levels ordered left, right, case, and a charging bit for each component.
Levels outside 0–100 are reported as unknown.
Channel teardown calls `disconnectChannel`, never the SDK's `disconnect`, which
would also disconnect A2DP/HFP.

## Firmware coverage and limits

The 406 SDK includes Xiaomi/Redmi MMA and third-party definitions for 1MORE
(Air2 Pro/Air2S/Pokemon), ZMI (B508/B608/NZBT01/TW100/TW101/WBS02) and Jieli
(AI2000/ANBEI/S18). The common backend is vendor-neutral and can expose these
devices only if they implement an authenticated MMA channel and one of the
reviewed ANC replies above. Those definitions alone are not a tested support list;
some devices have custom commands or no ANC capability. The runtime validation
below covers Xiaomi Buds 6 state reads; other models remain unverified.

Models whose BLE advertisements cannot be matched to the paired device, or whose
protocol is supplied only by a downloaded OEM plugin, remain unsupported. The
factory AirPods implementation is a separate L2CAP protocol. This port implements
that family in `AirPodsBackend`, rather than sending MMA commands to it.

## AirPods control channel

On page entry, `EarbudsService` queries DIP SDP for the selected connected,
paired device. A primary record with vendor source 1 and vendor ID 0x004c selects
the AirPods backend only for the 406 ANC model codes
`1B20/0E20/1420/2420/2720/0A20/1F20`. Product IDs are converted to the factory
table's little-endian byte strings. Records from another device or UUID are
ignored. Missing/failed SDP falls back to the existing MMA probe; it does not
guess an AirPods model from its name or a nearby BLE advertisement.

The backend opens a classic L2CAP socket on PSM 0x1001 (4097). A hidden
`BluetoothSocket.setL2capBasicMode` option passes flag bit 6 through the existing
socket manager to the outgoing classic native path. Both cfg.fcr.mode and
ertm_info.preferred_mode select Basic Mode. Default sockets, LE CoC and listeners
keep their existing behavior; no persistent MAC whitelist or global stack-mode
change is used. The Bluetooth module patch must accompany the app patch.

The four initialization packets and 100 ms spacing follow stock 406. Connection
has a 5-second deadline; after connection, the UI waits up to 8 seconds for an
actual listening-mode notification. Sends and reads use separate workers; close
also closes a pending connection and removes deadlines. Only the control socket
is closed when leaving Settings.

Control identifier 0x0d uses wire values 1 off, 2 ANC, 3 transparency and 4
adaptive, independently of MMA's values. This mapping is documented by the
[LibrePods protocol analysis](https://github.com/librepods-org/librepods/blob/main/docs/control_commands.md)
and agrees with the stock packet shape. A write is displayed as successful only
after a matching device notification; a 4-second deadline preserves the last
reported mode and marks the operation failed. The reader retains partial frames
and processes multiple control frames per read.

Base modes are offered only after a real listening-mode reply. Adaptive is added
only if this device reports wire value 4; the configurable listening-mode bitmask
is not treated as hardware capability. Initialization permits the Off mode as
the factory implementation does. These are source-level integrations, not a
claim that every listed model's firmware has been tested.

The updated AthensEarbuds module builds successfully. A temporary component on
an Athens device completed Xiaomi Buds 6 authentication and returned six real config-11
state replies across two open/close sessions (mode 0, modeMask 7, no errors or
command timeouts). A command-line Messenger client exercised the installed
service; it sent no SET_MODE requests and did not open a UI. The original
component was restored after this check. Actual mode switching, Settings UI,
AirPods and other models were not tested in this validation, and no new full OTA
was built.
