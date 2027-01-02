// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

enum Device {
    PHONE, PAD, PHONE_18;
    static Device current = PHONE;
    final String model = "iPhone14,7", version = "18.6.2";
    final String[] members = {"Firmware/all_flash/tree.im4p", "app.dmg", "os.dmg.aea", "system.dmg.aea"};
    final FirmwareRelease firmware = new FirmwareRelease("27.2.1", "24B156", "", 4,
            new String[] {"Firmware/all_flash/tree.im4p", "app.dmg", "os.dmg.aea", "system.dmg.aea"},
            new long[] {1, 1, 1, 1}, null);
    final long[] installWeights = {1, 1, 1, 1, 1};

    boolean iphone() { return this == PHONE || this == PHONE_18; }
    boolean latest() { return this != PHONE_18; }
    FirmwareRelease downloadFirmware(android.content.Context c) { return firmware; }
    static Device current(android.content.Context c) { return current; }
    java.io.File home(android.content.Context c) { return this == PHONE ? c.files : new java.io.File(c.files, "ipad"); }
    String model(android.content.Context c) { return model; }
    String deviceTree(android.content.Context c) { return "tree.im4p"; }
    String deviceTree() { return "tree.im4p"; }
}
