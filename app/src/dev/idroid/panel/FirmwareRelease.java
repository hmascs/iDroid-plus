// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;

/** One immutable download plan. A system version is independent of the selected device. */
final class FirmwareRelease {
    // iPhone14,7 customer restore images. Members, inflated sizes and cache IDs are checked
    // again by fwprep. Sizes here are ZIP sizes, used for ranges, progress and free space.
    /** iOS 18.6.2 (22G100): experimental, installed only from a local IPSW (no Apple CDN plan yet). */
    static final FirmwareRelease IOS_18 = local("18.6.2", "22G100",
            "Firmware/all_flash/DeviceTree.d27ap.im4p", "043-18958-102.dmg", "043-19195-102.dmg.aea", "043-19442-102.dmg.aea",
            new long[] {50862L, 16777216L, 1677721600L, 6979321856L});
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
    /** Not downloadable from Apple by this app: installed from an IPSW the user picks. */
    final boolean localOnly;
    private final long[] crc;

    FirmwareRelease(String version, String build, String url, long size, String[] members, long[] sizes, long[] crc) {
        this(version, build, url, size, members, sizes, crc, false);
    }

    FirmwareRelease(String version, String build, String url, long size, String[] members, long[] sizes, long[] crc,
                    boolean localOnly) {
        if (members.length != sizes.length || (crc != null && crc.length != members.length))
            throw new IllegalArgumentException("Mismatched member table");
        this.version = version;
        this.build = build;
        this.ipswUrl = url;
        this.ipswSize = size;
        this.members = members;
        this.sizes = sizes;
        this.crc = crc;
        this.localOnly = localOnly;
    }

    private static FirmwareRelease local(String version, String build, String deviceTree, String app, String os,
                                         String system, long[] sizes) {
        return new FirmwareRelease(version, build, "", 0, new String[] {deviceTree, app, os, system}, sizes, null, true);
    }

    /** Whether the app itself can download this release from Apple (as opposed to a picked local IPSW). */
    boolean downloadable() {
        return !localOnly && ipswUrl != null && !ipswUrl.isEmpty();
    }

    private static FirmwareRelease phone(String version, String build, String folder, long size,
                                         String app, String os, String system, long[] sizes, long[] crc) {
        return phone("iPhone14,7", "DeviceTree.d27ap.im4p", version, build, folder, size, app, os, system, sizes, crc);
    }

    static FirmwareRelease phone(String model, String tree, String version, String build, String folder, long size,
                                 String app, String os, String system, long[] sizes, long[] crc) {
        return new FirmwareRelease(version, build,
                "https://updates.cdn-apple.com/2026FallFCS/" + folder + "/" + model + "_" + version + "_" + build + "_Restore.ipsw",
                size, new String[] {"Firmware/all_flash/" + tree, app, os, system}, sizes, crc);
    }

    boolean isPhone() {
        return crc != null || localOnly;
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
