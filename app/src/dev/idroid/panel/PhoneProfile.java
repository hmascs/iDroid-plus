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
    IPHONE_13_PRO_MAX("iPhone14,3", "iPhone 13 Pro Max", "A15", 1284, 2778, 458,
            FirmwareRelease.IOS_18_13_PRO_MAX,
            model("iPhone14,3", "DeviceTree.d64ap.im4p", "27.2.1", "24B156", "222be7c8-089c-400a-9c54-c90cdbd3b7d0",
                    11548936426L, "141-08824-252.dmg", "141-10360-236.dmg.aea", "141-09734-223.dmg.aea",
                    new long[] {48935L, 8965061L, 2415919104L, 8522825728L},
                    new long[] {0xd73cfc4fL, 0xa8a4f0abL, 0xfd0d06e5L, 0x1155c7f9L}),
            model("iPhone14,3", "DeviceTree.d64ap.im4p", "27.3.1", "24C101", "941d315b-3a11-43cb-98cb-24f567197934",
                    11679003014L, "141-82350-115.dmg", "141-81368-113.dmg.aea", "141-82079-108.dmg.aea",
                    new long[] {48936L, 9162870L, 2483027968L, 8589934592L},
                    new long[] {0x0671bd39L, 0x95dc7b37L, 0x66db2087L, 0x23988247L})),
    IPHONE_SE_3("iPhone14,6", "iPhone SE (3rd generation)", "A15", 750, 1334, 326,
            FirmwareRelease.IOS_18_SE_3,
            model("iPhone14,6", "DeviceTree.d49ap.im4p", "27.2.1", "24B156", "79176c45-132f-44d8-8f2b-7d8330ece2c3",
                    11104859103L, "141-08824-252.dmg", "141-09479-234.dmg.aea", "141-08816-224.dmg.aea",
                    new long[] {48330L, 8965061L, 2415919104L, 8120172544L},
                    new long[] {0x94fcd720L, 0xa8a4f0abL, 0xb07c0c2fL, 0xd99eb68aL}),
            model("iPhone14,6", "DeviceTree.d49ap.im4p", "27.3.1", "24C101", "6c767de5-0a9b-492f-b65d-ef2a90624849",
                    11234903380L, "141-82350-115.dmg", "141-81412-114.dmg.aea", "141-82506-107.dmg.aea",
                    new long[] {48298L, 9162870L, 2483027968L, 8187281408L},
                    new long[] {0x367d7f15L, 0x95dc7b37L, 0x4ae9f412L, 0x5b850cbdL})),
    IPHONE_14_PRO("iPhone15,2", "iPhone 14 Pro", "A16", 1179, 2556, 460,
            FirmwareRelease.IOS_18_14_PRO,
            model("iPhone15,2", "DeviceTree.d73ap.im4p", "27.2.1", "24B156", "c8706739-7c62-4ce1-82dd-5cae7bb63fbe",
                    11595753374L, "141-08824-252.dmg", "141-09733-235.dmg.aea", "141-10354-223.dmg.aea",
                    new long[] {50837L, 8965061L, 2415919104L, 8522825728L},
                    new long[] {0xb4c8d240L, 0xa8a4f0abL, 0x9c066aabL, 0x0a374cccL}),
            model("iPhone15,2", "DeviceTree.d73ap.im4p", "27.3.1", "24C101", "5fd55d16-adc0-4877-8070-9abf2c02e44b",
                    11725902755L, "141-82350-115.dmg", "141-81192-114.dmg.aea", "141-82255-107.dmg.aea",
                    new long[] {50833L, 9162870L, 2483027968L, 8589934592L},
                    new long[] {0x684460aaL, 0x95dc7b37L, 0x045514daL, 0xc26c7b69L})),
    IPHONE_14_PRO_MAX("iPhone15,3", "iPhone 14 Pro Max", "A16", 1290, 2796, 460,
            FirmwareRelease.IOS_18_14_PRO_MAX,
            model("iPhone15,3", "DeviceTree.d74ap.im4p", "27.2.1", "24B156", "fe882d49-2b4e-4f20-861c-7a49b87a0f32",
                    11569906998L, "141-08824-252.dmg", "141-10350-235.dmg.aea", "141-09780-223.dmg.aea",
                    new long[] {52407L, 8965061L, 2415919104L, 8522825728L},
                    new long[] {0xd6c1af96L, 0xa8a4f0abL, 0x05739be5L, 0x3576e45bL}),
            model("iPhone15,3", "DeviceTree.d74ap.im4p", "27.3.1", "24C101", "a0623aed-837b-4078-85ac-f0a161aa12e9",
                    11699962064L, "141-82350-115.dmg", "141-82070-113.dmg.aea", "141-80994-107.dmg.aea",
                    new long[] {52406L, 9162870L, 2483027968L, 8589934592L},
                    new long[] {0x858565baL, 0x95dc7b37L, 0xaa1028ceL, 0x85428a58L}));

    public final String model, name, chip;
    public final int width, height, ppi;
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
        return model("iPhone14,8", "DeviceTree.d28ap.im4p", version, build, folder, size, app, os, system, sizes, crc);
    }

    private static FirmwareRelease model(String model, String tree, String version, String build, String folder, long size,
                                         String app, String os, String system, long[] sizes, long[] crc) {
        return FirmwareRelease.phone(model, tree, version, build, folder, size, app, os, system, sizes, crc);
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

    /** Every system version this model can install and boot. */
    FirmwareRelease[] allReleases() {
        return releases.clone();
    }

    /** Preserve pre-profile preferences, including partially completed setup, for iPhone 14. */
    String key(String base) {
        return this == IPHONE_14 ? base : base + "." + model;
    }
}
