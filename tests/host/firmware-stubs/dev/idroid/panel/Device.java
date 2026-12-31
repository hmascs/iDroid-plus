// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

enum Device {
    PHONE, PAD;
    static Device current = PHONE;
    final String model = "iPhone14,7";
    final FirmwareRelease firmware = new FirmwareRelease("27.2.1", "24B156", "", 4,
            new String[] {"Firmware/all_flash/tree.im4p", "app.dmg", "os.dmg.aea", "system.dmg.aea"},
            new long[] {1, 1, 1, 1}, null);
    boolean iphone() { return this == PHONE; }
    FirmwareRelease downloadFirmware(android.content.Context c) { return firmware; }
    final long[] installWeights = {1, 1, 1, 1, 1};

    static Device current(android.content.Context c) { return current; }
    java.io.File home(android.content.Context c) { return this == PHONE ? c.files : new java.io.File(c.files, "ipad"); }
    String model(android.content.Context c) { return model; }
    String deviceTree(android.content.Context c) { return "tree.im4p"; }
}
