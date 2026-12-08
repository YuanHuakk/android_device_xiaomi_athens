// SPDX-License-Identifier: Apache-2.0

package android.app;

/** @hide The stock NFC listener type instantiated during startup. */
oneway interface IWindowSecureChangeListener {
    void onSecureChangeCallback(String windowName, boolean hasSecure);
}
