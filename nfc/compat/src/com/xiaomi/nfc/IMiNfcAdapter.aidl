package com.xiaomi.nfc;

// The IDs are fixed by the HyperOS 406 client. AIDL adds FIRST_CALL_TRANSACTION.
interface IMiNfcAdapter {
    int getSeRouting() = 0;
    int getVersion() = 9;
    int getFeatureVersion(String feature) = 10;
    int activateSeInterface() = 21;
    int deactivateSeInterface() = 22;
    void stopPoll(int mode) = 23;
    void startPoll() = 24;
}
