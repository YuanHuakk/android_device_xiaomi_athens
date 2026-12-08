/* SPDX-License-Identifier: Apache-2.0 */
package com.xiaomi.bluetooth.earbuds;

// Each protocol maps device values to the common Settings mode IDs.
import android.bluetooth.BluetoothDevice;

interface EarbudsBackend {
    void connect(BluetoothDevice device) throws ReflectiveOperationException;

    void setMode(int mode);

    void close();
}
