// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/blacktop/go-plist"
)

// Siri AI / Apple Intelligence daemons iDroid keeps disabled by default to avoid boot
// storms. Each preset restores them strictly on demand through syncRestoredJobs, which
// keeps their Mach services and lets launchd start them when Settings or assistantd asks.
var siriAIServiceLabels = []string{
	"com.apple.contextstored",
	"com.apple.coreduetd",
	"com.apple.suggestd",
	"com.apple.siriknowledged",
	"com.apple.modelcatalogd",
	"com.apple.modelmanagerd",
	"com.apple.visualintelligenced",
	"com.apple.intelligenceflowd",
	"com.apple.intelligencecontextd",
	"com.apple.intelligenceplatformd",
	"com.apple.intelligencetasksd",
	"com.apple.callintelligenced",
	"com.apple.fitnessintelligenced",
	"com.apple.servicesintelligenced",
	"com.apple.spotlightknowledged",
	"com.apple.spotlightknowledged.updater",
	"com.apple.parsecd",
	"com.apple.triald",
	"com.apple.ospredictiond",
	"com.apple.milod",
}

const (
	assistantBackedupPrefs = "private/var/mobile/Library/Preferences/com.apple.assistant.backedup.plist"
	siriPrefsDomain        = "private/var/preferences/FeatureFlags/Domain"
	eligibilityOverrides   = "Library/Caches/NeverRestore/eligibility_overrides.data"
)

// enableSiriAI prepares the user-visible Apple Intelligence/Siri AI state for an iOS 27
// phone root. The eligibility override lets assistantd select the Linwood/Siri AI mode;
// the FeatureFlags enable Linwood and, for the China profiles, the mainland path that
// makes a CH/A device eligible for the domestic Siri AI experience.
func enableSiriAI(root string, p deviceProfile) error {
	if !isIOS27Root(root) || !phoneRoot(root) {
		return nil
	}
	var errs []error
	if err := seedAssistantAIPrefs(root, p); err != nil {
		errs = append(errs, err)
	}
	if err := seedSiriFeatureFlags(root, p); err != nil {
		errs = append(errs, err)
	}
	if err := seedEligibilityOverrides(root); err != nil {
		errs = append(errs, err)
	}
	if err := seedEligibilityFallback(root); err != nil {
		errs = append(errs, err)
	}
	return errors.Join(errs...)
}

// The preferences, FeatureFlags and eligibility files enableSiriAI writes. Turning
// the Siri AI switch off removes exactly these, so the presets are not left behind
// on the next boot.
var siriAIPrefKeys = []string{
	"Enable Offline Mode For Apple Intelligence",
	"AFIsLinwoodUserSettingOn",
	"appleIntelligenceFallbackEnabled",
	"Session Language",
	"SiriLanguageCode",
	"SiriRegionIdentifier",
	"SiriScriptCode",
	"siriAIOverride",
	"siriAIInChinaMainland",
}

var siriAIFlagKeys = []string{
	"Campo", "Linwood", "LinwoodChinaMainland", "linwood_override",
	"assistant_engine", "assisted_linwood",
}

// disableSiriAI undoes what enableSiriAI seeds when the Siri AI switch is off. Only
// keys and files this file owns are removed; the system recreates its own defaults.
func disableSiriAI(root string) error {
	if !isIOS27Root(root) || !phoneRoot(root) {
		return nil
	}
	var errs []error
	if err := removePlistKeys(filepath.Join(root, assistantBackedupPrefs), siriAIPrefKeys); err != nil {
		errs = append(errs, err)
	}
	for _, name := range []string{"IntelligenceFlow.plist", "Siri.plist"} {
		if err := removePlistKeys(filepath.Join(root, siriPrefsDomain, name), siriAIFlagKeys); err != nil {
			errs = append(errs, err)
		}
	}
	base := filepath.Join(root, "private/var/containers/Data/System")
	matches, _ := filepath.Glob(filepath.Join(base, "*", mcmMetadataFile))
	for _, metaPath := range matches {
		raw, err := os.ReadFile(metaPath)
		if err != nil {
			continue
		}
		var meta map[string]any
		if _, err := plist.Unmarshal(raw, &meta); err != nil {
			continue
		}
		if id, _ := meta["MCMMetadataIdentifier"].(string); id != "com.apple.eligibilityd" {
			continue
		}
		if err := os.Remove(filepath.Join(filepath.Dir(metaPath), eligibilityOverrides)); err != nil && !os.IsNotExist(err) {
			errs = append(errs, err)
		}
	}
	for _, rel := range []string{
		"private/var/db/os_eligibility/eligibility.plist",
		"private/var/db/eligibilityd/eligibility.plist",
	} {
		if err := os.Remove(filepath.Join(root, rel)); err != nil && !os.IsNotExist(err) {
			errs = append(errs, err)
		}
	}
	return errors.Join(errs...)
}

func removePlistKeys(path string, keys []string) error {
	raw, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	var doc map[string]any
	if _, err := plist.Unmarshal(raw, &doc); err != nil {
		return fmt.Errorf("%s: %v", path, err)
	}
	changed := false
	for _, k := range keys {
		if _, ok := doc[k]; ok {
			delete(doc, k)
			changed = true
		}
	}
	if !changed {
		return nil
	}
	out, err := plist.Marshal(doc, plist.BinaryFormat)
	if err != nil {
		return err
	}
	return writeFileAtomic(path, out)
}

// siriLanguage follows the device's own language when it is a language Siri AI supports.
// Seeding a different Siri language leaves Siri AI unavailable until the model download
// matches the device language, which never finishes offline. China presets still fall
// back to Simplified Chinese, the mainland Apple Intelligence language.
func siriLanguage(root string, p deviceProfile) (lang, region, script string) {
	lang, region, script = "en-US", "US", "Latn"
	if p.ChinaAI {
		lang, region, script = "zh-CN", "CN", "Hans"
	}
	raw, err := os.ReadFile(filepath.Join(root, "private/var/mobile/Library/Preferences/.GlobalPreferences.plist"))
	if err != nil {
		return
	}
	var prefs map[string]any
	if _, err := plist.Unmarshal(raw, &prefs); err != nil {
		return
	}
	var first string
	switch list := prefs["AppleLanguages"].(type) {
	case []any:
		if len(list) > 0 {
			first, _ = list[0].(string)
		}
	case []string:
		if len(list) > 0 {
			first = list[0]
		}
	}
	if first == "" {
		return
	}
	switch {
	case strings.HasPrefix(first, "zh-Hans") || first == "zh-CN" || first == "zh_CN":
		lang, region, script = "zh-CN", "CN", "Hans"
	case strings.HasPrefix(first, "zh-Hant") || first == "zh-TW" || first == "zh-HK":
		lang, region, script = "zh-TW", "TW", "Hant"
	case strings.HasPrefix(first, "en"):
		lang, region, script = "en-US", "US", "Latn"
	case strings.HasPrefix(first, "ja"):
		lang, region, script = "ja-JP", "JP", "Jpan"
	case strings.HasPrefix(first, "ko"):
		lang, region, script = "ko-KR", "KR", "Kore"
	case strings.HasPrefix(first, "fr"):
		lang, region, script = "fr-FR", "FR", "Latn"
	case strings.HasPrefix(first, "de"):
		lang, region, script = "de-DE", "DE", "Latn"
	case strings.HasPrefix(first, "es"):
		lang, region, script = "es-ES", "ES", "Latn"
	case strings.HasPrefix(first, "pt"):
		lang, region, script = "pt-BR", "BR", "Latn"
	}
	return
}

func seedAssistantAIPrefs(root string, p deviceProfile) error {
	lang, region, script := siriLanguage(root, p)
	return mergePlist(filepath.Join(root, assistantBackedupPrefs), map[string]any{
		// AFIsLinwoodUserSettingOn is !appleIntelligenceFallbackEnabled; the exact
		// backed-up preference key is the human-readable one from AssistantServices.
		"Enable Offline Mode For Apple Intelligence": false,
		"AFIsLinwoodUserSettingOn":                   true,
		"appleIntelligenceFallbackEnabled":           false,
		"Session Language":                           lang,
		"SiriLanguageCode":                           lang,
		"SiriRegionIdentifier":                       region,
		"SiriScriptCode":                             script,
		// SiriAvailability's internal preference gate (SOLegacyPreferencesProtocol),
		// read from the same backed-up Assistant preferences on iOS 27.
		"siriAIOverride":        true,
		"siriAIInChinaMainland": p.ChinaAI,
	})
}

func mergeFeatureFlagDomain(path string, flags map[string]any) error {
	doc := map[string]any{}
	if raw, err := os.ReadFile(path); err == nil {
		if _, err := plist.Unmarshal(raw, &doc); err != nil {
			return fmt.Errorf("%s: %v", path, err)
		}
		if doc == nil {
			doc = map[string]any{}
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	for name, val := range flags {
		if old, ok := doc[name].(map[string]any); ok {
			if next, ok := val.(map[string]any); ok {
				for k, v := range next {
					old[k] = v
				}
				doc[name] = old
				continue
			}
		}
		doc[name] = val
	}
	raw, err := plist.Marshal(doc, plist.BinaryFormat)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(path, raw)
}

func seedSiriFeatureFlags(root string, p deviceProfile) error {
	dir := filepath.Join(root, siriPrefsDomain)
	if err := mergeFeatureFlagDomain(filepath.Join(dir, "IntelligenceFlow.plist"), map[string]any{
		"Campo":                map[string]any{"Enabled": true},
		"Linwood":              map[string]any{"Enabled": true},
		"LinwoodChinaMainland": map[string]any{"Enabled": p.ChinaAI},
		"linwood_override":     map[string]any{"Enabled": true},
	}); err != nil {
		return err
	}
	// 27.3.1's feature-flag table also carries the Siri AI and China-mainland flags in
	// the Siri domain; keep both domains in sync so either lookup resolves to enabled.
	return mergeFeatureFlagDomain(filepath.Join(dir, "Siri.plist"), map[string]any{
		"assistant_engine":     map[string]any{"Enabled": true},
		"assisted_linwood":     map[string]any{"Enabled": true},
		"linwood_override":     map[string]any{"Enabled": true},
		"Campo":                map[string]any{"Enabled": true},
		"Linwood":              map[string]any{"Enabled": true},
		"LinwoodChinaMainland": map[string]any{"Enabled": p.ChinaAI},
	})
}

// eligibilityOverrideArchive is the NSKeyedArchiver EligibilityOverrideData object
// eligibilityd reads from its system data container. Domains 122 (GREYMATTER),
// 155 (SIRI_MODE) and 96 (AMERICIUM, with the Linwood availability context) are
// forced to 4 (Eligible), source 2 (FORCED), matching the on-device override schema.
func eligibilityOverrideArchive() ([]byte, error) {
	dataClass := map[string]any{
		"$classname": "EligibilityOverrideData",
		"$classes":   []any{"EligibilityOverrideData", "NSObject"},
	}
	dictClass := map[string]any{
		"$classname": "NSDictionary",
		"$classes":   []any{"NSDictionary", "NSObject"},
	}
	rootClass := map[string]any{
		"$classname": "EligibilityOverride",
		"$classes":   []any{"EligibilityOverride", "NSObject"},
	}
	objs := []any{
		"$null",
		map[string]any{"overrideMap": plist.UID(2), "$class": plist.UID(15)},
		map[string]any{
			"NS.keys":    []any{plist.UID(3), plist.UID(4), plist.UID(5)},
			"NS.objects": []any{plist.UID(6), plist.UID(9), plist.UID(10)},
			"$class":     plist.UID(14),
		},
		uint64(122),
		uint64(155),
		uint64(96),
		map[string]any{"answer": plist.UID(7), "$class": plist.UID(8)},
		uint64(4),
		dataClass,
		map[string]any{"answer": plist.UID(7), "$class": plist.UID(8)},
		map[string]any{"answer": plist.UID(7), "context": plist.UID(11), "$class": plist.UID(8)},
		map[string]any{
			"NS.keys": []any{plist.UID(12)}, "NS.objects": []any{plist.UID(13)},
			"$class": plist.UID(14),
		},
		"OS_ELIGIBILITY_CONTEXT_LINWOOD_AVAILABILITY",
		uint64(2),
		dictClass,
		rootClass,
	}
	doc := map[string]any{
		"$version":  100000,
		"$archiver": "NSKeyedArchiver",
		"$top":      map[string]any{"root": plist.UID(1)},
		"$objects":  objs,
	}
	return plist.Marshal(doc, plist.BinaryFormat)
}

func writeEligibilityOverride(dir string) error {
	raw, err := eligibilityOverrideArchive()
	if err != nil {
		return err
	}
	path := filepath.Join(dir, eligibilityOverrides)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(path, raw)
}

func seedEligibilityOverrides(root string) error {
	base := filepath.Join(root, "private/var/containers/Data/System")
	matches, err := filepath.Glob(filepath.Join(base, "*", mcmMetadataFile))
	if err != nil {
		return err
	}
	wrote := false
	for _, metaPath := range matches {
		raw, err := os.ReadFile(metaPath)
		if err != nil {
			continue
		}
		var meta map[string]any
		if _, err := plist.Unmarshal(raw, &meta); err != nil {
			continue
		}
		if id, _ := meta["MCMMetadataIdentifier"].(string); id != "com.apple.eligibilityd" {
			continue
		}
		if err := writeEligibilityOverride(filepath.Dir(metaPath)); err != nil {
			return err
		}
		wrote = true
	}
	if wrote {
		return nil
	}
	// A fresh root has not run eligibilityd yet. Seed a class-12 system data container
	// with a stable UUID; containermanagerd accepts it when it scans the System directory.
	const uuid = "E117D3C0-5C72-4B3A-9E05-2F0D8B1C7A42"
	dir := filepath.Join(base, uuid)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	meta := map[string]any{
		"MCMMetadataContentClass": 12,
		"MCMMetadataCreator":      "com.apple.containermanagerd",
		"MCMMetadataIdentifier":   "com.apple.eligibilityd",
		"MCMMetadataInfo":         map[string]any{},
		"MCMMetadataOwnership": map[string]any{
			"gid": 0, "mode": "u+rwx", "uid": 0, "version": 1,
		},
		"MCMMetadataSchemaVersion": 1,
		"MCMMetadataUUID":          uuid,
		"MCMMetadataVersion":       11,
	}
	raw, err := plist.Marshal(meta, plist.BinaryFormat)
	if err != nil {
		return err
	}
	if err := writeFileAtomic(filepath.Join(dir, mcmMetadataFile), raw); err != nil {
		return err
	}
	return writeEligibilityOverride(dir)
}

func seedEligibilityFallback(root string) error {
	doc := map[string]any{
		"OS_ELIGIBILITY_DOMAIN_GREYMATTER": map[string]any{
			"os_eligibility_answer_t":        uint64(4),
			"os_eligibility_answer_source_t": uint64(2),
		},
		"OS_ELIGIBILITY_DOMAIN_SIRI_MODE": map[string]any{
			"os_eligibility_answer_t":        uint64(4),
			"os_eligibility_answer_source_t": uint64(2),
		},
		"OS_ELIGIBILITY_DOMAIN_AMERICIUM": map[string]any{
			"os_eligibility_answer_t":        uint64(4),
			"os_eligibility_answer_source_t": uint64(2),
			"context": map[string]any{
				"OS_ELIGIBILITY_CONTEXT_LINWOOD_AVAILABILITY": uint64(2),
			},
		},
	}
	raw, err := plist.Marshal(doc, plist.BinaryFormat)
	if err != nil {
		return err
	}
	for _, rel := range []string{
		"private/var/db/os_eligibility/eligibility.plist",
		"private/var/db/eligibilityd/eligibility.plist",
	} {
		path := filepath.Join(root, rel)
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			return err
		}
		if err := writeFileAtomic(path, raw); err != nil {
			return err
		}
	}
	return nil
}
