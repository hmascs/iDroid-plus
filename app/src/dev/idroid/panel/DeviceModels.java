// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** iOS 27 iPhone sales-identity presets, mirrored by fwprep/device_profile.go. */
final class DeviceModels {
    private DeviceModels() {}

    private static final String PREFS = "panel";
    private static final String KEY = "device_profile";
    private static final String SIRI_AI = "siri_ai";
    static final String DEFAULT_ID = "air-cn";

    static final class Preset {
        final String id;
        final String model;
        final String regulatory;
        final String region;
        final String modelNumber;
        final String productName;
        final boolean chinaAI;
        final int title;

        Preset(String id, String model, String regulatory, String region, String modelNumber,
                String productName, boolean chinaAI, int title) {
            this.id = id;
            this.model = model;
            this.regulatory = regulatory;
            this.region = region;
            this.modelNumber = modelNumber;
            this.productName = productName;
            this.chinaAI = chinaAI;
            this.title = title;
        }
    }

    private static final List<Preset> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new Preset("air-cn", "iPhone18,4", "A3518", "CH/A", "MG364CH", "iPhone Air", true,
                    R.string.device_profile_air_cn),
            new Preset("pro17-cn", "iPhone18,1", "A3524", "CH/A", "MG8T4CH", "iPhone 17 Pro", true,
                    R.string.device_profile_pro17_cn),
            new Preset("air-hk", "iPhone18,4", "A3517", "ZA/A", "MG2P4ZP", "iPhone Air", false,
                    R.string.device_profile_air_hk),
            new Preset("air-us", "iPhone18,4", "A3260", "LL/A", "MG2P4LL", "iPhone Air", false,
                    R.string.device_profile_air_us),
            new Preset("air-jp", "iPhone18,4", "A3516", "J/A", "MG2P4J", "iPhone Air", false,
                    R.string.device_profile_air_jp)));

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static List<Preset> all() {
        return PRESETS;
    }

    static Preset selected(Context c) {
        String id = prefs(c).getString(KEY, DEFAULT_ID);
        for (Preset p : PRESETS) if (p.id.equals(id)) return p;
        return PRESETS.get(0);
    }

    static String selectedId(Context c) {
        return selected(c).id;
    }

    static String label(Context c, Preset p) {
        return c.getString(p.title);
    }

    static void choose(Context c, Preset p) {
        prefs(c).edit().putString(KEY, p.id).apply();
    }

    /** Whether the App asks fwprep to force-enable Siri AI / Apple Intelligence. */
    static boolean siriAIEnabled(Context c) {
        return prefs(c).getBoolean(SIRI_AI, true);
    }

    static void setSiriAIEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(SIRI_AI, on).apply();
    }
}
