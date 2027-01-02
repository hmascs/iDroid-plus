// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;

/** One immutable download plan. A system version is independent of the selected device. */
final class FirmwareRelease {
    // iPhone customer restore images. Members, inflated sizes and cache IDs are checked again
    // by fwprep. Sizes here are ZIP sizes, used for ranges, progress and free space.
    // iOS 18.6.2 (22G100) is an optional older system beside iOS 27. Its shared-cache
    // layout differs between the A15/A16 phones; fwprep carries the matching code patches.
    static final FirmwareRelease IOS_18 = cdn("18.6.2", "22G100",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-20981/FB2735B0-A2A2-43AB-8483-331E776BF71F/iPhone14,7_18.6.2_22G100_Restore.ipsw",
            9178153651L, "DeviceTree.d27ap.im4p", "043-18958-102.dmg", "043-19195-102.dmg.aea", "043-19442-102.dmg.aea",
            new long[] {50882L, 8216807L, 1677721600L, 6979321856L},
            new long[] {0x797f3f58L, 0x657e11d2L, 0x8464aa0dL, 0x16b671daL});
    static final FirmwareRelease IOS_18_PLUS = cdn("18.6.2", "22G100",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-21587/D58C7E99-6E0D-41F9-8295-7DDE58407ECD/iPhone14,8_18.6.2_22G100_Restore.ipsw",
            9177265316L, "DeviceTree.d28ap.im4p", "043-18958-102.dmg", "043-19182-102.dmg.aea", "043-19423-102.dmg.aea",
            new long[] {48772L, 8216807L, 1677721600L, 6979321856L},
            new long[] {0x39227137L, 0x657e11d2L, 0x65f8173aL, 0xa97c9d14L});
    static final FirmwareRelease IOS_18_13_PRO_MAX = cdn("18.6.2", "22G100",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-21153/ED308811-5B2F-4A08-A50A-CCA10C7C9A8C/iPhone14,3_18.6.2_22G100_Restore.ipsw",
            9224154822L, "DeviceTree.d64ap.im4p", "043-18958-102.dmg", "043-19315-102.dmg.aea", "043-19235-102.dmg.aea",
            new long[] {48316L, 8216807L, 1677721600L, 7046430720L},
            new long[] {0x84b6d77eL, 0x657e11d2L, 0xda1d95c7L, 0x5dbe6effL});
    static final FirmwareRelease IOS_18_SE_3 = cdn("18.6.2", "22G100",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-21069/96BF6917-778F-4201-A1F8-7C001CC09340/iPhone14,6_18.6.2_22G100_Restore.ipsw",
            8847873997L, "DeviceTree.d49ap.im4p", "043-18958-102.dmg", "043-19575-102.dmg.aea", "043-19022-102.dmg.aea",
            new long[] {47699L, 8216807L, 1677721600L, 6710886400L},
            new long[] {0x75def82dL, 0x657e11d2L, 0x680d9368L, 0x3beded7aL});
    static final FirmwareRelease IOS_18_14_PRO = cdn("18.6.2", "22G100",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-20972/EF7B05A9-30C5-45F5-A1E4-EF4026465B85/iPhone15,2_18.6.2_22G100_Restore.ipsw",
            9335078348L, "DeviceTree.d73ap.im4p", "043-18958-102.dmg", "043-18771-102.dmg.aea", "043-18532-102.dmg.aea",
            new long[] {50066L, 8216807L, 1677721600L, 7113539584L},
            new long[] {0x15b445a4L, 0x657e11d2L, 0x981832a1L, 0xba04a12bL});
    static final FirmwareRelease IOS_18_14_PRO_MAX = cdn("18.6.2", "22G100",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-20845/DFD01253-8EB9-43F4-B5B9-4EF6A59661AA/iPhone15,3_18.6.2_22G100_Restore.ipsw",
            9312270690L, "DeviceTree.d74ap.im4p", "043-18958-102.dmg", "043-19185-102.dmg.aea", "043-19426-102.dmg.aea",
            new long[] {51590L, 8216807L, 1677721600L, 7113539584L},
            new long[] {0x8d11ddf3L, 0x657e11d2L, 0xc5ec6c2fL, 0x4ac435f3L});
    static final FirmwareRelease IOS_272 = phone("27.2.1", "24B156", "c88fcdd7-5c0b-4f57-81f3-42fc081327fc",
            11435790353L, "141-08824-252.dmg", "141-09773-235.dmg.aea", "141-10327-223.dmg.aea",
            new long[] {51588L, 8965061L, 2415919104L, 8388608000L},
            new long[] {0x30587b1aL, 0xa8a4f0abL, 0x6d198275L, 0xc605cae4L});
    static final FirmwareRelease IOS_273 = phone("27.3.1", "24C101", "991bb617-e029-4f55-b750-b7481b36af1e",
            11565832408L, "141-82350-115.dmg", "141-81792-113.dmg.aea", "141-80802-107.dmg.aea",
            new long[] {51588L, 9162870L, 2483027968L, 8455716864L},
            new long[] {0x01bce8f1L, 0x95dc7b37L, 0x703990c5L, 0x58d51d73L});

    final String version, build, ipswUrl;
    final long ipswSize;
    final String[] members;
    final long[] sizes;
    private final long[] crc;

    FirmwareRelease(String version, String build, String url, long size, String[] members, long[] sizes, long[] crc) {
        if (members.length != sizes.length || (crc != null && crc.length != members.length))
            throw new IllegalArgumentException("Mismatched member table");
        this.version = version;
        this.build = build;
        this.ipswUrl = url;
        this.ipswSize = size;
        this.members = members;
        this.sizes = sizes;
        this.crc = crc;
    }

    private static FirmwareRelease phone(String version, String build, String folder, long size,
                                         String app, String os, String system, long[] sizes, long[] crc) {
        return phone("iPhone14,7", "DeviceTree.d27ap.im4p", version, build, folder, size, app, os, system, sizes, crc);
    }

    private static FirmwareRelease cdn(String version, String build, String url, long size,
                                       String deviceTree, String app, String os, String system,
                                       long[] sizes, long[] crc) {
        return new FirmwareRelease(version, build, url, size,
                new String[] {"Firmware/all_flash/" + deviceTree, app, os, system}, sizes, crc);
    }

    static FirmwareRelease phone(String model, String tree, String version, String build, String folder, long size,
                                 String app, String os, String system, long[] sizes, long[] crc) {
        return new FirmwareRelease(version, build,
                "https://updates.cdn-apple.com/2026FallFCS/" + folder + "/" + model + "_" + version + "_" + build + "_Restore.ipsw",
                size, new String[] {"Firmware/all_flash/" + tree, app, os, system}, sizes, crc);
    }

    /** Whether the app itself can download this release from Apple (as opposed to a picked local IPSW). */
    boolean downloadable() {
        return ipswUrl != null && !ipswUrl.isEmpty() && crc != null;
    }

    boolean isPhone() {
        return crc != null;
    }

    String deviceTree() {
        String member = members[0];
        return member.substring(member.lastIndexOf('/') + 1);
    }

    File directory(File home) {
        File base = new File(home, "firmware");
        // Both iPhone builds have a tree of the same name and size, but different contents.
        return isPhone() ? new File(base, build) : base;
    }

    boolean matches(int index, long length, long checksum) {
        return sizes[index] == length && (crc == null || crc[index] == checksum);
    }

    long downloadTotal() {
        long total = 0;
        for (long size : sizes) total += size;
        return total;
    }

    String appCryptex() {
        for (String member : members) if (member.endsWith(".dmg")) return member;
        return null;
    }
}
