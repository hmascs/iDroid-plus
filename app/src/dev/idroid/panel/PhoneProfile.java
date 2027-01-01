// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/**
 * Variants from OpenDroid's device picker (Awdndczs/OpenDroid, d39603c5).
 * The advertised screen is independent of the host's rendering resolution.
 * Only models with verified firmware and shared-cache layouts get install plans.
 */
enum PhoneProfile {
    IPHONE_14("iPhone14,7", "iPhone 14", "A15", 1170, 2532, 460,
            FirmwareRelease.IOS_18, FirmwareRelease.IOS_272, FirmwareRelease.IOS_273),
    IPHONE_14_PLUS("iPhone14,8", "iPhone 14 Plus", "A15", 1284, 2778, 458,
            FirmwareRelease.IOS_18_PLUS,
            plus("27.2.1", "24B156", "0ec03e65-d2f4-4a62-9710-32e28e126e60",
                    11434857900L, "141-08824-252.dmg", "141-10943-234.dmg.aea", "141-10147-223.dmg.aea",
                    new long[] {49453L, 8965061L, 2415919104L, 8388608000L},
                    new long[] {0xc3efb3ccL, 0xa8a4f0abL, 0x9788cf46L, 0x3da59516L}),
            plus("27.3.1", "24C101", "d16fca30-1290-4bff-a50e-6e65968a1f22",
                    11564923858L, "141-82350-115.dmg", "141-81573-114.dmg.aea", "141-82286-107.dmg.aea",
                    new long[] {49454L, 9162870L, 2483027968L, 8455716864L},
                    new long[] {0x30ce4d6eL, 0x95dc7b37L, 0x39c26025L, 0x6534862aL})),
    IPHONE_13_PRO_MAX("iPhone14,3", "iPhone 13 Pro Max", "A15", 1284, 2778, 458),
    IPHONE_SE_3("iPhone14,6", "iPhone SE (3rd generation)", "A15", 750, 1334, 326),
    IPHONE_14_PRO("iPhone15,2", "iPhone 14 Pro", "A16", 1179, 2556, 460),
    IPHONE_14_PRO_MAX("iPhone15,3", "iPhone 14 Pro Max", "A16", 1290, 2796, 460);

    final String model, name, chip;
    final int width, height, ppi;
    private final FirmwareRelease[] releases;

    PhoneProfile(String model, String name, String chip, int width, int height, int ppi,
                 FirmwareRelease... releases) {
        this.model = model;
        this.name = name;
        this.chip = chip;
        this.width = width;
        this.height = height;
        this.ppi = ppi;
        this.releases = releases;
    }

    private static FirmwareRelease plus(String version, String build, String folder, long size,
                                        String app, String os, String system, long[] sizes, long[] crc) {
        return new FirmwareRelease(version, build,
                "https://updates.cdn-apple.com/2026FallFCS/" + folder + "/iPhone14,8_" + version + "_" + build + "_Restore.ipsw",
                size, new String[] {"Firmware/all_flash/DeviceTree.d28ap.im4p", app, os, system}, sizes, crc);
    }

    static PhoneProfile forModel(String model) {
        for (PhoneProfile profile : values()) if (profile.model.equals(model)) return profile;
        return null;
    }

    boolean supported() {
        return releases.length != 0;
    }

    FirmwareRelease release(String build) {
        for (FirmwareRelease r : releases) if (r.build.equals(build)) return r;
        return null;
    }

    FirmwareRelease latest() {
        return supported() ? releases[releases.length - 1] : null;
    }

    /** Preserve pre-profile preferences, including partially completed setup, for iPhone 14. */
    String key(String base) {
        return this == IPHONE_14 ? base : base + "." + model;
    }
}
