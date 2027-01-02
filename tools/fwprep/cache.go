// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io/fs"
	"math"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
)

// The shared cache, prepared for a host that maps it itself. ikernel maps the cache at its
// unslid base (slide 0) and runs arm64e code with the pointer-authentication keys off, so a
// signed pointer is the plain pointer. This does once, in place, what the kernel and dyld
// would do at every boot:
//
//   - applies slide info v5 with slide 0: every chained rebase becomes the raw pointer
//     (regular: value_add + offset | high8 << 56; auth: value_add + offset, no signature);
//   - rewrites `mrs xN, tpidrro_el0` to `mov xN, x18` in executable mappings (Linux keeps
//     TPIDRRO_EL0 at zero; ikernel keeps the guest's thread pointer in x18, which Apple's
//     ABI leaves to the platform). Keep the original instruction sites for ikernel,
//     which can read the current thread's TSD even when the caller uses x18;
//   - rewrites the address-authentication instructions to their plain forms, and LDAPR to
//     LDAR for a host without RCpc (rewriteCode);
//   - and makes the code patches below.
//
// The rebases are not idempotent: a file is prepared once, from the firmware's own.

const (
	pageAttrNoRebase = 0xFFFF
	mrsTpidrroMask   = 0xFFFFFFE0
	mrsTpidrro       = 0xD53BD060
	movFromX18       = 0xAA1203E0
)

type codePatch struct {
	padCPU      bool   // CPU overlay target verified on the pad as well as the phone
	cpuSubcache string // when set, validate here and apply privately on the CPU only
	cpuApp      bool   // gate on the app's Metal device, not the window server's
	always      bool   // apply privately on iOS with or without a GPU (alwaysFile), with cpuSubcache
	withGPU     bool   // applied with a GPU too: not recorded in the GPU restore file
	phone       bool   // only on the known phone cache, plus the known pad if alsoPad
	alsoPad     bool   // the same target verified in padCacheUUID
	camera      bool   // generated from the camera inventory: transitions are kept in its state file
	unpatch     bool   // restore the firmware's own words (an override the inventory no longer has)
	addr        uint64
	expect      []uint32
	words       []uint32
	previous    []uint32 // an earlier generated form, accepted instead of the sum's original bytes
	original    []uint32 // the firmware's own words, proven by the GPU restore file (legacy roots)
	sum         string   // the SHA-256, in hex, of the bytes that words replaces
}

func branch(from, to uint64) uint32 { return 0x14000000 | uint32(((to-from)>>2)&0x3FFFFFF) }

// cbz64 is `cbz xN, to` at from (to within 1 MiB).
func cbz64(from uint64, n uint32, to uint64) uint32 {
	return 0xB4000000 | uint32(((to-from)>>2)&0x7FFFF)<<5 | n&0x1F
}

func adrpAdd(pc uint64, r uint32, addr uint64) (uint32, uint32) {
	d := uint32((addr >> 12) - (pc >> 12))
	return 0x90000000 | (d&3)<<29 | ((d>>2)&0x7ffff)<<5 | r,
		0x91000000 | uint32(addr&4095)<<10 | r<<5 | r
}

// Code patches, by unslid address (a patch already made is left; expect, where given, is
// what must be there otherwise, and so is what sum is of: the way to check the firmware's
// instructions without having them here). New ones go here; `fwprep cache -patch-only` adds them to
// a prepared cache.
var codePatches = []codePatch{
	// QuartzCore: no Metal device exists, so the window server composites in software.
	// CA::WindowServer::AccelServer::renderer() becomes a jump to Server::sw_renderer()
	// (the CPU renderer every server carries); render_update/render_surface take whatever
	// renderer() returns. (Where the GPU's host runs, ikernel undoes this at load:
	// kernel/loader.cpp.)
	{addr: 0x184301BB4, expect: []uint32{0xD503237F}, words: []uint32{branch(0x184301BB4, 0x1846713D8)}},
	// QuartzCore query_displays starts a five-second retry budget before
	// the first synchronous CASGetDisplays. At boot that call alone took
	// 30.6 s on a Pixel 6 and returned 0xfb294002 (server not ready).
	// chronod aborted before its first retry (#1847). Give the existing
	// retry loop 40 s: add x21, x19, x0, lsl #3 (start + 8 * five seconds).
	// The retry interval, success path and permanent errors stay the same.
	{addr: 0x1843D6800, sum: "8b3b581f56412ca9ec38b6012a149fedef4e60d9e607670a29d4c888a4babdca", words: []uint32{0x8B000E75}},
	// CAMetalContextCreate() waits 30 s for an IOAcceleratorES service: return NULL at once.
	{addr: 0x1846BA540, words: []uint32{0xD2800000, 0xD65F03C0}},
	// PencilKit: +[PKMetalResourceHandler sharedResourceHandlerWithDevice:] makes a handler
	// even for a nil device, and the handler's block then builds its compute pipelines from
	// functions a nil device never made: Metal aborts on "computeFunction must not be nil".
	// Without a GPU that is every app that shows PencilKit's canvas: opening a picture in
	// Files (Preview's markup) ends the app. The method is objc_direct: callers bl to it
	// with no selector, so x0 is the class and x1 the device (it retains x1, then
	// objc_opt_self's x0). Its pacibsp (a no-op with the keys off) becomes
	// cbz x1 to -[PKSelectionView editingInteractionConfiguration], whose body is
	// mov x0, #0; ret: no device, no handler. A device goes on as before, so where the GPU's
	// host runs nothing is put back.
	{addr: 0x1CADFADFC, expect: []uint32{0xD503237F}, words: []uint32{cbz64(0x1CADFADFC, 1, 0x1CAE33654)}},
	// CA::OGL::Context::push_surface asserts (ogl-context.cpp:1309) on a surface missing from
	// the context's lists; the software context's IOSurface wrapper never adds its surface
	// (the Metal one does), which ends backboardd at the app-to-home zoom. The not-found
	// branch adds it instead (mov x0, x21; mov x1, x20; bl Context::add_surface; b found).
	// Harmless where Metal runs: only a surface that used to assert goes this way.
	{addr: 0x18434F8C4, sum: "f783863af5fa4cb48aa0e3fcba49ef2d8018c10b258a43a90c3eccf467d8e7c6",
		words: []uint32{0xAA1503E0, 0xAA1403E1, 0x9402997F, branch(0x18434F8D0, 0x18434F8FC)}},
	// NeutrinoCore: -[NUDevice_iOS _newRendererWithOptions:error:] asserts "Software renderer
	// is unsupported" without a Metal device (SBRendererService: black wallpaper; widget
	// renderers). Its failing branch returns [[NUSoftwareRenderer alloc] initWithOptions:]
	// instead (a NURenderer over a software_renderer CIContext): adrp/ldr the class from the
	// superref at 0x1E16A4FF0, bl objc_alloc, mov x2, x19, bl initWithOptions:, b to the
	// Metal branch's tail.
	{addr: 0x1BFA6F470, sum: "ce774756cd4460c0715aaca6b741e78a0cf8531e26db1b27cf893ed8ec1a56c6",
		words: []uint32{0xB010E1A8, 0xF947F900, 0x941A8FDA, 0xAA1303E2, 0x94173010, branch(0x1BFA6F484, 0x1BFA6F44C)}},
	// CoreImage: -[CIContext initWithOptions:] without a Metal device falls back to the GL
	// context (nil on iOS 27): make it the CPU one (CI::SWContext) instead, and drop the nil
	// exit for "GLES 3 but no Metal".
	{addr: 0x1A59AD2A8, sum: "ea1794906f8138adfa4c443d8d0d618e1c5f49a2cbbfbe613433a9ff0e4beca6",
		words: []uint32{0x949AE3BA}}, // bl internalSWContextWithOptions:
	{addr: 0x1A59AD100, sum: "e6e0c83a03401f664e9075aeed341daf28fddc1292b8a5d2bb47827196dc7c65",
		words: []uint32{0xD503201F}}, // tbz -> nop
	// QuartzCore: what the window server tells the apps of its display. Bit 3 of its flags is
	// "extended colours", and CADisplay makes the gamut of it that UIKit's traits give: P3, or
	// sRGB. With the 8-bit framebuffer asked for (CAEnableDeepFramebuffer, data.go) the bit is
	// off, as it also chooses the framebuffer's format. But the display has the gamut
	// (HasExtendedColorDisplay; an iPad's too, whose cache has this QuartzCore at the same
	// addresses), and the firmware's pictures are thinned for it: 4,352 in 138 of iOS 27.2.1's
	// catalogues are there for P3 alone, and an app that asks for sRGB gets nil. Journal ends on
	// that as it opens. So the copy that is sent has the bit, and the server's own stays:
	// ldr x9, [x8, #688] (this word and the next in one); orr x9, x9, #8;
	// str x9, [x20, #8856]; nop.
	{addr: 0x1843DA054, sum: "8714623e3f17da9f3d6fa1091a8f07e2f3e8afef6ea551aee478ea6ac0fe2ecb",
		words: []uint32{0xF9415909, 0xB27D0129, 0xF9114E89, 0xD503201F}},
	// WebCore PlatformCALayer::contentsFormatForLayer: request standard
	// contents (mov w0, #1) for the software window server. With a P3 display
	// the web process otherwise paints b3a8 and w30r tiles that the software
	// compositor leaves blank even though links on the page work. Keep the
	// display gamut for UIKit assets and the GPU compositor's formats.
	{addr: 0x1A0687AC4, cpuSubcache: ".09", padCPU: true, sum: "3d086ff82ea1aca123d2ffba7a39a3b1fc80e502cc87552cc678999a2c44e7ec",
		words: []uint32{0x52800020}},
	// QuartzCore (24B156, software compositor): keep the P3 display gamut above for UIKit
	// asset lookup, but avoid 16-bit half-float (RGBAh) and 10-bit XR layer backing stores
	// and float CGImage uploads when backboardd composites in software. The software
	// compositor decodes RGBAh per pixel in scalar C++ (~17% of backboardd CPU) and
	// outputs to an 8-bit framebuffer anyway. GPU boots never load idroid-cpu.
	// - -[CALayer setContentsFormat:] and -[CAContext setContentsFormat:]: map RGBAh (1)
	//   and RGBA10XR (2) to RGBA8 (0); keep A8, Gray8, and Automatic.
	{addr: 0x1843BA9B8, cpuSubcache: ".01", sum: "2c8870d72f1e0a0cf3d194f6fa218f26f0f9a0ae77a8a335efc7aa752e52c153",
		words: []uint32{0x52800005}},
	{addr: 0x1843BA9D4, cpuSubcache: ".01", sum: "147a04645f5a40bf4d5a84eebf022aa160ae1c5b325c7a1ef69493c6a130983a",
		words: []uint32{0x52800005}},
	{addr: 0x1846BCAD0, cpuSubcache: ".01", sum: "13aceca952f6f4e04032aff97fae374cadec753577c92bdbefabfd9faf545c24",
		words: []uint32{0x52800014}},
	{addr: 0x1846BCAEC, cpuSubcache: ".01", sum: "5a7693a0a597a8865b91806a3d6315e532018f70d18673d358bd13284013856f",
		words: []uint32{0x52800014}},
	// - CABackingStoreUpdate_ (Automatic format): select 8-bit ARGB8 (1) / opaque XRGB8 (3)
	//   instead of RGBA16/RGBAh/RGBA10XR when wide/deep colors are drawn, while keeping
	//   A8/Gray8/LA8 monochrome downgrades intact.
	{addr: 0x1843BB1F0, cpuSubcache: ".01", sum: "9aced62970cf0b22c407ffc3d7d3d7cae3dc9a7f33e212cb786b86f782c2fc29",
		words: []uint32{0x52800028, 0x52800029}},
	{addr: 0x1843BB2DC, cpuSubcache: ".01", sum: "48b2df7daa105fb300e957e3fc7ad60dd28e690cc64f62c7eac85f95f36a4ab5",
		words: []uint32{0x52800029}},
	{addr: 0x1843BB2F0, cpuSubcache: ".01", sum: "c310696d87da492876d669b9837d4c6e29cdea31cd83fae21050e7500549db2c",
		words: []uint32{0x52800028, 0x52800069}},
	// - CA::Render image upload: reject float formats (RGBAh/RGBAf/RGBXh/RGBAf32) from the
	//   direct-copy mask and blockset component mapper so they fall back once to
	//   create_image_by_rendering, which takes its 8-bit ARGB8/XRGB8 path (where the
	//   bitmap context helper already converts extended color spaces to standard RGB).
	{addr: 0x1843B5CA4, cpuSubcache: ".01", sum: "df7b8a9d1e3939df8e4d3d042a6c0b55b2066f213c11dff5a87192d24b538a10",
		words: []uint32{0xD293E5E8, 0xF2AFFFA8}},
	{addr: 0x18446CD48, cpuSubcache: ".01", sum: "9c0bf977d029fcc97581d7f19e0fcce16ec55d24d4bb4905dacc55224adcb7cd",
		words: []uint32{0x1A88C120}},
	{addr: 0x184407E84, cpuSubcache: ".01", sum: "c77d194655edf3b9173ac47e74a520696b69bb54a0dc9f54d435d1a3eefa5983",
		words: []uint32{0x14000014}},
	// PosterBoard on iPhone 24B156 (#4387). In
	// _accessQueue_configureFileSystemForNewContents:atPath:error: the temporary
	// path's contentsURL can be nil. Passing that to
	// pf_posterPathInstanceURLForVersionsURL:version: aborts the whole process.
	// Take the existing directory creation failure path (error -3328, no
	// underlying error) instead. Its cleanup releases the instance URL and
	// directory error, so initialize both slots alongside the path and identity.
	// Selectors and class reference from the phone cache's Objective-C metadata.
	{addr: 0x222CE8D14, phone: true, sum: "ba7ef13376bccb3cffc875ad6f3ca93a1961eb9d58191c47644edea30b60e4fd",
		words: []uint32{0xA90403FF}}, // stp xzr, x0, [sp, #64]
	// Read identity.version while identity is still in x0. Save it across the
	// contentsURL getter in x20, deferring the class load to make room for cbz.
	{addr: 0x222CE8D5C, phone: true, sum: "6cb1199c087fd67b398df7d1a01dc09e044374d3fac276f288a05f135982fc0e",
		words: []uint32{0xA90303FF, branch(0x222CE8D60, 0x228017650) | 0x80000000, 0xAA0003F4}},
	{addr: 0x222CE8D74, phone: true, sum: "4016c19e20f56c5571faea667b17d63589fd470b059861d2f56b9a815c1b288f",
		words: posterInstanceURL()},
	// PosterBoard _imageForView: builds CARenderer options with a Metal command
	// queue. Without a device that queue is nil and NSDictionary raises (#1343).
	{addr: posterPC, cpuSubcache: ".36", sum: "b0231dcf2ed0a506533eed70b809c2644cbfa6f3719e1a3270c6dd7bf5f69915",
		words: posterSnapshot()},
	// _FBSSnapshot: request standard gamut (mov w2, #0 for
	// kCASnapshotFormatWideGamut), which it does not where the display has P3 (above). Neither
	// the software window server nor the GPU's gives a wide picture: the two-plane surface
	// ('b3a8') is left transparent, and PosterBoard keeps that as a wallpaper's preview. The
	// framebuffer has 8 bits a colour in any case.
	{addr: 0x1A88B49DC, phone: true, alsoPad: true, sum: "1e30ca8f9b771c2ac76d416391fe1abe6face628dbea9e76339411707d7e1252",
		words: []uint32{0x52800002}},
	// +[PUIImageOnDiskFormat defaultFormat]: use the framework's png
	// format. The software compositor cannot display ASTC snapshots.
	{addr: 0x1B409055C, cpuSubcache: ".13", sum: "bcd421e838a0c4da10dfe6fbc5722e0402ce81a3eac35dee0ded37210d008096",
		words: []uint32{branch(0x1B409055C, 0x1B40E8F5C)}},
	// PRSCodableImage: use UTTypePNG instead of UTTypeHEIC for a new bitmap.
	// HEVC encoding fails with -12782, leaving Settings with no image to decode: "Unable to
	// Save Wallpaper" from a photo, GPU or not. Same target in the iPad's cache.
	// adrp/add x8, UTTypePNG (0x1E0BDCCE0), before the existing load.
	{addr: 0x1C60B3DC0, cpuSubcache: ".17", always: true, padCPU: true, sum: "4eef8fc7e52ca4aff89ea1862559cc88a4908aee046a2c448b11deb7391ecec6",
		words: []uint32{0xB00D5948, 0x91338108}},
	// +[PFParallaxAssetResource saveImage:toURL:error:] (PhotosFormats): a poster made from a photo
	// archives its proxy image as HEIC, and HEVC encoding fails with -12782 here: "Unable to Save
	// Wallpaper". The function takes the HEIC type identifier from the framework's table of
	// constants and then uses it; the two words write the page and the offset of UTTypePNG
	// (0x1E0BDCCE0) into the same register in its place. The reader,
	// +newImageWithContentsOfURL:error:, makes its image source without a type. Same bytes in
	// the iPad's cache.
	{addr: 0x1B41A920C, cpuSubcache: ".13", always: true, padCPU: true, sum: "39e9f2c633039210f1a9ed75fe9b8232433a482b26be3fbf11b42dedd3c7b2a8",
		words: []uint32{0xF0165188, 0x91338108}},
	// PFFigEncodeCVPixelBufferToData and ...ToURL (PhotosFormats): the layer stack's matte and
	// background are encoded as HEIF with the 'hvc1' codec, which fails here (-12782, "Failed to
	// write layer stack"). Take the 'jpeg' codec constant (0x1E5AEA7A0, the one
	// PFFigJPEGDataFromImage uses) in place of 'hvc1' (0x1E5AEA800): add x8, x8, #0x7a0.
	{addr: 0x1B41B2820, cpuSubcache: ".13", always: true, padCPU: true, sum: "1239d82441fbff8dac609ced4f401f6f5aba694f4442a062fb46c0ca8a689db0",
		words: []uint32{0x911E8108}},
	{addr: 0x1B41B2640, cpuSubcache: ".13", always: true, padCPU: true, sum: "1239d82441fbff8dac609ced4f401f6f5aba694f4442a062fb46c0ca8a689db0",
		words: []uint32{0x911E8108}},
	// AVIOKitOutputSettingsAssistantVideoEncoderCapabilities on iPhone 24B156:
	// averageNonDroppableFrameIntervalIsSupportedByDefaultEncoderForVideoCodec:
	// assumes any H.264 encoder supports temporal layers. The software encoder
	// rejects AverageNonDroppableFrameRate, so AVAssetWriterInput throws on
	// AVOutputSettingsAssistant's own 60 fps preset (#4572). Report NO here
	// (mov w0, #0; ret) to omit that hint and keep ExpectedFrameRate intact.
	{addr: 0x19692D6E4, phone: true, sum: "25bf99d71a3670d53ce414cec458f5dca0d00305cfa6694de97b6d7f359001e5",
		words: []uint32{0x52800000, 0xD65F03C0}},
	// H264SW (24B156): a non-reference B picture can repeat the preceding reference's
	// frame_num in some streams. With gaps enabled, treating that as a full wrap fills
	// the reference list with missing pictures and turns subsequent frames green (#2139).
	// H.264 8.2.5.2 excludes both PrevRefFrameNum and its modular successor. For frames,
	// branch to the field path's equality check before the common successor check
	// (cbz w8, 0x2460E7C54). Genuine gaps still take the usual path.
	{addr: 0x2460E7C48, cpuSubcache: ".44", always: true, sum: "9b8402508b5fcaa482a2300aacc7bbe77762bd698de8c86b7de0ea0d67b7511c",
		words: []uint32{0x34000068}},
	// WeatherUI: WeatherConditionBackgroundModel.canShowAnimatedBackground
	// takes its disabled path. Weather keeps the gradient instead of submitting
	// a VFXLoadRequest. Removal requests still reach executeRequests: after
	// clearing pendingRequests, release the batch as for an empty queue.
	{addr: 0x204EF2CE0, cpuSubcache: ".28", cpuApp: true, sum: "c693e1a59039b59acf290d351674b8d49d6a2a0bd8383f90ef41b2c1e19295e6",
		words: []uint32{branch(0x204EF2CE0, 0x204EF2CF8)}},
	{addr: 0x204EB8A9C, cpuSubcache: ".28", cpuApp: true, sum: "6d2dac4a3f443bf3f00716095fc9b3f727c4d05a7c23a3dc9fb19eed7c73f78e",
		words: []uint32{branch(0x204EB8A9C, 0x204EB9110)}},
	// Even with no animation, Weather calls WeatherConditionBackgroundManager
	// pause at launch. Both play and pause force its lazy VFXScene, whose
	// ShaderCache passes the nil default Metal device to swift_getObjectType
	// (#1911). Use MicaBackgroundAnimation's non-VFX play. For pause, finish
	// synchronously: call the optional completion in x21 with its Swift
	// context (x19) in x20, then take the manager's usual return path.
	{addr: 0x2051E8F9C, cpuSubcache: ".28", cpuApp: true, sum: "b5b2271f7ac63bb3e8bda7bd86321f8f47e1f11565615786cc0eff39933d40fb",
		words: []uint32{branch(0x2051E8F9C, 0x2051EC290)}},
	{addr: 0x2051E9018, cpuSubcache: ".28", cpuApp: true, sum: "a20231b72d9e2596f8afb88225d3536fefd9c5d03073462ebd9d91c488213c55",
		words: []uint32{cbz64(0x2051E9018, 21, 0x2051E9050), 0xAA1303F4, 0xD63F02A0, branch(0x2051E9024, 0x2051E9050)}},
	// ChronoServices IconStore: HEVC encoding fails with -12782, leaving
	// chronod with empty temporary files to discard on every boot. Take
	// the PNG case for both the cache URL and the ImageIO destination.
	{addr: 0x18BFF7CAC, phone: true, sum: "149d00acb1a8ab810e3dc36ee798d2d806179a6107fb48c3524cada2f352decd",
		words: []uint32{branch(0x18BFF7CAC, 0x18BFF7D00)}},
	{addr: 0x18C07A738, phone: true, sum: "081d2d7226185a2c2cae462a82d5197c19ab6977f7db695a0c81d46897c05a09",
		words: []uint32{branch(0x18C07A738, 0x18C07A774)}},
	// SpringBoard (24B156): SBCreateSnapshotBelowWindowWithOptions puts
	// window.screen.displayConfiguration.name in its options. If there's no
	// name, the dictionary raises during the switcher's crossfade (#1811).
	// Return no image, as on buffer allocation failure, rather than guessing
	// which display to capture. The two sites are in the same subcache, so
	// applyCodePatches checks both before changing either.
	// Pair the stores of the first two keys and values (fp = sp + 0x3b0).
	// Load the display name and origin X keys from the same page in x11
	// and store them together, freeing four words after the name lookup.
	{addr: 0x227045778, phone: true, sum: "10c5a6548d1cbed0baaabd082601433c29beefa4e181d83cc31d2b08ef050d87",
		words: []uint32{0xA925ABA8, 0xA928DBA9, 0xF02087EB, 0xF945E16C,
			0xF946156D, 0xF940018C, 0xF94001AD, 0xA926B7AC}},
	// cbnz x25, continue; release the display configuration in x23,
	// clear x23 (the result) and join the tail that releases the surface in x22.
	{addr: 0x2270457B8, phone: true, sum: "e26ea49c68fc940479701a30b6461dce4be53b016e1445afb0df5e47c2106f55",
		words: []uint32{0xB5000099, branch(0x2270457BC, 0x22813F3C0) | 0x80000000,
			0xAA1F03F7, branch(0x2270457C4, 0x227045888)}},
	// SpringBoardHome's App Library normally uses Spotlight, whose
	// indexers are disabled in launchd.go. In _setupLibrary load the
	// SBHIconLibraryPredicateQueryEngine class from the 24B156 ObjC
	// class list (0x1E181BD08) to search the icon model locally.
	{addr: 0x1C5B15168, phone: true, sum: "b0c79a243ffeb5d6ee97e482931b92dfe3b5e0f526decef9d8d7066d70e32da5",
		words: []uint32{0xD00DE828, 0xF9468500}},
	{addr: layeredIconPC, phone: true, sum: "cbd3a71db7e0779fa7444a14bd29b2471c807d579adf0220b5f9013ff69ca85d",
		words: layeredIconCache()},
	// CMCapture (24B156): cameracaptured unconditionally calls FigCapturePreloadShaders on
	// startup, whose background block invokes PrewarmThreadSafeSBPs to dlopen Apple-ISP
	// VideoProcessor bundles (VIS, NRF, SDOF, Disparity, SmartStyle, CMImaging) and compile
	// thousands of unused compute pipelines through gpu-host during boot. Skip the call
	// (nop) while keeping the rest of the block so sDeferredShaderCacheCopySemaphore and
	// gShaderPreloadingCompleted still finish cleanly; shaders Camera2 actually uses compile
	// lazily when Camera opens.
	{addr: 0x1B0929CE8, phone: true, sum: "0c5825e6a2d28ff5a0950f788d54e955d6352bf5541c68fdc7a337a6100639c0",
		words: []uint32{0xD503201F}},
	// AirPlaySupport (24B156): AirPlay's real-time audio connection always registers with
	// rtPTPClockServer, which makes a CM8021ASClock on its first client. That needs the
	// kernel's IOTimeSync gPTP services, which ikernel does not have, so audio to a HomePod
	// never starts (-16060), even with forceAirPlay2NTP (airplay.go) timing the session
	// over NTP. Run the server on host time instead. In
	// rtPTPClockServer_registerClientInternal, server->clock (x20 + 0x10) becomes
	// CFRetain(CMClockGetHostTimeClock()) with no error: bl the stubs at 0x2300DDD40 and
	// 0x2300DD6D0, str x0, [x20, #0x10], mov w0, #0, then nop over the old call and its
	// error branch.
	{addr: 0x229366CC8, phone: true, sum: "317b8e10c436d1fbeeac46a1cafd61454a2065094bf7358c18f8dcdd6e0f1fcc",
		words: []uint32{branch(0x229366CC8, 0x2300DDD40) | 0x80000000, branch(0x229366CCC, 0x2300DD6D0) | 0x80000000,
			0xF9000A80, 0x52800000, 0xD503201F, 0xD503201F}},
	// Its snapshot (sub_229366A88) maps host time h and h + 1 s through
	// CM8021ASClockGetClockTimeForHostTime, which gives kCMTimeInvalid for any other clock.
	// Make both CMTimeMaximum(h, h) (the stub at 0x2300DE040, x0 = x1 = sp + 0x40): PTP time
	// is host time at rate 1. The grandmaster outputs stay zero and equal, so its retry loop
	// ends.
	{addr: 0x229366B18, phone: true, sum: "91022e14e8c56f352a3a5ba7648def667b8febcce5b0d53e3f737029dabafc4e",
		words: []uint32{0x910103E0}}, // add x0, sp, #0x40
	{addr: 0x229366B38, phone: true, sum: "7ea2dcc43a918c6b5740cb8103c81f68b8f4d4a588f63c84371eb715408678a9",
		words: []uint32{branch(0x229366B38, 0x2300DE040) | 0x80000000, 0x910103E0}},
	{addr: 0x229366B5C, phone: true, sum: "27b44ae046e4fe6856c456d0d2b573ccbbb3e71ba58c0e4327f5a2fbd26ac7d3",
		words: []uint32{branch(0x229366B5C, 0x2300DE040) | 0x80000000}},
	// CameraUI (24B156): three of the 4K video capability getters ask NO, so a profile or
	// preparation without a real 4K stream offers no 4K. The fourth, 4K30, follows the camera
	// inventory (camera4kPatches), as does the format menu's 4K/60 filter.
	// Each getter opens with the same two instructions, so the four share one sum.
	{addr: 0x1BF3CA980, phone: true, sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
		words: []uint32{0x52800000, 0xD65F03C0}}, // is4k24VideoSupportedForDevice:
	{addr: 0x1BF3CABD8, phone: true, sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
		words: []uint32{0x52800000, 0xD65F03C0}}, // is4k60VideoSupportedForDevice:
	{addr: 0x1BF3CACE0, phone: true, sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
		words: []uint32{0x52800000, 0xD65F03C0}}, // is4K120VideoSupportedForDevice:
	// VideoProcessing (24B156): for the usages of a video stream, the screen sent to an AirPlay
	// receiver's among them, a compression session takes HEVC to its own rate control. That
	// needs statistics of each frame that only Apple's encoder gives and fails every frame
	// without them (-12902). Take HEVC the way the other usages go, with the frames as the
	// encoder makes them: the phone's hardware encoder keeps to the rate itself
	// (guest/airplay). Without Apple's hardware neither way has another encoder.
	{addr: 0x22C7A5298, phone: true, sum: "5a376905b758f6550042c329a2377c53b247fdc62698ea494096e2a706df4359",
		words: []uint32{branch(0x22C7A5298, 0x22C7A5314)}},
	// SpringBoard: apps fill a screen of a size no iPhone has (fullScreenApps).
	{addr: fullScreenPC, phone: true, sum: "7dd1a1ecdefa542f95b57739ec0c4ff80484e6ac6420cb9f3661f1f22c81fe0f", words: fullScreenApps()},
	// Vision (24B156): VNGenerateInstanceMaskDetector advertises only the Neural
	// Engine for the foreground mask (#3703). Android has no ANE. Have this
	// detector ask VNComputeDeviceUtilities for allCPUComputeDevices instead.
	// Vision then sets up the model for the CPU, including its resize kernels.
	// Forcing just the Espresso engine later fails during upsampling.
	{addr: 0x1A5F10D10, phone: true, sum: "d03414dba7970e7ba2c1f5520768ee55f916496a57c2b2baeaf3aa2f2b51cbe6",
		words: []uint32{branch(0x1A5F10D10, 0x1A5EA3D14) | 0x80000000}},
	// FileProviderDaemon (24B156): with an Apple Account signed in, iCloud Drive's domain cannot
	// start: FileProvider wants a volume with write generation counts, which ikernel does not
	// have and so does not advertise, and gives up with ENODEV. fileproviderd then loads the
	// domain anew, "unable to start". -[FPDDomain shouldDisconnectWithStartupError] says whether
	// it gets the backend that does nothing; it knows a full disk and two errors of FileProvider's
	// own, and for any other the domain is started again, fails again, and so on some 18 times a
	// second (a whole CPU, for as long as iOS runs). Have it say yes to the others too: its cbz
	// for a domain that is not being migrated goes to the mov w0, #1 before the epilogue and not
	// past it. The domain stays off until fileproviderd next starts, which tries it once. One
	// that starts is never asked.
	{addr: 0x1D89DFA94, phone: true, sum: "374e02cecb3dbb63f0d12ee1f8dcdee3cb950884bd9b75a5f0db587f2cbc8ecf",
		words: []uint32{cbz64(0x1D89DFA94, 0, 0x1D89DFA6C)}},
}

// 24C101 on iPhone14,7. Select only by the main cache UUID. Addresses were
// checked against the public and local symbols, Objective-C metadata, call
// destinations, register use and word hashes in this model's SystemOS image.
// Only the two CPU-only compositor changes move out of the shared file.
// GPU processes therefore do not need original instructions from this build.
const phone273CacheUUID = "00bb624729363b1ca0fabf6603316ee8"

func phone273CodePatches() []codePatch {
	loadRef := func(pc, target uint64, base, reg uint32) (uint32, uint32) {
		page, _ := adrpAdd(pc, base, target)
		return page, 0xF9400000 | uint32((target&4095)/8)<<10 | base<<5 | reg
	}
	nuPage, nuClass := loadRef(0x1C0B14120, 0x1E16A2098, 8, 0)
	keyPage, displayKey := loadRef(0x22A90DF8C, 0x26811D3A0, 11, 12)
	_, originKey := loadRef(0x22A90DF8C, 0x26811D420, 11, 13)
	queryPage, queryClass := loadRef(0x1C6F09A0C, 0x1E181A930, 8, 0)
	loadPNG := func(pc uint64) []uint32 {
		page, off := adrpAdd(pc, 8, 0x1E0BB8990)
		return []uint32{page, off}
	}
	return []codePatch{
		// QuartzCore software compositor. Leave both Metal entry points intact on disk.
		{addr: 0x18433CDC4, cpuSubcache: ".01", sum: "b5b2271f7ac63bb3e8bda7bd86321f8f47e1f11565615786cc0eff39933d40fb",
			words: []uint32{branch(0x18433CDC4, 0x1846AE5C4)}},
		// QuartzCore display retry budget.
		{addr: 0x184411A18, sum: "8b3b581f56412ca9ec38b6012a149fedef4e60d9e607670a29d4c888a4babdca",
			words: []uint32{0x8B000E75}},
		{addr: 0x1846FA02C, cpuSubcache: ".01", sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
			words: []uint32{0xD2800000, 0xD65F03C0}},
		// PencilKit without a Metal device.
		{addr: 0x1CC538FDC, sum: "b5b2271f7ac63bb3e8bda7bd86321f8f47e1f11565615786cc0eff39933d40fb",
			words: []uint32{cbz64(0x1CC538FDC, 1, 0x1CC571B94)}},
		// QuartzCore surface tracking.
		{addr: 0x18438ABD0, sum: "072d8bf104fb7a973824ad98a1297d36b92f4776f6044efeddc81dfea68dd40d",
			words: []uint32{0xAA1503E0, 0xAA1403E1, branch(0x18438ABD8, 0x18443111C) | 0x80000000, branch(0x18438ABDC, 0x18438AC08)}},
		// NeutrinoCore software renderer. The class superref and both call stubs moved.
		{addr: 0x1C0B14120, sum: "75e60decce9b02cf5477f36eab08c8eeb6a93272ed691de0503035b5bf2801d7",
			words: []uint32{nuPage, nuClass, branch(0x1C0B14128, 0x1C814F1C0) | 0x80000000, 0xAA1303E2, branch(0x1C0B14130, 0x1C801CCB0) | 0x80000000, branch(0x1C0B14134, 0x1C0B140FC)}},
		// CoreImage software fallback.
		{addr: 0x1A5DD7D6C, sum: "4c0d54625dce1aea8415f5130841cfedf77f40b634e83484e881b3f891b9c434",
			words: []uint32{branch(0x1A5DD7D6C, 0x1A808C1E0) | 0x80000000}},
		{addr: 0x1A5DD7BC4, sum: "e6e0c83a03401f664e9075aeed341daf28fddc1292b8a5d2bb47827196dc7c65",
			words: []uint32{0xD503201F}},
		// QuartzCore display gamut.
		{addr: 0x18441526C, sum: "8714623e3f17da9f3d6fa1091a8f07e2f3e8afef6ea551aee478ea6ac0fe2ecb",
			words: []uint32{0xF9415909, 0xB27D0129, 0xF9114E89, 0xD503201F}},
		// WebCore standard contents on a software compositor.
		{addr: 0x1A0678BDC, cpuSubcache: ".09", sum: "3d086ff82ea1aca123d2ffba7a39a3b1fc80e502cc87552cc678999a2c44e7ec",
			words: []uint32{0x52800020}},
		// QuartzCore CPU layer and backing store formats.
		{addr: 0x1843F61DC, cpuSubcache: ".01", sum: "2c8870d72f1e0a0cf3d194f6fa218f26f0f9a0ae77a8a335efc7aa752e52c153",
			words: []uint32{0x52800005}},
		{addr: 0x1843F61F8, cpuSubcache: ".01", sum: "147a04645f5a40bf4d5a84eebf022aa160ae1c5b325c7a1ef69493c6a130983a",
			words: []uint32{0x52800005}},
		{addr: 0x1846FC5BC, cpuSubcache: ".01", sum: "13aceca952f6f4e04032aff97fae374cadec753577c92bdbefabfd9faf545c24",
			words: []uint32{0x52800014}},
		{addr: 0x1846FC5D8, cpuSubcache: ".01", sum: "5a7693a0a597a8865b91806a3d6315e532018f70d18673d358bd13284013856f",
			words: []uint32{0x52800014}},
		{addr: 0x1843F6A14, cpuSubcache: ".01", sum: "9aced62970cf0b22c407ffc3d7d3d7cae3dc9a7f33e212cb786b86f782c2fc29",
			words: []uint32{0x52800028, 0x52800029}},
		{addr: 0x1843F6B00, cpuSubcache: ".01", sum: "48b2df7daa105fb300e957e3fc7ad60dd28e690cc64f62c7eac85f95f36a4ab5",
			words: []uint32{0x52800029}},
		{addr: 0x1843F6B14, cpuSubcache: ".01", sum: "c310696d87da492876d669b9837d4c6e29cdea31cd83fae21050e7500549db2c",
			words: []uint32{0x52800028, 0x52800069}},
		// QuartzCore CPU image uploads.
		{addr: 0x1843F14C8, cpuSubcache: ".01", sum: "df7b8a9d1e3939df8e4d3d042a6c0b55b2066f213c11dff5a87192d24b538a10",
			words: []uint32{0xD293E5E8, 0xF2AFFFA8}},
		{addr: 0x1844A80FC, cpuSubcache: ".01", sum: "9c0bf977d029fcc97581d7f19e0fcce16ec55d24d4bb4905dacc55224adcb7cd",
			words: []uint32{0x1A88C120}},
		{addr: 0x1844430DC, cpuSubcache: ".01", sum: "c77d194655edf3b9173ac47e74a520696b69bb54a0dc9f54d435d1a3eefa5983",
			words: []uint32{0x14000014}},
		// PosterBoard CPU snapshot. This build already checks for a missing contentsURL.
		{addr: 0x21F7971A0, cpuSubcache: ".34", sum: "8883fbed31b71ad8aa91da985b7f07089b2f5c572e0268f4e7a44347f9820dc3",
			words: posterSnapshotAt(poster273)},
		// FrontBoard snapshots in standard gamut.
		{addr: 0x1A8D589FC, sum: "1e30ca8f9b771c2ac76d416391fe1abe6face628dbea9e76339411707d7e1252",
			words: []uint32{0x52800002}},
		// PosterUI snapshots in PNG.
		{addr: 0x1B48A8718, cpuSubcache: ".13", sum: "b865a869145b38bce273490037e4eccc06f62811df827899fccdcd55ea4fe5be",
			words: []uint32{branch(0x1B48A8718, 0x1B4904548)}},
		// PosterBoardServices and PhotosFormats use UTTypePNG.
		{addr: 0x1C74D4620, cpuSubcache: ".17", always: true, sum: "be069f3183bbf4d665da31c84a473ed11642d1b8e00df7c355d520f0f4a89ec0",
			words: loadPNG(0x1C74D4620)},
		{addr: 0x1B4A0F5DC, cpuSubcache: ".13", always: true, sum: "f061b6b4e0276d4c61502824fad9f9ef46f755d531d0260f4c0a50c195e80914",
			words: loadPNG(0x1B4A0F5DC)},
		// PhotosFormats JPEG codec number, on the same page as the HEVC number.
		{addr: 0x1B49DAA10, cpuSubcache: ".13", always: true, sum: "97b0163244843764a3fe28db53322a6c6ff7d76b53364da9c25910a8a556f7cb",
			words: []uint32{0x91000108 | (0x5C0 << 10)}},
		{addr: 0x1B49DA830, cpuSubcache: ".13", always: true, sum: "97b0163244843764a3fe28db53322a6c6ff7d76b53364da9c25910a8a556f7cb",
			words: []uint32{0x91000108 | (0x5C0 << 10)}},
		// AVFCore export without temporal layers.
		{addr: 0x196C66A10, sum: "eaced27e24bcd1d78a7a75834650c7046bfad122d9a2194fb26bdd0530611df6",
			words: []uint32{0x52800000, 0xD65F03C0}},
		// H264SW repeated frame numbers.
		{addr: 0x24B156C48, cpuSubcache: ".46", always: true, sum: "9b8402508b5fcaa482a2300aacc7bbe77762bd698de8c86b7de0ea0d67b7511c",
			words: []uint32{0x34000068}},
		// WeatherUI without Metal. Rejoin the empty queue and non-VFX paths.
		{addr: 0x206BEBD1C, cpuSubcache: ".28", cpuApp: true, sum: "c693e1a59039b59acf290d351674b8d49d6a2a0bd8383f90ef41b2c1e19295e6",
			words: []uint32{branch(0x206BEBD1C, 0x206BEBD34)}},
		{addr: 0x206BB1A00, cpuSubcache: ".28", cpuApp: true, sum: "bfd48b2d90dbd0fff1319023f28f13d5894acd3a0bf8c6a262985dae41822395",
			words: []uint32{branch(0x206BB1A00, 0x206BB2060)}},
		{addr: 0x206F3AE0C, cpuSubcache: ".28", cpuApp: true, sum: "b5b2271f7ac63bb3e8bda7bd86321f8f47e1f11565615786cc0eff39933d40fb",
			words: []uint32{branch(0x206F3AE0C, 0x206F3EDC8)}},
		{addr: 0x206F3AE88, cpuSubcache: ".28", cpuApp: true, sum: "c4c9aadc4c7d5b740f83cc724e7cc5b9d4c88695a29dd5d173c41e5a2f9aa4f2",
			words: []uint32{cbz64(0x206F3AE88, 21, 0x206F3AEC0), 0xAA1303F4, 0xD63F02A0, branch(0x206F3AE94, 0x206F3AEC0)}},
		// ChronoServices PNG icon store.
		{addr: 0x18C1B6FCC, sum: "149d00acb1a8ab810e3dc36ee798d2d806179a6107fb48c3524cada2f352decd",
			words: []uint32{branch(0x18C1B6FCC, 0x18C1B7020)}},
		{addr: 0x18C239C1C, sum: "081d2d7226185a2c2cae462a82d5197c19ab6977f7db695a0c81d46897c05a09",
			words: []uint32{branch(0x18C239C1C, 0x18C239C58)}},
		// SpringBoard snapshot with a missing display name. Both dictionary keys share a page.
		{addr: 0x22A90DF84, sum: "5eef7b09c028b30de384a3e8b91216229ae998a87b9116591b8285e0f5293578",
			words: []uint32{0xA925ABA8, 0xA928DBA9, keyPage, displayKey, originKey, 0xF940018C, 0xF94001AD, 0xA926B7AC}},
		{addr: 0x22A90DFC4, sum: "ed3f16931e092220a640e80d7dc24593b8f6909ff3a6f4bbf5888883d0b88ba8",
			words: []uint32{0xB5000099, branch(0x22A90DFC8, 0x2301318A0) | 0x80000000, 0xAA1F03F7, branch(0x22A90DFD0, 0x22A90E094)}},
		// SpringBoardHome local App Library query engine.
		{addr: 0x1C6F09A0C, sum: "94337162369c22e5ce3d7686da1c9477b152c53eb644b1eb88fc2154ce94f4ca",
			words: []uint32{queryPage, queryClass}},
		// IconServices clock and calendar bases.
		{addr: 0x1C30CAED8, sum: "48818fb25cc9fcef49e6bf2d56cd4d29c63abe8ee5195cec8b30e30b8eb7bf88",
			words: layeredIconCacheAt(icon273)},
		// CMCapture lazy camera shaders.
		{addr: 0x1B10FC064, sum: "0c5825e6a2d28ff5a0950f788d54e955d6352bf5541c68fdc7a337a6100639c0",
			words: []uint32{0xD503201F}},
		// AirPlaySupport clock on host time.
		{addr: 0x22C8C2EC8, sum: "85a7450e5e12bf331b5d0a91471dfa4c3c23e92b2a82319a8bf87a280d03b13f",
			words: []uint32{branch(0x22C8C2EC8, 0x230163070) | 0x80000000, branch(0x22C8C2ECC, 0x23013C270) | 0x80000000, 0xF9000A80, 0x52800000, 0xD503201F, 0xD503201F}},
		{addr: 0x22C8C2D18, sum: "91022e14e8c56f352a3a5ba7648def667b8febcce5b0d53e3f737029dabafc4e",
			words: []uint32{0x910103E0}},
		{addr: 0x22C8C2D38, sum: "9d71f71e13f499c511dd2f988c5225693e44f5a94907e9ec3513759260b2c4ed",
			words: []uint32{branch(0x22C8C2D38, 0x230163350) | 0x80000000, 0x910103E0}},
		{addr: 0x22C8C2D5C, sum: "ee48570c3149092145fa1d06abde9b235454f40d83b94345154aaf1588d57eb6",
			words: []uint32{branch(0x22C8C2D5C, 0x230163350) | 0x80000000}},
		// CameraUI 4K capabilities. 4K30 is generated from the inventory below.
		{addr: 0x1C063DFA8, sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
			words: []uint32{0x52800000, 0xD65F03C0}},
		{addr: 0x1C063E200, sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
			words: []uint32{0x52800000, 0xD65F03C0}},
		{addr: 0x1C063E308, sum: "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4",
			words: []uint32{0x52800000, 0xD65F03C0}},
		// VideoProcessing with the host HEVC encoder.
		{addr: 0x230435F28, sum: "5a376905b758f6550042c329a2377c53b247fdc62698ea494096e2a706df4359",
			words: []uint32{branch(0x230435F28, 0x230435FA4)}},
		// SpringBoard sizing on nonstandard displays.
		{addr: 0x22A1DE2CC, sum: "5558414b37d3dc29eb15aab73b8412337faf0fc38eaf8d654e7e14e0c7dc7a2a",
			words: fullScreenAt(0x22A1DE2CC, 0x22A1DE328, 0x2300CC640, 0x23006E1C0, 0x23006E1D0)},
		// Vision foreground masks on the CPU.
		{addr: 0x1A633E240, sum: "c88d15ecb8a625f5ccea3962513deed1d2392fbfe09e69c03a2d215659d2a902",
			words: []uint32{branch(0x1A633E240, 0x1A62D0EC4) | 0x80000000}},
		// FileProviderDaemon (24C101): with an Apple Account signed in, iCloud Drive's domain cannot
		// start (ENODEV from the volume's missing write generation counts), and fileproviderd reloads
		// it several times a second. -[FPDDomain shouldDisconnectWithStartupError] has its cbz for a
		// domain that is not being migrated jump past the mov w0, #1 before the epilogue. Send it to
		// that mov w0, #1 instead, as on 24B156.
		{addr: 0x1DA759954, sum: "374e02cecb3dbb63f0d12ee1f8dcdee3cb950884bd9b75a5f0db587f2cbc8ecf",
			words: []uint32{cbz64(0x1DA759954, 0, 0x1DA75992C)}},
	}
}

// CameraUI's lens capability getters are patched from the phone's camera inventory
// (camera-capabilities.json beside the root, written by CameraLink.capabilities): the display
// zoom factors follow the phone's lenses, and the telephoto/triple camera patches are made
// only where the phone has that lens.
type cameraPatchParams struct {
	present      bool // an inventory exists (even a wide-only one: the video-menu patch applies)
	ultra        bool
	ultraDisplay float64
	tele         bool
	teleDisplay  float64
	video4k30    bool
}

// activeCameraPatchParams is the inventory the next selectCodePatches uses.
var activeCameraPatchParams cameraPatchParams

// cameraPatchSignature is the inventory's part of the cache-patch version stamp; empty where
// there is no inventory. Presence alone changes the selection (the 720p30 menu fix applies
// to a wide-only phone too), so a wide-only inventory stamps as well.
func cameraPatchSignature(p cameraPatchParams) string {
	if !p.present {
		return ""
	}
	s := "|camera"
	if p.ultra {
		s += fmt.Sprintf("|u%g", p.ultraDisplay)
	}
	if p.tele {
		s += fmt.Sprintf("|t%g", p.teleDisplay)
	}
	if p.video4k30 {
		s += "|v4k30"
	}
	return s
}

// readCameraPatchParams reads the display zoom factors CameraLink put in the inventory
// (DisplayZoom: the ultra wide's ratio and the telephoto's shown step relative to the wide
// camera), and whether Camera2 can stream real 3840x2160 YUV video. No inventory: no
// capability patch (camera4kPatches asks NO for 4K30 either way).
func readCameraPatchParams(root string) cameraPatchParams {
	return parseCameraInventory(filepath.Join(filepath.Dir(root), "camera-capabilities.json"))
}

func parseCameraInventory(path string) cameraPatchParams {
	var p cameraPatchParams
	data, err := os.ReadFile(path)
	if err != nil {
		return p
	}
	var lenses map[string]struct {
		DisplayZoom *float64 `json:"DisplayZoom"`
		VideoWidth  *int     `json:"videoWidth"`
		VideoHeight *int     `json:"videoHeight"`
	}
	if err := json.Unmarshal(data, &lenses); err != nil {
		return p
	}
	p.present = true
	if l, ok := lenses["Back Camera"]; ok && l.VideoWidth != nil && l.VideoHeight != nil &&
		*l.VideoWidth >= 3840 && *l.VideoHeight >= 2160 {
		p.video4k30 = true
	}
	if l, ok := lenses["Back Ultra Wide Camera"]; ok && l.DisplayZoom != nil && *l.DisplayZoom > 0 {
		p.ultra, p.ultraDisplay = true, *l.DisplayZoom
	}
	if l, ok := lenses["Back Telephoto Camera"]; ok && l.DisplayZoom != nil && *l.DisplayZoom > 0 {
		p.tele, p.teleDisplay = true, *l.DisplayZoom
	}
	return p
}

// Each build has its own verified CameraUI sites. A position in the test
// method, a capability ivar or a selector stub need not move with its caller.
type cameraSite struct {
	addr uint64
	sum  string
}

type cameraLayout struct {
	slot, wide, teleSupported, tele, dial, dualSwitch, dualStub        cameraSite
	video, photo, videoStub, photoStub, mode, modeStub                 cameraSite
	format, formatStub, initial, menu, front4K, frontReno              cameraSite
	filter, shouldSwitch, fourK                                        cameraSite
	front4K24, front4K60, frontReno4K24, frontReno4K60                 cameraSite
	tripleCamera, superWideSupported, wideDualSupported, dualSupported cameraSite
	wideDualSwitch, wideDualStub                                       cameraSite
	graph, configuration, epilogue, tripleSupported, videoSupported    uint64
	videoIvar, photoIvar                                               uint32
}

var camera272 = cameraLayout{
	slot:               cameraSite{0x1BF2AA4DC, "ac6119d9de96283e19e3dd61266b837bc7ec317212b47ed137b8ad415eb8e5bc"},
	wide:               cameraSite{0x1BF1E27F8, "18d470deca55f53a9f7139b3439516c4834bce1836ef43acfa7c1374f48f1800"},
	teleSupported:      cameraSite{0x1BF3D1DA0, "8dfbefec539824f6c3360e7d4936644b988246091769912831eaf856d2117733"},
	tele:               cameraSite{0x1BF3D1DB0, "86bb84e2c986791517474e4c9d66405c59e7d57fb66b00433d2d7792dac9ce55"},
	dial:               cameraSite{0x1BF2E3868, "53530b415c05ba1c6e565b20977348669ecf8c6d1c4bb525d0e7bdd337244e15"},
	dualSwitch:         cameraSite{0x1BF3D2140, "7e2b6d40dbb32d40d6f26e2cab9dc5e81728d7fea62e99687f2e519a2224b607"},
	dualStub:           cameraSite{0x1BF2AA4FC, "d9deeed2ca1d749491f8ab009b5c79adf4fbcd0680e43bb855d8582c3db1b821"},
	video:              cameraSite{0x1BF3CF278, "ca3369131999d248a6ec757e433afb7cab6122bca763ea66683d38057aded9d5"},
	photo:              cameraSite{0x1BF3CF220, "ae98fc47dd9836b3381806f89df0bd883b51bcc149afac196eac280716929093"},
	videoStub:          cameraSite{0x1BF2AA50C, "dda5cba4443e836212765eaf0cbf28136cbfd18c7bf23c7262148e1a3e81b1ac"},
	photoStub:          cameraSite{0x1BF2AA52C, "4cdacac02b2a2736404f99146e9ba9b3f6062550c306e09aec4e066ed4214fd0"},
	mode:               cameraSite{0x1BF2B3830, "74f90e19ffa09b86ffbacdde480d65abc8808b40cd187b1048118ced6bc958b5"},
	modeStub:           cameraSite{0x1BF2AA54C, "20e7df5ffce9a785492b31673fb332b45a9be5db1e05e32b1a175d52b18cf792"},
	format:             cameraSite{0x1BF2442DC, "6a92e302bf01299aaab7c1af0f02625340bedb918587ba0cc483888a9ffaebfa"},
	formatStub:         cameraSite{0x1BF2AA560, "0f938c600f8003295c5fbb837cc6d982404713abf2f724c19a6ff2dca362e443"},
	initial:            cameraSite{0x1BF3CF3D4, "33d616f9f5b8cb9d6a3bf723795ce65945796486185e48b3d8481b6024a710d6"},
	menu:               cameraSite{0x1BF326BC8, "3c816572e3ed4c734f785d00c933e94ac57d2c712bb564142098f7e81849d960"},
	front4K:            cameraSite{0x1BF3D1AB8, "535bcc2840f4eedca036faaf10134b2a32974230d03200984e2543a2c1fff5fc"},
	frontReno:          cameraSite{0x1BF3D2404, "5bbeb73b40b72538b21d23daaa42b863e30f486836a30caaf3cec71a33c03530"},
	front4K24:          cameraSite{0x1BF3D1AA8, "32852d465b123509d5b937566c51191e8b3e1d48df3614b4ab8f403a6554cb39"},
	front4K60:          cameraSite{0x1BF3D1AD0, "6a4f1a962f868613e6936806601aa97f462be4272d6039e73d901c7f9868c768"},
	frontReno4K24:      cameraSite{0x1BF3D23FC, "99e95b2d624118baf7db5d5e8af7351227463c455833d39b4656589df43e1c0c"},
	frontReno4K60:      cameraSite{0x1BF3D240C, "3c1d9683ad0327d6ec6b16fd5d87e7ee5613610280c3cc0d70c623fe29971143"},
	tripleCamera:       cameraSite{0x1BF20D6CC, "8781e9d17d7a7b231cdb336dd1f5dc65caaa66daa4a5445bd1b77c00fa360a5f"},
	superWideSupported: cameraSite{0x1BF3D1DC8, "39239da5ed3dadfeb53a4f95db75f0edff0e4a158c87beffa6f71e2cd282944b"},
	wideDualSupported:  cameraSite{0x1BF3D1E00, "91bfc7522b6ab1c012cdc8a27d2e383f8ffa9904970ccce323babaa6ff918b54"},
	dualSupported:      cameraSite{0x1BF3D1DB8, "7a30d0ef36910ce738925b819393516283456256d62adb8a3557fdc68eecfded"},
	wideDualSwitch:     cameraSite{0x1BF19EE7C, "7993d28bc505cd2af1a6d444913421372ee62a621914ae3b9446cbdbcdf95c9c"},
	wideDualStub:       cameraSite{0x1BF2AA610, "536fa2d10b14416a18a8ada66af7ba3dc419931949cd5948e145ba57512ad0a4"},
	filter:             cameraSite{0x1BF2AA580, "fa6300aa1040430cd106e397954ba77086c394cb1de4bcc718240e2d6090dfc9"},
	shouldSwitch:       cameraSite{0x1BF326D84, "8a405df21b3ca6dcc6444e7cdb197382def9a4532625020442cb0f2917409993"},
	fourK:              cameraSite{0x1BF3CAA3C, "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4"},
	graph:              0x1C00C9F50,
	configuration:      0x1C00F0780,
	epilogue:           0x1BF326E18,
	tripleSupported:    0x1C00E2D30,
	videoSupported:     0x1C00E2AC0,
	videoIvar:          0x3A0,
	photoIvar:          0x390,
}

var camera273 = cameraLayout{
	slot:               cameraSite{0x1C052167C, "ac6119d9de96283e19e3dd61266b837bc7ec317212b47ed137b8ad415eb8e5bc"},
	wide:               cameraSite{0x1C0455508, "ea52d57cc8582170d9c569bad80d4ce8f63a519ba5e8f825030b3421fe492cd9"},
	teleSupported:      cameraSite{0x1C0645564, "5e2e80c8520b683e07bc30bff611b439beb582ab7dc27fef2d0067e792976e54"},
	tele:               cameraSite{0x1C0645574, "2e38a11bbce81240861c19349818d1680c4cdd26c2852c5b4f0e7a259f3ea7ac"},
	dial:               cameraSite{0x1C055ACE4, "53530b415c05ba1c6e565b20977348669ecf8c6d1c4bb525d0e7bdd337244e15"},
	dualSwitch:         cameraSite{0x1C0645954, "f1b296abd718a059e39b14ac65a0dc420cd064ab0c7d13ff99cd6dc23174b0a1"},
	dualStub:           cameraSite{0x1C052169C, "cf327149965adb64dc552bc419ddf5acd7745a124e75f4f58bd38f1a44fc1e60"},
	video:              cameraSite{0x1C06428A0, "cbec09025384f3638f4768a0ae4d008f3166f379e1c6438ef450a25e28391662"},
	photo:              cameraSite{0x1C0642848, "260f7f3a5a7a65993ab23ada28c79ddf5a7d60181d787ebbf73b66ed826fa18b"},
	videoStub:          cameraSite{0x1C05216AC, "db78190131b14c0989ef7770c8a1951931132799a6a347e1cffb4394032d6303"},
	photoStub:          cameraSite{0x1C05216CC, "4b2b994fcf9d1a1d4d453bbcb0f0dcc9a5ee4002affb4768e390f7f37383a831"},
	mode:               cameraSite{0x1C052AA84, "830812826a3e6ad04335dc0cf19d2240ee5dda5f99111e90048017b2e4a93233"},
	modeStub:           cameraSite{0x1C05216EC, "1865b86c9d11d297263214f3fc111f8cebe5f9ec5660954070c6c2792894a480"},
	format:             cameraSite{0x1C04B5300, "836e4d2de698957ce43bc1307d21d0d4631722f011ed93f52b30c4031b6d4839"},
	formatStub:         cameraSite{0x1C0521700, "07ed016e2b55ce03508ff87e8a97b450915fd8df7be1edcbc8b58a5e75c879cf"},
	initial:            cameraSite{0x1C06429FC, "33d616f9f5b8cb9d6a3bf723795ce65945796486185e48b3d8481b6024a710d6"},
	menu:               cameraSite{0x1C0590C1C, "3c816572e3ed4c734f785d00c933e94ac57d2c712bb564142098f7e81849d960"},
	front4K:            cameraSite{0x1C064527C, "a33cb409793fd02f49e855211168adf6683a1a7f696ba9b7cf82986156831304"},
	frontReno:          cameraSite{0x1C0645C28, "f5edf695d284d85f0a83bc9ef3be3733c638700d096ec797bb431b97f8f90d5e"},
	front4K24:          cameraSite{0x1C064526C, "34022679393051aa5f37ac6aa6d2c8fd0d27144e12264aa2081080691ae62a6e"},
	front4K60:          cameraSite{0x1C0645294, "20243481d3a2d7b2270aac9d7fd1b1dc90dc89c7ef8feddb22c6c04b582912ac"},
	frontReno4K24:      cameraSite{0x1C0645C20, "769e9706abee71bb5dd5cec953a02c6bea0bd40c70708321f9ccf37ef2c4af70"},
	frontReno4K60:      cameraSite{0x1C0645C30, "8cb607fb3b0817a8f130c5ae62289c7c784aac613cab79465a42b7f25c0f766f"},
	tripleCamera:       cameraSite{0x1C047F7B8, "3ea313fb408412db7df47febddc123eac7d8a5865acd34666fcf8144255d3d67"},
	superWideSupported: cameraSite{0x1C064558C, "544e90afdc118e33057fb48ac7d8371a415f9043534fe857eb0fa5fb47716cdd"},
	wideDualSupported:  cameraSite{0x1C06455C4, "cdeaf6b1ac4916c3e6e3dbdf534155b2aa5fd12bda0dc04759e51a50cb1473ae"},
	dualSupported:      cameraSite{0x1C064557C, "fa53c636fbdb4ac4a0c1e76fc0023a7036e9de57544b316dc41008a5887409af"},
	wideDualSwitch:     cameraSite{0x1C0416CEC, "6d9394046c8c2bde0497ea2037e292aaac6f79c11bf87079a9b44dd340da58ce"},
	wideDualStub:       cameraSite{0x1C05217B0, "536fa2d10b14416a18a8ada66af7ba3dc419931949cd5948e145ba57512ad0a4"},
	filter:             cameraSite{0x1C0521720, "a6bd9a4b0b23a8f165e6ab229cb7c3c5eb0a239cf360eeda538b089ce8848aa4"},
	shouldSwitch:       cameraSite{0x1C0590DD8, "8a405df21b3ca6dcc6444e7cdb197382def9a4532625020442cb0f2917409993"},
	fourK:              cameraSite{0x1C063E064, "fa69285c8fe99ce3eacb700ad30f117f2df9484ea328726d30ec1d955dd76bb4"},
	graph:              0x1C8004410,
	configuration:      0x1C80314E0,
	epilogue:           0x1C0590E6C,
	tripleSupported:    0x1C80203F0,
	videoSupported:     0x1C8020160,
	videoIvar:          0x3B8,
	photoIvar:          0x3A8,
}

func (t cameraSite) patch(words []uint32) codePatch {
	return codePatch{addr: t.addr, sum: t.sum, words: words, camera: true}
}

// camera4kPatches offers 4K30 where the camera inventory has a real 3840x2160 Camera2
// stream, and filters the format menu so 4K and 60 fps are never offered together.
// Without such a stream is4k30VideoSupportedForDevice: asks NO like the other getters: the
// firmware's own answer would offer a 4K the bridge records at 1080p. As one of the
// generated patches it moves between NO and the firmware's words with the inventory, and
// asks NO where there is no inventory at all. Every target is identified by the SHA-256 of
// the bytes each patch replaces; the replacement words below are this repository's own.
func (t cameraLayout) camera4kPatches(p cameraPatchParams) []codePatch {
	// The front camera has no 4K YUV stream in the Camera2 inventory: its profile has no
	// UHD30 format, so CameraUI must not offer 4K there either. All of the model's front
	// 4K capability getters (24/30/60 fps, plus the Reno aliases) answer from flags that say
	// YES. In particular, leaving 4K60 on makes CameraUI try to switch to the front camera
	// in the back camera's 4K60 video format, which the bridged front stream cannot satisfy.
	front4K := []codePatch{
		t.front4K.patch([]uint32{0x52800000, 0xD65F03C0}),
		t.frontReno.patch([]uint32{0x52800000, 0xD65F03C0}),
		t.front4K24.patch([]uint32{0x52800000, 0xD65F03C0}),
		t.front4K60.patch([]uint32{0x52800000, 0xD65F03C0}),
		t.frontReno4K24.patch([]uint32{0x52800000, 0xD65F03C0}),
		t.frontReno4K60.patch([]uint32{0x52800000, 0xD65F03C0}),
	}
	if !p.video4k30 {
		return append([]codePatch{t.fourK.patch([]uint32{0x52800000, 0xD65F03C0})}, front4K...)
	}
	// CameraUI's format menu lists every resolution and frame rate found among the supported
	// configurations, independent of the current selection. Filter the menu choices while
	// the view model rebuilds them: when the current configuration is 4K, drop the 60 fps
	// configurations (raw 1 = 1080p60, raw 9 = 4K60); when the current configuration is 60 fps,
	// drop the 4K configurations (raw 5, 9, 10, 12, 13, 14). The filter is a small stub in the
	// unused UI-test entry point -[CAMApplication runSwitchCamerasTestWithTestPlan:options:]
	// (after the zoom stubs), entered from shouldSwitchToVideoConfiguration:videoEncodingBehavior:
	// after its own check succeeds.
	filterStub, shouldSwitch := t.filter.addr, t.shouldSwitch.addr
	epilogue, cont := t.epilogue, shouldSwitch+4
	stub := []uint32{
		0x340003C0, // cbz w0, +0x78 (return_zero)
		0xA9BF7BFD, // stp x29, x30, [sp, #-16]!
		0xAA1703E0, // mov x0, x23 (self)
		branch(filterStub+0x0C, t.graph) | 0x80000000, // bl _currentGraphConfiguration
		0xB40002E0, // cbz x0, +0x6c (allowed)
		branch(filterStub+0x14, t.configuration) | 0x80000000, // bl videoConfiguration
		0xF100381F,                        // cmp x0, #14
		0x54000288,                        // b.hi +0x6c (allowed)
		0xF1003A9F,                        // cmp x20, #14
		0x54000248,                        // b.hi +0x6c (allowed)
		0x52800029,                        // mov w9, #1
		0x1AC02129,                        // lsl w9, w9, w0
		0x5280002A,                        // mov w10, #1
		0x1AD4214A,                        // lsl w10, w10, w20
		0x528EC40B,                        // mov w11, #0x7620 (4K configurations)
		0x5280404C,                        // mov w12, #0x202 (60 fps configurations)
		0x6A0B013F,                        // tst w9, w11
		0x54000060,                        // b.eq +0x8 (check2)
		0x6A0C015F,                        // tst w10, w12
		0x540000A1,                        // b.ne +0x14 (rejected)
		0x6A0C013F,                        // tst w9, w12
		0x540000C0,                        // b.eq +0x18 (allowed)
		0x6A0B015F,                        // tst w10, w11
		0x54000080,                        // b.eq +0x10 (allowed)
		0xA8C17BFD,                        // ldp x29, x30, [sp], #16
		0x52800000,                        // mov w0, #0
		branch(filterStub+0x68, epilogue), // b epilogue
		0xA8C17BFD,                        // ldp x29, x30, [sp], #16
		0x52800020,                        // mov w0, #1
		branch(filterStub+0x74, cont),     // b continue
		0x52800000,                        // mov w0, #0
		branch(filterStub+0x7C, epilogue), // b epilogue
	}
	patches := append(front4K,
		// The digest covers all 32 replaced words, not just the zoom stubs' first eight.
		t.filter.patch(stub),
		t.shouldSwitch.patch([]uint32{branch(shouldSwitch, filterStub)}),
	)
	return patches
}

// cameraInventoryOverride is cacheCmd's -camera-inventory file: the inventory of a
// standalone cache directory that belongs to no prepared root.
var cameraInventoryOverride string

// cameraPatchParamsForCacheDir resolves the inventory for every layout the cache patches
// are applied in: a prepared root's System cache, plain or Cryptex (the inventory lives
// beside the root), and a standalone directory (the explicit override, or the file in or
// beside the cache directory). Every patching path uses this one resolution, so the
// patches applied always match the inventory refreshCachePatches stamps for.
func cameraPatchParamsForCacheDir(dir string) cameraPatchParams {
	if cameraInventoryOverride != "" {
		return parseCameraInventory(cameraInventoryOverride)
	}
	const cacheSuffix = "/System/Library/Caches/com.apple.dyld"
	const cryptexSuffix = "/private/preboot/Cryptexes/OS"
	if d := filepath.ToSlash(dir); strings.HasSuffix(d, cacheSuffix) {
		root := strings.TrimSuffix(d, cacheSuffix)
		root = strings.TrimSuffix(root, cryptexSuffix)
		return readCameraPatchParams(root)
	}
	for _, p := range []string{filepath.Join(dir, "camera-capabilities.json"),
		filepath.Join(filepath.Dir(dir), "camera-capabilities.json")} {
		if _, err := os.Stat(p); err == nil {
			return parseCameraInventory(p)
		}
	}
	return cameraPatchParams{}
}

// cameraPatchState is what a generated CameraUI patch replaced and what it became: an
// inventory change or removal moves between the two without needing the firmware again.
type cameraPatchState struct {
	Orig []uint32 `json:"orig"`
	Curr []uint32 `json:"curr"`
}

// cameraWritten is the pre-patch content of this patchCache run's camera patches.
var cameraWritten = map[uint64][]uint32{}

// cameraPatchesSkipped is set when a generated CameraUI set could not be verified: the
// transition is not complete, so no state is recorded and no stamp is written for it.
var cameraPatchesSkipped bool

const cameraPatchStateFile = "idroid-camera-patches.json"

func readCameraPatchState(dir string) (string, map[uint64]cameraPatchState) {
	state := map[uint64]cameraPatchState{}
	data, err := os.ReadFile(filepath.Join(dir, cameraPatchStateFile))
	if err != nil {
		return "", state
	}
	var envelope struct {
		UUID    string                      `json:"uuid"`
		Patches map[string]cameraPatchState `json:"patches"`
	}
	if err := json.Unmarshal(data, &envelope); err != nil {
		return "", state
	}
	for k, v := range envelope.Patches {
		if addr, err := strconv.ParseUint(k, 16, 64); err == nil {
			state[addr] = v
		}
	}
	return envelope.UUID, state
}

func writeCameraPatchState(dir string, state map[uint64]cameraPatchState) error {
	path := filepath.Join(dir, cameraPatchStateFile)
	if len(state) == 0 {
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			return err
		}
		return nil
	}
	raw := map[string]cameraPatchState{}
	for addr, st := range state {
		raw[fmt.Sprintf("%x", addr)] = st
	}
	data, err := json.Marshal(map[string]any{"uuid": activeCacheUUID, "patches": raw})
	if err != nil {
		return err
	}
	return writeFileAtomic(path, data)
}

// cameraCapabilityPatches returns the CameraUI patches for a phone with those lenses.
// CAMCaptureCapabilities fills the camera app's lens support and display zoom factors from
// the model's hardware capabilities (the dual-camera iPhone14,7 profile reports no
// telephoto), so the Camera app never offers a zoom step past the wide camera even where
// AVFoundation enumerates the phone's telephoto. The capability getters are redirected to
// inventory-derived values, and the zoom control's mode selectors are steered so Photo and
// both video frame rates take the emulated triple-camera zoom points and switch physical
// lenses continuously while sliding:
//
//	-[CAMCaptureCapabilities isBackTelephotoSupported] -> return true
//	-[CAMCaptureCapabilities isBackTripleCameraSupported] -> return true
//	-[CAMCaptureCapabilities superWideDisplayZoomFactor] -> branch to a stub
//	-[CAMCaptureCapabilities telephotoDisplayZoomFactor] -> branch to a stub
//
// The two display zoom stubs are `ldr d0, literal; ret; .quad <display zoom>`, in the
// first 32 bytes of -[CAMApplication runSwitchCamerasTestWithTestPlan:options:] (a UI
// test-plan entry point the Camera app never runs): the ultra wide stub first, the
// telephoto's second. The emulated triple's maximum zoom stubs read the caller's raw
// telephoto relative factor, scale it by the wide-dual switch-over factor and the
// telephoto display factor, and return the product, which puts the emulated set's
// maximum display at the single telephoto device's own maximum. Every target is
// identified by the SHA-256 of the bytes each patch replaces; the replacement words
// below are this repository's own.
func (t cameraLayout) cameraCapabilityPatches(p cameraPatchParams) []codePatch {
	if !p.present {
		return nil
	}
	stub := func(v float64) []uint32 {
		bits := math.Float64bits(v)
		return []uint32{0x5C000040, 0xD65F03C0, uint32(bits), uint32(bits >> 32)}
	}
	dead := []uint32{0xD65F03C0, 0xD503201F, 0xD503201F, 0xD503201F}
	// The emulated triple's zoom-factor coordinate is superwide-relative, so the single
	// camera's raw maximum has to be scaled by both switch-over factors. With the
	// ultra wide present that scale is wideDual(1/ultraDisplay) * teleDisplay; without
	// it the wide-dual factor is 1.0, leaving teleDisplay.
	maxScale := p.teleDisplay
	if p.ultra && p.ultraDisplay > 0 {
		maxScale = p.teleDisplay / p.ultraDisplay
	}
	// tripleMaxStub: ldr d0,[x0,#rawOff]; ldr d1,literal; fmul d0,d0,d1; ret; .quad maxScale
	tripleMaxStub := func(rawOff uint32) []uint32 {
		bits := math.Float64bits(maxScale)
		return []uint32{0xFD400000 | (rawOff/8)<<10, 0x5C000061, 0x1E610800, 0xD65F03C0,
			uint32(bits), uint32(bits >> 32), 0xD503201F, 0xD503201F}
	}
	patches := []codePatch{}
	if p.ultra || p.tele {
		words := make([]uint32, 0, 8)
		if p.ultra {
			words = append(words, stub(p.ultraDisplay)...)
		} else {
			words = append(words, dead...)
		}
		if p.tele {
			words = append(words, stub(p.teleDisplay)...)
		} else {
			words = append(words, dead...)
		}
		patches = append(patches, t.slot.patch(words))
	}
	if p.ultra {
		patches = append(patches,
			t.wide.patch([]uint32{branch(t.wide.addr, t.slot.addr)}),
			// Continuous zoom builds its zoom-factor table from the wide-dual switch-over
			// factor (superWideToWideZoomFactorForDevicePosition: ->
			// _backWideDualCameraSwitchOverZoomFactor). The Air profile has no wide-dual
			// camera, so the Gestalt-derived ivar stays at 1.0: the ultra-wide-to-wide step
			// collapses onto the wide display factor and CameraUI never gets a usable
			// continuous zoom range. Return 1/ultraDisplay instead.
			t.wideDualSwitch.patch([]uint32{branch(t.wideDualSwitch.addr, t.wideDualStub.addr), 0xD65F03C0}),
			t.wideDualStub.patch(stub(1/p.ultraDisplay)),
			// The spoofed iPhone Air capability set has one rear camera, so every
			// secondary-lens support flag is off. CameraUI's continuous-zoom and
			// device-emulation code refuses to select the ultra-wide device (type 5)
			// unless the back camera advertises super-wide and wide-dual support.
			t.superWideSupported.patch([]uint32{0x52800020, 0xD65F03C0}),
			t.wideDualSupported.patch([]uint32{0x52800020, 0xD65F03C0}),
		)
	}
	if p.tele {
		patches = append(patches,
			t.teleSupported.patch([]uint32{0x52800020, 0xD65F03C0}),
			t.dualSupported.patch([]uint32{0x52800020, 0xD65F03C0}),
			t.tele.patch([]uint32{branch(t.tele.addr, t.slot.addr+16)}),
			// With the telephoto display zoom, video 60 fps resolves the wide-dual device and
			// gets three significant zoom stops (0.6x, 1x, 3.2x), where every other video
			// format has at most two. -[CAMZoomControl
			// configureForContinuousZoomWithZoomFactor:zoomPoints:
			// createButtonForMaxZoomFactor:compactPlatterLayout:animated:] then lays the
			// control out as a row of buttons instead of a single button with a dial:
			// `csinc w8, w23, wzr, ls` sets w8 (the mode selector) to w23 (whether a
			// max-zoom button is asked for) only for two or fewer significant stops, and to
			// 1 otherwise; video never asks for that button (w23 = 0). Follow w23 alone so
			// the control mode is the single-button one whenever there is no max-zoom
			// button: csinc w8, w23, wzr, ls -> mov w8, w23.
			t.dial.patch([]uint32{0x2A1703E8}),
			// Video 60 fps resolves the wide-dual device and emulates the triple camera zoom
			// (shouldEmulateTripleCameraZoomForMode:...): its zoom points are built from the
			// telephoto and triple capability numbers, which the dual-camera iPhone14,7
			// profile leaves at 1.0 (no telephoto). With those at 1.0 the final zoom point
			// falls back below the first (zoomFactors first == last), so the control clamps
			// every dial value to its minimum and the zoom button never leaves 0.6x. Return
			// the telephoto display zoom as the wide-to-tele relative factor (the capability
			// init derives the telephoto display factor from it), and have the triple
			// camera's maximum zoom factors give the single telephoto device's maximum
			// display: -[CAMCaptureCapabilities _backDualCameraSwitchOverZoomFactor] goes to
			// a stub (ldr d0,literal; ret, T), and maximumZoomFactorForMode's back-triple
			// video and photo calls go to stubs that return the single camera's maximum
			// video or photo zoom factor (videoIvar and photoIvar) times the wide-dual
			// switch-over factor S and T. The emulated triple's zoom factors are
			// superwide-relative, so M = raw*T*S puts its maximum display at M/S = raw*T,
			// the same maximum the single telephoto device reaches.
			t.dualSwitch.patch([]uint32{branch(t.dualSwitch.addr, t.dualStub.addr), 0xD65F03C0}),
			t.dualStub.patch(stub(p.teleDisplay)),
			t.video.patch([]uint32{branch(t.video.addr, t.videoStub.addr) | 0x80000000}),
			t.photo.patch([]uint32{branch(t.photo.addr, t.photoStub.addr) | 0x80000000}),
			t.videoStub.patch(tripleMaxStub(t.videoIvar)),
			t.photoStub.patch(tripleMaxStub(t.photoIvar)),
			// Photo mode's dial stays inside one physical lens because the emulated
			// triple-zoom check refuses early for a supported triple. Send the mode and
			// camera-position test to a stub that answers "not triple" for Photo on the
			// back camera only and tail calls the original check otherwise: Photo then
			// takes the emulated-triple zoom points and switches lenses as the dial
			// crosses the stops.
			t.mode.patch([]uint32{branch(t.mode.addr, t.modeStub.addr) | 0x80000000}),
			t.modeStub.patch([]uint32{0x35000082, 0x35000063, 0x52800000, 0xD65F03C0, branch(t.modeStub.addr+16, t.tripleSupported)}),
			// Video 30 fps is considered triple-camera supported, so its check refuses
			// earlier still. Answer "not triple" for Video on the back camera and tail
			// call the original otherwise: 30/24 fps then take the emulated-triple path
			// like 60 fps. Slo-mo and spatial (the other modes) keep the original check.
			t.format.patch([]uint32{branch(t.format.addr, t.formatStub.addr)}),
			t.formatStub.patch([]uint32{0xF100047F, 0x54000061, 0x52800000, 0xD65F03C0, branch(t.formatStub.addr+16, t.videoSupported)}),
		)
	}
	if p.ultra && p.tele {
		// All three rear lenses are present (the telephoto may be the synthetic 2x
		// stop): advertise a back triple camera. CameraUI only lays out the three-stop
		// 0.5x/1x/2x zoom dial and switches the wheel between the ultra-wide, wide and
		// emulated telephoto devices when this flag is on; with the Air profile it is
		// off and the wheel stays on a single lens.
		patches = append(patches, t.tripleCamera.patch([]uint32{0x52800020, 0xD65F03C0}))
		// This synthesized triple-camera capability set makes the default back-camera
		// zoom fall on the wide-dual switch-over value (2x). Return 1.0, the wide
		// camera's native factor, so the Camera app opens at 1x: fmov d0,#1.0; ret.
		patches = append(patches, t.initial.patch([]uint32{0x1E6E1000, 0xD65F03C0}))
	}
	// iOS 26 CameraUI drops 720p30 (raw video configuration 6) from the format menu when
	// the device supports 4K30, unless the stored preference is already 720p30. The
	// menu's case 6 ends by comparing the stored video configuration with 6; keep the
	// option selectable so the menu offers 720p30, 1080p30 and 4K30 together:
	// mov w25, #1; nop. Independent of the secondary lenses: a wide-only phone whose
	// stream reaches 4K hits the same CameraUI behavior.
	patches = append(patches, t.menu.patch([]uint32{0x52800039, 0xD503201F}))
	return patches
}

const fullScreenPC = 0x226A19290

// -[SBApplication _classicModeFromSupportedTypes] (24B156) compares the screen's size with
// those of the iPhones and iPads it knows, and an app whose size is not among them runs in the
// frame of an older iPhone, with black bars around it. An Android phone's panel seldom has an
// iPhone's size, so that was every app but the system's own.
//
// The method begins with a way out for an app with a launch storyboard: -1, the screen's own
// size (_defaultClassicMode makes it 0, as for a system app). It is taken when
// _useSupportedTypesForSplashBoard is false, which this firmware's never is. Take it on another
// condition instead: SpringBoard has no type for the screen, and the app is an iPhone app of the
// iOS 11 SDK or later, the first with safe areas to lay out in (type 0x40, the 375x812 screen,
// which SpringBoard gives to just those). Nothing here names a size, so any panel will do. A
// screen SpringBoard knows, an app without a launch storyboard, an older one and an iPad's
// all go on to its own choice as before.
//
// The method has the app in x0 and x19 here. The instruction after these is mov x19, #-1.
func fullScreenApps() []uint32 {
	return fullScreenAt(fullScreenPC, 0x226A192E8, 0x2281192D0, 0x2280C7630, 0x2280C7640)
}

// The final three arguments are the objc_msgSend stubs for usesSplashBoard,
// _supportedTypeForClassicModeNone and _supportsApplicationType:.
func fullScreenAt(start, ownChoice, usesSplashBoard, typeOfThisScreen, supportsTypeInX2 uint64) []uint32 {
	const allScreenIPhoneType = 0x40
	at := func(i uint64) uint64 { return start + 4*i }
	call := func(i, to uint64) uint32 { return branch(at(i), to) | 0x80000000 }
	return []uint32{
		// ldr x0, [x0, #0xb0]: its SBApplicationInfo, as in -[SBApplication bundleURL]
		0xF9405800,
		call(1, usesSplashBoard),
		// cbz w0
		cbz64(at(2), 0, ownChoice) &^ 0x80000000,
		// mov x0, x19
		0xAA1303E0,
		call(4, typeOfThisScreen),
		// cbnz x0
		cbz64(at(5), 0, ownChoice) | 0x01000000,
		// mov x0, x19; mov w2, #0x40
		0xAA1303E0,
		0x52800002 | allScreenIPhoneType<<5,
		call(8, supportsTypeInX2),
		// cbz w0
		cbz64(at(9), 0, ownChoice) &^ 0x80000000,
	}
}

const posterPC = 0x222D56470

// 24B156 PBFHomeScreenPreviewImageBuilder holds the view in x24, its scale in
// d8 and its pixel dimensions in d9/d10. Draw its layer into a UIKit bitmap
// at that scale. Hand the retained UIImage in x28 to the usual return path.
// API names and calling conventions from UIKit, QuartzCore and the arm64 ABI.
func posterSnapshot() []uint32 { return posterSnapshotAt(poster272) }

type posterLayout struct {
	start   uint64
	begin   uint64
	context uint64
	layer   uint64
	render  uint64
	send    uint64
	image   uint64
	claim   uint64
	end     uint64
	release uint64
	tail    uint64
}

var poster272 = posterLayout{
	start:   posterPC,
	begin:   0x184AE2858,
	context: 0x1847FD4B8,
	layer:   0x228006900,
	render:  0x1F54430A6,
	send:    0x228000800,
	image:   0x184AE2860,
	claim:   0x22813F330,
	end:     0x1849505FC,
	release: 0x22813F3D0,
	tail:    0x222D566B4,
}
var poster273 = posterLayout{
	start:   0x21F7971A0,
	begin:   0x184B2F188,
	context: 0x18483E54C,
	layer:   0x220001B40,
	render:  0x1F636F1D0,
	send:    0x220000800,
	image:   0x184B2F190,
	claim:   0x220101260,
	end:     0x18499836C,
	release: 0x2200F6BA0,
	tail:    0x21F7973E4,
}

func posterSnapshotAt(t posterLayout) []uint32 {
	var w []uint32
	pc := func() uint64 { return t.start + 4*uint64(len(w)) }
	emit := func(words ...uint32) { w = append(w, words...) }
	addr := func(r uint32, a uint64) { emit(adrpAdd(pc(), r, a)) }
	call := func(a uint64) {
		if delta := int64(a - pc()); delta >= -1<<27 && delta < 1<<27 {
			emit(branch(pc(), a) | 0x80000000)
		} else {
			addr(16, a)
			emit(0xd63f0200) // blr x16
		}
	}
	emit(0x1E681920, 0x1E681941, 0x1E604102, 0x52800000) // d9/d8, d10/d8, d8, NO
	call(t.begin)                                        // UIGraphicsBeginImageContextWithOptions
	call(t.context)                                      // UIGraphicsGetCurrentContext
	emit(0xAA0003F3, 0xAA1803E0)                         // save context, view
	call(t.layer)                                        // layer
	emit(0xAA1303E2)
	addr(1, t.render) // renderInContext:
	call(t.send)      // objc_msgSend
	call(t.image)     // UIGraphicsGetImageFromCurrentImageContext
	call(t.claim)     // objc_claimAutoreleasedReturnValue
	emit(0xAA0003FC)
	call(t.end)     // UIGraphicsEndImageContext
	call(t.release) // objc_release_x24
	emit(branch(pc(), t.tail))
	return w
}

func posterInstanceURL() []uint32 {
	const classRef = 0x268127068
	page, _ := adrpAdd(0x222CE8D84, 8, classRef)
	return []uint32{
		cbz64(0x222CE8D74, 0, 0x222CE903C),
		0xAA0003F3,                                       // x19 holds the retained URL for the release after the call
		0xAA0003E2,                                       // x2 = contentsURL
		0xAA1403E3,                                       // x3 = version
		page, 0xF9400100 | ((classRef & 4095) / 8 << 10), // x0 = class
	}
}

const layeredIconPC = 0x1C2059ED8

// 24B156 ISShouldSkipCacheForIcon normally excludes all ISLayeredIcon
// images. The calendar includes the rendered date in its cache key and
// the clock hands are drawn separately. Keep the existing exclusions for
// Siri and other layered icons. Class, selector and type names are from
// the iPhone cache's Objective-C metadata and constant strings.
func layeredIconCache() []uint32 { return layeredIconCacheAt(icon272) }

type iconLayout struct {
	start    uint64
	classOf  uint64
	class    uint64
	typeID   uint64
	send     uint64
	claim    uint64
	clock    uint64
	calendar uint64
	compare  uint64
}

var icon272 = iconLayout{
	start:    layeredIconPC,
	classOf:  0x1C81195B0,
	class:    0x1EE7F8470,
	typeID:   0x1F62AE070,
	send:     0x1C8000800,
	claim:    0x1C81194C0,
	clock:    0x1E6F8A180,
	calendar: 0x1E8640E68,
	compare:  0x1C80023B0,
}
var icon273 = iconLayout{
	start:    0x1C30CAED8,
	classOf:  0x1C814F330,
	class:    0x1EE8241C0,
	typeID:   0x1F65EBCD0,
	send:     0x1C8000800,
	claim:    0x1C814F240,
	clock:    0x1E70E64D0,
	calendar: 0x1E87C83F0,
	compare:  0x1C8016CA0,
}

func layeredIconCacheAt(t iconLayout) []uint32 {
	var w []uint32
	pc := func() uint64 { return t.start + 4*uint64(len(w)) }
	emit := func(words ...uint32) { w = append(w, words...) }
	call := func(a uint64) { emit(branch(pc(), a) | 0x80000000) }

	emit(0xAA1303E0)                                    // x19 holds the icon
	call(t.classOf)                                     // objc_opt_class
	emit(adrpAdd(pc(), 8, t.class))                     // ISLayeredIcon
	emit(0xEB08001F)                                    // cmp x0, x8
	emit(0x54000001 | uint32((t.start+0x60-pc())/4)<<5) // b.ne: use cache
	emit(0xAA1303E0)
	emit(adrpAdd(pc(), 1, t.typeID))    // typeIdentifier
	call(t.send)                        // objc_msgSend
	call(t.claim)                       // objc_claimAutoreleasedReturnValue
	emit(0xAA0003F4)                    // x20 is released by the existing tail
	emit(cbz64(pc(), 20, t.start+0x68)) // no type: skip cache
	emit(adrpAdd(pc(), 2, t.clock))     // com.apple.application-icon.clock.base
	call(t.compare)                     // compare:
	emit(cbz64(pc(), 0, t.start+0x54))  // equal: skip the second comparison
	emit(0xAA1403E0)
	emit(adrpAdd(pc(), 2, t.calendar)) // com.apple.application-icon.calendar.base
	call(t.compare)
	emit(0xF100001F, 0x1A9F07F5) // cmp x0, #0; cset w21, ne
	emit(branch(pc(), t.start+0x6C))
	return w
}

var le = binary.LittleEndian

type mapping struct {
	addr, size, foff, sfoff, sfsize uint64
	initp                           uint32
}

// mappingTable is a cache's mapping table: count entries of entrySize bytes at off.
// The header's fields are the file's, so the table must be in the file to be read.
func mappingTable(b []byte, offPos, countPos, entrySize int) (uint32, uint32, error) {
	if len(b) < countPos+4 {
		return 0, 0, fmt.Errorf("cache header is too short")
	}
	off, count := le.Uint32(b[offPos:]), le.Uint32(b[countPos:])
	if uint64(off)+uint64(count)*uint64(entrySize) > uint64(len(b)) {
		return 0, 0, fmt.Errorf("mapping table out of range: %d entries at %#x in %d bytes", count, off, len(b))
	}
	return off, count, nil
}

// inFile says whether a mapping's contents and slide info are in the cache file b.
func (m mapping) inFile(b []byte) bool {
	return m.foff <= uint64(len(b)) && m.size <= uint64(len(b))-m.foff &&
		(m.sfsize == 0 || (m.sfoff <= uint64(len(b)) && m.sfsize <= uint64(len(b))-m.sfoff))
}

func slideMappings(b []byte) ([]mapping, error) {
	off, count, err := mappingTable(b, 0x138, 0x13c, 56)
	if err != nil || off == 0 {
		return nil, err
	}
	var out []mapping
	for i := uint32(0); i < count; i++ {
		p := b[off+i*56:]
		m := mapping{addr: le.Uint64(p), size: le.Uint64(p[8:]), foff: le.Uint64(p[16:]),
			sfoff: le.Uint64(p[24:]), sfsize: le.Uint64(p[32:]), initp: le.Uint32(p[52:])}
		if !m.inFile(b) {
			return nil, fmt.Errorf("cache mapping %d (at %#x) is out of range", i, m.addr)
		}
		out = append(out, m)
	}
	return out, nil
}

func plainMappings(b []byte) ([]mapping, error) {
	off, count, err := mappingTable(b, 0x10, 0x14, 32)
	if err != nil {
		return nil, err
	}
	var out []mapping
	for i := uint32(0); i < count; i++ {
		p := b[off+i*32:]
		m := mapping{addr: le.Uint64(p), size: le.Uint64(p[8:]), foff: le.Uint64(p[16:]), initp: le.Uint32(p[28:])}
		if !m.inFile(b) {
			return nil, fmt.Errorf("cache mapping %d (at %#x) is out of range", i, m.addr)
		}
		out = append(out, m)
	}
	return out, nil
}

func applySlideV5(b []byte, m mapping) (int, error) {
	if m.sfoff > uint64(len(b)) {
		return 0, fmt.Errorf("slide info out of range (mapping at %#x)", m.addr)
	}
	s := b[m.sfoff:]
	if len(s) < 24 {
		return 0, fmt.Errorf("short slide info (mapping at %#x)", m.addr)
	}
	version, pageSize, count := le.Uint32(s), le.Uint32(s[4:]), le.Uint32(s[8:])
	if version != 5 {
		return 0, fmt.Errorf("slide info v%d not handled (mapping at %#x)", version, m.addr)
	}
	if uint64(count)*2+24 > uint64(len(s)) {
		return 0, fmt.Errorf("slide info page table out of range (mapping at %#x)", m.addr)
	}
	if pageSize == 0 {
		return 0, fmt.Errorf("slide info page size is zero (mapping at %#x)", m.addr)
	}
	valueAdd := le.Uint64(s[16:])
	fixed := 0
	for page := uint32(0); page < count; page++ {
		start := le.Uint16(s[24+page*2:])
		if start == pageAttrNoRebase {
			continue
		}
		if uint64(page) > m.size/uint64(pageSize) {
			return fixed, fmt.Errorf("rebase page out of range (mapping at %#x)", m.addr)
		}
		offset := uint64(page)*uint64(pageSize) + uint64(start)
		if offset > m.size || m.size-offset < 8 {
			return fixed, fmt.Errorf("rebase chain out of range (mapping at %#x)", m.addr)
		}
		loc := m.foff + offset
		if loc > uint64(len(b)) || uint64(len(b))-loc < 8 {
			return fixed, fmt.Errorf("rebase chain out of range (mapping at %#x)", m.addr)
		}
		for {
			raw := le.Uint64(b[loc:])
			target := raw & (1<<34 - 1)
			next := (raw >> 52) & 0x7FF
			var value uint64
			if raw>>63 != 0 {
				value = valueAdd + target
			} else {
				value = (valueAdd + target) | ((raw>>34)&0xFF)<<56
			}
			le.PutUint64(b[loc:], value)
			fixed++
			if next == 0 {
				break
			}
			if next > (m.size-offset-8)/8 {
				return fixed, fmt.Errorf("rebase chain out of range (mapping at %#x)", m.addr)
			}
			offset += next * 8
			loc = m.foff + offset
		}
	}
	return fixed, nil
}

func rewriteTpidrro(b []byte, m mapping) int {
	n := 0
	for off := m.foff; off+4 <= m.foff+m.size; off += 4 {
		if w := le.Uint32(b[off:]); w&mrsTpidrroMask == mrsTpidrro {
			le.PutUint32(b[off:], movFromX18|(w&0x1F))
			n++
		}
	}
	return n
}

// With the address keys off (ikernel turns them off on a host that has them) an
// authenticated branch is the plain branch, a PAC/AUT leaves its register alone and LDRAA
// is a load from the unsigned address. A host without PAuth traps on each of them (ikernel
// then does it in software: kernel/isa_compat.cpp), and the cache has some 34 million of
// them, one in most functions' return: so they become their plain forms here, on every
// host. XPACD becomes a NOP too: the data pointers it strips were never signed (a canonical
// user address has nothing where the signature would be), and dyld4 strips one in each
// step of its loader lists (AuthenticatedValue). PACGA (a keyed hash: there is no plain
// form, and the key is ikernel's, drawn at each boot: ikernel rewrites a PACGA that traps
// to a branch into a stub of its own, docs/pacga.md), LDRAA whose offset no LDR takes and
// FJCVTZS are left; so is code outside the cache (dyld itself, the programs).
// Two more are rewritten only for a host without PAuth (Options.NoPauth), where each is a
// trap and ikernel does in software exactly what the plain form does; a host with PAuth
// runs them as they are. XPACI becomes a NOP: the compiler strips a code pointer to check
// it before a tail call. And the stubs between the images lose their BRAA (rewriteStubs).
// LDAPR (RCpc, Armv8.3) becomes LDAR, whose ordering is stronger, only for a host without
// RCpc (Options.Ldar): on one that has it LDAR would be the slower. The cache has some
// 166,000 of them.
// A host without LSE2 (Options.NoLse2) gets one check in each copy of objc_msgSend: see
// emptySlotCheck.
// PACGA is what the libraries check their own data with (libobjc's method caches,
// CoreFoundation's objects): one function stores the code, another makes it again from the same
// values and traps where it differs. How a processor computes it is its own affair, and the core
// types of some chips do not agree on it (pacga_linux_arm64.go): a thread that went on on another
// core found its data damaged. Some kernels give each thread a key of its own, with the same end.
// For such a host alone (Options.SoftPacga) it becomes a UDF, which no core runs and whose number
// names its registers: ikernel computes the code, with a key of its own, as it does where the
// processor has no PACGA (kernel/isa_compat.cpp).
// Only instruction sections are looked at: the cache's executable mappings also hold
// strings and constants, which a pattern of 19 fixed bits would match now and then.
const (
	machMagic64    = 0xFEEDFACF
	cpuTypeArm64   = 0x0100000C
	lcSegment64    = 0x19
	lcIDDylib      = 0xD
	sectInstrPure  = 0x80000000
	sectInstrSome  = 0x00000400
	insnNop        = 0xD503201F
	insnRet        = 0xD65F03C0
	insnRetaa      = 0xD65F0BFF
	insnRetab      = 0xD65F0FFF
	insnBr         = 0xD61F0000 // BLR: | 1<<21
	authBranchMask = 0xFFDFF800
	authBranchReg  = 0xD71F0800 // BRAA/BRAB/BLRAA/BLRAB Xn, Xm
	authBranchZero = 0xD61F0800 // BRAAZ/BRABZ/BLRAAZ/BLRABZ Xn (Rm = 31)
	pacAutMask     = 0xFFFFE000
	pacAut         = 0xDAC10000 // PACIA..AUTDB Xd, Xn
	pacAutZero     = 0xDAC12000 // PACIZA..AUTDZB Xd (Rn = 31)
	xpacdMask      = 0xFFFFFFE0
	xpacd          = 0xDAC147E0 // XPACD Xd
	xpaci          = 0xDAC143E0 // XPACI Xd
	stubLoad       = 0xF9400230 // LDR X16, [X17]
	stubBranch     = 0xD71F0A11 // BRAA X16, X17
	ldraaMask      = 0xFF200400
	ldraa          = 0xF8200400 // LDRAA/LDRAB Xt, [Xn, #imm]{!}
	ldrUnsignedOff = 0xF9400000 // LDR Xt, [Xn, #imm12*8]
	ldurUnscaled   = 0xF8400000 // LDUR Xt, [Xn, #imm9]
	ldrPreIndex    = 0xF8400C00 // LDR Xt, [Xn, #imm9]!
	ldaprMask      = 0x3FFFFC00
	ldapr          = 0x38BFC000 // LDAPR{B,H} Wt/Xt, [Xn] (size in bits 31:30)
	ldar           = 0x08DFFC00 // LDAR{B,H} Wt/Xt, [Xn]
	bucketLoad     = 0xA8FF25B1 // LDP X17, X9, [X13], #-16
	bucketCompare  = 0xEB01013F // CMP X9, X1
	bucketSign     = 0xCA01014A // EOR X10, X10, X1
	branchCondMask = 0xFF00001F
	branchNE       = 0x54000001 // B.NE label
	cbzX9          = 0xB4000009 // CBZ X9, label
	pacgaMask      = 0xFFE0FC00
	pacga          = 0x9AC03000 // PACGA Xd, Xn, Xm|SP
	udfPacga       = 0x00008000 // UDF #(1<<15 | m<<10 | n<<5 | d): PACGA for ikernel to do
)

// emptySlotCheck is what the word at off becomes on a host without LSE2, or 0 where it stays.
// A method cache's entry is 16 bytes, the method's address and its selector. libobjc fills an
// empty one with a single STP, and objc_msgSend and its kin read it with a single LDP, with no
// lock: that needs the 16 bytes to be seen whole, which only LSE2 (Armv8.4) promises. Without
// it the new selector can be read with the old address, 0, and the call jumps there.
//
//	    ldp  x17, x9, [x13], #-16
//	    cmp  x9, x1
//	    b.ne next
//	hit: eor x10, x10, x1    <- becomes cbz x17, miss
//	    ...
//	next: cbz x9, miss
//
// The EOR is the first half of the value that checks the address's signature. Those checks are
// in their plain forms (plainPauth), so nothing uses it. The function's second loop branches
// back to hit, so one check does for both. An address read with no selector goes to miss as it
// is, and _cache_getImp has such a check of its own. start and end are the section's.
func emptySlotCheck(b []byte, off, start, end uint64) uint32 {
	if le.Uint32(b[off:]) != bucketSign || off < start+12 ||
		le.Uint32(b[off-12:]) != bucketLoad || le.Uint32(b[off-8:]) != bucketCompare {
		return 0
	}
	target := func(at uint64, w uint32) uint64 { return at + uint64(int64(int32(w<<8)>>13)*4) } // imm19
	bne := le.Uint32(b[off-4:])
	if bne&branchCondMask != branchNE {
		return 0
	}
	next := target(off-4, bne)
	if next < start || next+4 > end {
		return 0
	}
	cbz := le.Uint32(b[next:])
	if cbz&branchCondMask != cbzX9 {
		return 0
	}
	return cbz64(off, 17, target(next, cbz))
}

// plainLdapr is LDAPR's LDAR, or 0 where w is no LDAPR.
func plainLdapr(w uint32) uint32 {
	if w&ldaprMask != ldapr {
		return 0
	}
	return ldar | w&0xC00003FF
}

// softPacga is the UDF that stands for w, or 0 where w is no PACGA.
func softPacga(w uint32) uint32 {
	if w&pacgaMask != pacga {
		return 0
	}
	return udfPacga | (w>>16&0x1F)<<10 | w&0x3FF
}

// plainPauth is w's plain form, or 0 where w is none of the rewritten ones.
func plainPauth(w uint32) uint32 {
	switch {
	case w == insnRetaa || w == insnRetab:
		return insnRet
	case w&authBranchMask == authBranchReg,
		w&authBranchMask == authBranchZero && w&0x1F == 0x1F:
		return insnBr | w&(1<<21) | w&(0x1F<<5)
	case w&pacAutMask == pacAut,
		w&pacAutMask == pacAutZero && (w>>5)&0x1F == 0x1F,
		w&xpacdMask == xpacd:
		return insnNop
	case w&ldraaMask == ldraa:
		rn, rt := (w>>5)&0x1F, w&0x1F
		off := (int32((w>>12)&0x1FF) - int32((w>>13)&0x200)) * 8 // S:imm9, signed, in bytes
		switch {
		case w&(1<<11) != 0: // pre-index, written back
			if rn == rt || off < -256 || off > 255 {
				return 0
			}
			return ldrPreIndex | uint32(off)&0x1FF<<12 | rn<<5 | rt
		case off >= 0:
			return ldrUnsignedOff | uint32(off/8)<<10 | rn<<5 | rt
		case off >= -256:
			return ldurUnscaled | uint32(off)&0x1FF<<12 | rn<<5 | rt
		}
	}
	return 0
}

// Images whose code checks itself: corecrypto's FIPS self-test at start-up hashes its own
// __TEXT and fails on any change to it (launchd then stops the boot).
var codeKeep = map[string]bool{"/usr/lib/system/libcorecrypto.dylib": true}

// rewriteStubs rewrites the stubs of an executable mapping that holds no image. A call
// from one image to another goes through a stub, which loads the target from the caller's
// __auth_got and ends in BRAA X16, X17; the cache moves the stubs out of the images into
// mappings of their own, with no Mach-O header and so no section to tell code from data.
// Only the stub's last two instructions together are matched (64 fixed bits).
func rewriteStubs(b []byte, m mapping) int {
	n := 0
	for off, end := m.foff, m.foff+m.size; off+8 <= end; off += 4 {
		if le.Uint32(b[off:]) == stubLoad && le.Uint32(b[off+4:]) == stubBranch {
			le.PutUint32(b[off+4:], plainPauth(stubBranch))
			n++
		}
	}
	return n
}

// rewriteCode rewrites the instruction sections of the images whose Mach-O header lies in
// the executable mapping m (an image's __TEXT, header first, is in one mapping), and for
// a host without PAuth the stubs of a mapping without any. Collect TPIDRRO_EL0 reads
// on the same pass, before rewriteTpidrro makes them indistinguishable from ordinary moves.
func rewriteCode(b []byte, m mapping, o Options, tsd *[]uint64) int {
	n, images := 0, 0
	end := m.foff + m.size
	for h := m.foff; h+32 <= end; h += 0x1000 {
		if le.Uint32(b[h:]) == machMagic64 && le.Uint32(b[h+4:]) == cpuTypeArm64 {
			images++
			n += rewriteImage(b, m, h, o, tsd)
		}
	}
	if images == 0 && o.NoPauth {
		n += rewriteStubs(b, m)
	}
	return n
}

// rewriteImage rewrites the instruction sections, as far as they lie in m, of the image whose
// Mach-O header is at h in the file.
func rewriteImage(b []byte, m mapping, h uint64, o Options, tsd *[]uint64) int {
	n, end := 0, m.foff+m.size
	ncmds, cmdsEnd := le.Uint32(b[h+16:]), h+32+uint64(le.Uint32(b[h+20:]))
	if cmdsEnd > end {
		return 0
	}
	// The load commands: (offset, cmd, size) of each that fits.
	var cmds [][3]uint64
	for i, lc := uint32(0), h+32; i < ncmds && lc+8 <= cmdsEnd; i++ {
		cmd, size := le.Uint32(b[lc:]), uint64(le.Uint32(b[lc+4:]))
		if size < 8 || lc+size > cmdsEnd {
			break
		}
		cmds = append(cmds, [3]uint64{lc, uint64(cmd), size})
		lc += size
	}
	if codeKeep[installName(b, cmds)] {
		return 0
	}
	for _, c := range cmds {
		lc, size := c[0], c[2]
		if c[1] != lcSegment64 || size < 72 {
			continue
		}
		seg, sizeVM := le.Uint64(b[lc+24:]), le.Uint64(b[lc+32:])
		executable := le.Uint32(b[lc+60:])&4 != 0
		nsects := uint64(le.Uint32(b[lc+64:]))
		for s := lc + 72; s+80 <= lc+size && nsects > 0; s, nsects = s+80, nsects-1 {
			addr, ssize, flags := le.Uint64(b[s+32:]), le.Uint64(b[s+40:]), le.Uint32(b[s+64:])
			if flags&(sectInstrPure|sectInstrSome) == 0 || addr < m.addr || ssize > m.size || addr-m.addr > m.size-ssize {
				continue
			}
			record := tsd != nil && executable && flags&sectInstrPure != 0 && addr&3 == 0 &&
				addr >= seg && ssize <= sizeVM && addr-seg <= sizeVM-ssize
			from := m.foff + addr - m.addr
			for off := from; off+4 <= from+ssize; off += 4 {
				w := le.Uint32(b[off:])
				if record && w&mrsTpidrroMask == mrsTpidrro && w&31 != 31 {
					*tsd = append(*tsd, (addr+off-from)<<5|uint64(w&31))
				}
				p := plainPauth(w)
				if p == 0 && o.NoPauth && w&xpacdMask == xpaci {
					p = insnNop
				}
				if p == 0 && o.Ldar {
					p = plainLdapr(w)
				}
				if p == 0 && o.NoLse2 {
					p = emptySlotCheck(b, off, from, from+ssize)
				}
				if p == 0 && o.SoftPacga {
					p = softPacga(w)
				}
				if p != 0 {
					le.PutUint32(b[off:], p)
					n++
				}
			}
		}
	}
	return n
}

// installName is the image's LC_ID_DYLIB name, or "".
func installName(b []byte, cmds [][3]uint64) string {
	for _, c := range cmds {
		lc, size := c[0], c[2]
		if c[1] != lcIDDylib || size < 24 {
			continue
		}
		at := uint64(le.Uint32(b[lc+8:]))
		if at >= size {
			return ""
		}
		name := b[lc+at : lc+size]
		if i := bytes.IndexByte(name, 0); i >= 0 {
			name = name[:i]
		}
		return string(name)
	}
	return ""
}

// The same two patches for the QuartzCore of watchOS 27.2 (24S118, Watch7,1). The words this
// list replaces are kept beside the cache (restoreFile), and ikernel puts them back at load
// where the GPU's host runs (kernel/loader.cpp).
var watchCodePatches = []codePatch{
	// The window server's two (windowServerPatches below counts them).
	{addr: 0x183ACA964, expect: []uint32{0xD503237F}, words: []uint32{branch(0x183ACA964, 0x183DB7730)}},
	{addr: 0x183E08B14, words: []uint32{0xD2800000, 0xD65F03C0}},
	// NanoTimeKit: without a Metal device every face is unavailable (NTKFaceStyleIsAvailable
	// asks NTKGPUIsEnabled first), and the face gallery's loading is not written for that: a
	// bundle's default face is nil, an array is made of its options, and ClockFace ends on
	// the exception, again at each start, a few seconds apart, so the face flickers. The block
	// that loads one bundle's gallery faces (-[NTKFacesBundleArrayGalleryCollection
	// loadFaces]'s) returns at once: the gallery is empty where no face could be added
	// anyway.
	{addr: 0x1C3C03CFC, expect: []uint32{0xD503237F}, words: []uint32{0xD65F03C0}},
}

// iOS 18.6.2 (22G100): the window server's two, for a boot without a GPU, as the
// watch's above. Every iPhone cache of this build has the same QuartzCore layout;
// none of codePatches' others has been looked for in these caches.
const phone18CacheUUID = "e8c275c2b8ac307592b611fa15d0b5c3"

var phone18CodePatches = []codePatch{
	{addr: 0x18476B7C4, expect: []uint32{0xD503237F}, words: []uint32{branch(0x18476B7C4, 0x1849CF1A0)}},
	{addr: 0x18488CFE4, words: []uint32{0xD2800000, 0xD65F03C0}},
}

// Upstream 2b2bfecc adds two patches that are needed with a GPU as well, verified on the
// iPhone 14 / 14 Plus shared cache (phone18CacheUUID): CoreBrightness reports no rear light
// sensor, and CameraUI skips its unavailable GPU binary archive. Other iOS 18 caches keep
// phone18CodePatches: their addresses for these two are not checked.
var phone18CrashCodePatches = []codePatch{
	{addr: 0x18476B7C4, expect: []uint32{0xD503237F}, words: []uint32{branch(0x18476B7C4, 0x1849CF1A0)}},
	{addr: 0x18488CFE4, words: []uint32{0xD2800000, 0xD65F03C0}},
	{addr: 0x1BA699294, expect: []uint32{0xD503237F}, words: []uint32{0x52800000, 0xD65F03C0}, withGPU: true},
	{addr: 0x1E512DA30, expect: []uint32{0x52800023}, words: []uint32{0x52800003}, withGPU: true},
}

// iPhone 15,2 and 15,3 (A16) put the same two functions 0x4000 further on.
var phone18ProCodePatches = []codePatch{
	{addr: 0x18476F7C4, expect: []uint32{0xD503237F}, words: []uint32{branch(0x18476F7C4, 0x1849D31A0)}},
	{addr: 0x184890FE4, words: []uint32{0xD2800000, 0xD65F03C0}},
}

// macOS 27.2.1 (26B131, MacBookAir10,1).
const macCacheUUID = "c208f2eb29b03d9eba5645fd90e37b16"
const macNativeGlyphAddr = 0x18F2F57EC

// libsystem_malloc's xzone pointer-range reservation
// probes a fixed 40-bit address (0x7180000000 + 24 GiB), where 39-bit Android hosts map
// Bionic/linker64/stack, so fixed mach_vm_map returns KERN_NO_SPACE (3). Clearing the
// strict-abort flag lets libmalloc take its built-in fallback cleanly. Unlike
// watchCodePatches, this patch is required with and without a GPU and is never restored.
var macCodePatches = []codePatch{
	{addr: 0x181E8C00C, expect: []uint32{0x39556108}, words: []uint32{0x52800008}},

	// CoreUI's metric-centred symbol glyphs: use the existing native-size
	// rasterizer for small glyphs too (mov w26, #0). The 2x bitmap is valid,
	// but its Core Image downsample returns transparent pixels on the guest
	// Metal path. IconServices then caches just the coloured enclosure.
	// Choose the scale before CoreUI computes both the transform and the bounds.
	{addr: macNativeGlyphAddr, sum: "e10ae31aa3d6786c60df39869a99d9d07b89b7a79a6041fd6940598a83edd1a0", words: []uint32{0x5280001A}},

	// QuartzCore's vibrant text (CA::OGL::render_vibrant_color_matrix) loses its layer's
	// opacity in a window drawn into a kept copy: copying the backdrop sets the current
	// color to 1, and the function reads it only after that, so the sidebar labels of an
	// unfocused Finder window stay bright. Read the color from the graphics state, as the
	// caller (emit_filter) does: ldr x8, [x19, #0x2d8]; ldr d1, [x8, #0x20].
	{addr: 0x18DEB6E6C, sum: "8827bb009e0a8b6285424166efa0775023ce98505b067fdfddf8131cb9ad65ca", words: []uint32{0xF9416E68, 0xFD401101}},
}

// visionOS 27.2.1 (24N124, N301AP). Display compatibility and simulated input
// sites adapted from Dennis Aleynikov, tiann/iDroid#3576, f04eb4f3 (GPL-3.0-or-later).
// In particular no pointing events are delivered by the physical headset driver.
var visionCodePatches = []codePatch{
	// No Bora MSG frame clock. Use the non-MSG scheduling path.
	{addr: 0x25A636204, sum: "59f6578039ee28cd7c0a6ddd95b2f110cb87461440d24b9fbaa903076d112d45", words: []uint32{0x52800000, 0xD65F03C0}},
	{addr: 0x25A636280, sum: "fab6546beb41e1491b7057f2f410fd469df582e4eb1aa8ca183e796b6493689d", words: []uint32{0x52800000, 0xD65F03C0}},
	{addr: 0x25A5EBE18, sum: "028031523364a1d7f4d2782ab1e913ccbb5ffd34e5bda5551aff36d87d300d9f", words: []uint32{branch(0x25A5EBE18, 0x25A5EBE30)}},
	// CVCalibration can return no result for a virtual panel. Let the
	// display mode manager consume the empty calibration value.
	{addr: 0x1D70EF03C, sum: "c74aa1994ee5892bb5c765a9a733bc01705b903ad946923b3cbc6a8dfbdb4afb", words: []uint32{branch(0x1D70EF03C, 0x1D70EF028)}},
	// There is no depth-camera stream. Return an empty depth processor
	// to RealitySimulation instead of constructing FusedDepth's tracker.
	{addr: 0x1D439E130, sum: "c8e79cf1c9b3b14c65f6448d72a9a83e0fa02ae02687ca9d78e548462a5256e2", words: []uint32{0xA9007F1F, branch(0x1D439E134, 0x1D439E1D4)}},
	// The second FusedDepth factory (CoreRE+0x11c6448) returns the
	// same empty result using the caller's indirect result register.
	{addr: 0x1D4298448, sum: "833815e35c3412aa91317bcf4c98e683f6c8d43e2838dac4a7754ca0c32abf66", words: []uint32{0xA9007D1F, 0xD65F03C0}},
	// With no SLAM pose stream, use ARKit's fixed head pose fallback.
	{addr: 0x2B662850C, sum: "9fdfc341010f45bc45c782f0fa83155c3e4fb94f8ededa30cb00cc1f51cc12c8", words: []uint32{0xD65F03C0, 0xD503201F}},
	{addr: 0x2B666E6A4, sum: "0ccd411a49940b4907ebf7e898344c18249e8141f3766668e69b316f234ffc19", words: []uint32{0xB98A5108, 0x8B080008, 0xD503201F}},
	{addr: 0x2B675D03C, sum: "30a4cfbd71e1295e9de30262d31a73729ef05b60be0e1f995c17bfe841db328d", words: []uint32{0xB98A5108, 0x8B080000, 0xD503201F}},
	{addr: 0x2B675D04C, sum: "dbf84fc27104df11499083d5cab9e45e0da6ebeb4768f481ace61a7bea229f96", words: []uint32{0x52800000, 0xD65F03C0}},
	// RealitySimulation's simulated headset, digitizer-to-gaze and
	// digitizer-to-hand converters, pointer, placement and tracking.
	{addr: 0x25F250AE4, sum: "6568438e8eece4365e147df5e56d4529e4bbeb49fa2baba9145b279084ed6968", words: []uint32{0x52800000}},
	{addr: 0x25F250B44, sum: "f28386d59dbb578364587337e41d7164b9db371180265f0cf8fbdae2c555d563", words: []uint32{0x52800000}},
	{addr: 0x25F1AF718, sum: "69d15241a7d75b5ef8bd850e56dfac47a7139c839973161e74efd785d1c2bce6", words: []uint32{0x52800000}},
	{addr: 0x25F1AF8B0, sum: "9a78119cd8af1470f3221b5a63f30f9538f3ffc5fa8070dd97f31d42b71be3f9", words: []uint32{0x52800000}},
	{addr: 0x25F17855C, sum: "db08609fc595dc6acfba75e2bb1c616a305594de5664cecad6d95d2829f08347", words: []uint32{0x52800000}},
	{addr: 0x25F1E4540, sum: "baee52f3dcb0f4453a6a9cce822783fb5df301ecc604b1b97f9d440a32b87d36", words: []uint32{0x52800000}},
	{addr: 0x25F1E4884, sum: "9e94266486469b545ef32b41e721f92740f0fe6dfaa2f7edb96a24db0dfd62a2", words: []uint32{0x52800000}},
	{addr: 0x25F251CA8, sum: "5e0378017f6834e1d266c1ca195b3032f1f4df1e06245c7a3dec6df9dbc34637", words: []uint32{0x52800000}},
	{addr: 0x25F26A338, sum: "1e31da8262d864f5bd6ec90b2f3d0a26de9ccb89e050dcbd49fd2e232df0909e", words: []uint32{0x52800000}},
	{addr: 0x25F1FAA38, sum: "c85681e495f2c9f592fca4f88b1c32f77e19491bb10d07d2257cb47e5178bcd8", words: []uint32{0x52800000}},
	{addr: 0x25F17D97C, sum: "122e8ab0cd4d2e28ecd619a8d0325f439f402887d6bc042a3445cc78479fb962", words: []uint32{0x52800000}},
	{addr: 0x25F198D98, sum: "3c6769fb0e0ee6d5dd4ceb37921f32823f5f6661a02ebca549ee2425e41082dd", words: []uint32{0x52800000}},
	{addr: 0x25F2618B8, sum: "984a678f8a651ade0963c6bd1020dd065757ba65fa14369a24e890c6dc2cab43", words: []uint32{0x52800000}},
	{addr: 0x25F2618E8, sum: "05bf4a12bafc0953c50e4da5c14b2f7a6f03544a71acab8ff5d362d0ea54f468", words: []uint32{0x52800000}},
	{addr: 0x25F1DDA34, sum: "826222abd630f7722827ed4fc96e41ef7f0137e4caa4800b04b95206ba3aca64", words: []uint32{0x52800000}},
	{addr: 0x25F1E2CC4, sum: "417a5965559a67b36b1835824124c53fd3cd78381377070d8e51dd560daaab80", words: []uint32{0x52800000}},
	{addr: 0x25F26D194, sum: "a91528ddb976ec9cd4931bd8208fa53372051681d3278649c077cd3b71ccaded", words: []uint32{0x52800000}},
	{addr: 0x25F26D1A8, sum: "c2b399d8c53cbfcb56affd34e7ec37fe8f164feb01b3fcb655cb853471682355", words: []uint32{0x52800000}},
	{addr: 0x25F2780F8, sum: "e0b0a24f1b0ae66ae962019a58f19d894979e07b0b40fb8863d169470a43e519", words: []uint32{0x52800000}},
	{addr: 0x25F2789F0, sum: "c456e20eb2c5f8abad93a4b10fd78fdd15c23ec9813a467f8ad155048c83c898", words: []uint32{0x52800000}},
	{addr: 0x25F25C1C4, sum: "8d35b3e080ae717046fb25614c0435ce2d37e0ff0e95e72107530ee11eb40024", words: []uint32{0x52800000}},
	{addr: 0x25F207804, sum: "c228f47b03fb579ca19a3e6db88bd2343c51629361c2b97fe5638f93b8225c31", words: []uint32{0x52800000}},
	{addr: 0x25F20A8D4, sum: "fecbf9c923c767728875eb546fd88662b06ab8b88cd6cbb3ea7e1a4b97b604a9", words: []uint32{0x52800000}},
	{addr: 0x25F20C4A8, sum: "0abfe97e20b43917647b1e9a81ecdec1fb84246640077eb062cd365bf3fdf0d0", words: []uint32{0x52800000}},
}

// Offsets relative to wakeboardd, validated separately in vision.go.
var visionDisplayPatches = []codePatch{
	// V201 framebuffer compositor.
	{addr: 0xBEE28, sum: "57f59729ec761b27934f79b4ec04d51eb969da15f15bd013a76daaab091ca91d", words: []uint32{0x52800040, 0xD65F03C0}},
	// RgfxSharedEvent implementation of MTLSharedEvent.
	{addr: 0xB8704, sum: "c82508a3d3a77a42ed4e99076c2da524dd3d7e48eceff2502d064747b2132e69", words: []uint32{0xAA1403E0, 0x9400574C, 0xAA0003F6, 0x1400000B}},
	{addr: 0xB8798, sum: "6ed887985167b15ce87d0c50c5f2458d7ea4e59b092166211148bba3f7ce69f1", words: []uint32{0xF9400400, 0xD0000348, 0xF9405101, 0x14005B49, 0xD503201F, 0xD503201F}},
	{addr: 0xB87B0, sum: "8fbdf4d554dcb0f6a5289f481c5f8ab9cc3a48d6ce9c9c0acbd6bcda902ecff1", words: []uint32{0xAA0103E2, 0xF9400400, 0xD0000348, 0xF9405501, 0x14005B42, 0xD503201F, 0xD503201F}},
	// Monocular layer opacity and selection.
	{addr: 0x47830, sum: "c454da75a8e3a8e3d58bab829d455ecd608c77c94c8f125464a0d2a9ff6397ba", words: []uint32{0x1E2E1000}},
	{addr: 0x4F5D8, sum: "88a4402565d28731f595555b13acca71f700c72f80ddc1a67693e38f68ddaac1", words: []uint32{0x2A1A03E8, 0xD503201F, 0xD503201F}},
}

// The patches of the caches that have their own, by the UUID in the main file's header;
// every other cache gets codePatches, which fail on a cache they were not made for.
var patchesByCache = map[string][]codePatch{
	phone273CacheUUID: phone273CodePatches(),
	visionCacheUUID:   visionCodePatches,
	// Apple TV and HomeView use the GPU. Only generic cache preparation applies.
	"547d8c2fd4093c43925b559e06c4c148": nil, // HomeAccessory17,1 24V669
	"ea61f97a47773ae1b13f1679d66c1aba": nil, // AppleTV14,1 24K312
	"5d2c3c24243038ad87c8de1e45cab89c": watchCodePatches,
	macCacheUUID:                       macCodePatches,
	phone18CacheUUID:                   phone18CodePatches,
	phone13ProMax18CacheUUID:           phone18CodePatches,
	phoneSE318CacheUUID:                phone18CodePatches,
	phone14Pro18CacheUUID:              phone18ProCodePatches,
}

// Caches whose own patches are CPU-only GPU disables that ikernel restores when a GPU is
// present (via idroid-restore / idroid-restore-apps).
var restoreForGPUByCache = map[string]bool{
	"5d2c3c24243038ad87c8de1e45cab89c": true,
	phone18CacheUUID:                   true,
	phone13ProMax18CacheUUID:           true,
	phoneSE318CacheUUID:                true,
	phone14Pro18CacheUUID:              true,
}

// cacheUUID is the UUID, in hex, in the main file's header of the cache in dir; "" where there is
// no cache.
func cacheUUID(dir string) string {
	f, err := os.Open(filepath.Join(dir, "dyld_shared_cache_arm64e"))
	if err != nil {
		return ""
	}
	defer f.Close()
	var uuid [16]byte
	if _, err := f.ReadAt(uuid[:], 0x58); err != nil {
		return ""
	}
	return hex.EncodeToString(uuid[:])
}

// selectCodePatches chooses the patches for the cache in dir, for the calls that follow.
// activeCacheUUID is the cache selectCodePatches last identified ("" where unknown): the
// camera patch state is valid for that cache alone.
var activeCacheUUID string

func checkPhoneCache(dir, device, build string) error {
	f, err := os.Open(filepath.Join(dir, "dyld_shared_cache_arm64e"))
	if err != nil {
		return err
	}
	defer f.Close()
	var uuid [16]byte
	if _, err = f.ReadAt(uuid[:], 0x58); err != nil {
		return err
	}
	if r, ok := phoneProfiles[device][build]; !ok || hex.EncodeToString(uuid[:]) != r.uuid {
		return fmt.Errorf("unexpected shared cache %x for %s %s", uuid, device, build)
	}
	return nil
}

func selectCodePatches(dir string) {
	activeCameraPatchParams = cameraPatchParamsForCacheDir(dir)
	activeCacheUUID = ""
	macBluetoothAudio = 0
	activePatches = nil // those for the iPhone's cache alone only once it is known to be that
	for _, p := range codePatches {
		if !p.phone {
			activePatches = append(activePatches, p)
		}
	}
	replaced.Lock()
	replaced.uuid, replaced.words = "", map[uint64]uint32{}
	replaced.pending = nil
	replaced.Unlock()
	f, err := os.Open(filepath.Join(dir, "dyld_shared_cache_arm64e"))
	if err != nil {
		return
	}
	defer f.Close()
	uuid := make([]byte, 16)
	if _, err := f.ReadAt(uuid, 0x58); err != nil {
		return
	}
	activeCacheUUID = fmt.Sprintf("%x", uuid)
	id := cacheLayout(activeCacheUUID)
	if id == phoneCacheUUID {
		activePatches = codePatches
	} else if id == padCacheUUID {
		for _, p := range codePatches {
			if p.phone && p.alsoPad {
				activePatches = append(activePatches, p)
			}
		}
	}
	if p, ok := patchesByCache[id]; ok {
		activePatches = p
		if id == macCacheUUID {
			const audio = "/System/Library/PrivateFrameworks/BluetoothAudio.framework/Versions/A/BluetoothAudio"
			if addrs, err := imageAddresses(f.Name(), []string{audio}); err == nil && len(addrs) == 1 {
				macBluetoothAudio = addrs[0]
			}
		}
		if id == visionCacheUUID || id == phone273CacheUUID {
			replaced.Lock()
			replaced.pending = make(map[uint64]bool, len(p))
			for _, site := range p {
				if site.cpuSubcache != "" {
					continue // verified by saveCPUOverlay
				}
				replaced.pending[site.addr] = true
			}
			replaced.Unlock()
		}
		if restoreForGPUByCache[id] {
			replaced.Lock()
			replaced.uuid = activeCacheUUID
			replaced.words = map[uint64]uint32{}
			replaced.Unlock()
		}
	}
	if p, ok := phoneCachePatches(activeCacheUUID); ok {
		activePatches = p
	}
	if activeCacheUUID == phone18CacheUUID {
		// The two crash patches are verified on the shared iPhone 14 / 14 Plus cache;
		// iPhone 13 Pro Max and SE 3 share cacheLayout with it but keep the base pair.
		activePatches = phone18CrashCodePatches
	}
	// Keep generated patches and static slices independent. prepareCache
	// filters the active set in place before the inventory pass.
	if id == phoneCacheUUID || id == phone273CacheUUID {
		t := camera272
		if id == phone273CacheUUID {
			t = camera273
		}
		activePatches = slices.Clone(activePatches)
		activePatches = append(activePatches, t.cameraCapabilityPatches(activeCameraPatchParams)...)
		activePatches = append(activePatches, t.camera4kPatches(activeCameraPatchParams)...)
	}
}

// What the patches of a cache with a list of its own replaced, by address: the words that
// were in this copy of the firmware, kept on the device beside the cache so that ikernel can
// put them back for a system with a GPU. They are never in this repository: the file is made
// from the user's firmware when it is prepared. A cache patched by an fwprep that kept no
// such file has none (a patch already made tells nothing of what was there), and is not
// restored: its system draws on the CPU as before, until its firmware is installed again.
//
//	uuid 5d2c3c24243038ad87c8de1e45cab89c     the cache's, from its header
//	183aca964 xxxxxxxx                        address and word, hexadecimal, one a line
const restoreFile = "idroid-restore"

var replaced struct {
	sync.Mutex
	uuid    string // "" where the cache has no list of its own: nothing is kept
	words   map[uint64]uint32
	pending map[uint64]bool // mandatory cache sites, including already applied ones
}

// saveReplaced adds what this run's patches replaced to dir's restoreFile. A word the file
// already has for the cache stays: it is the firmware's.
func saveReplaced(dir string) error {
	replaced.Lock()
	defer replaced.Unlock()
	if replaced.uuid == "" || len(replaced.words) == 0 {
		return nil
	}
	path := filepath.Join(dir, restoreFile)
	words := map[uint64]uint32{}
	for a, w := range replaced.words {
		words[a] = w
	}
	if b, err := os.ReadFile(path); err == nil {
		lines := strings.Split(string(b), "\n")
		if len(lines) > 0 && lines[0] == "uuid "+replaced.uuid {
			for _, l := range lines[1:] {
				var a uint64
				var w uint32
				if n, _ := fmt.Sscanf(l, "%x %x", &a, &w); n == 2 {
					words[a] = w
				}
			}
		}
	}
	addrs := make([]uint64, 0, len(words))
	for a := range words {
		addrs = append(addrs, a)
	}
	sort.Slice(addrs, func(i, j int) bool { return addrs[i] < addrs[j] })
	var out strings.Builder
	fmt.Fprintf(&out, "uuid %s\n", replaced.uuid)
	for _, a := range addrs {
		fmt.Fprintf(&out, "%x %08x\n", a, words[a])
	}
	return writeFileAtomic(path, []byte(out.String()))
}

// A GPU that draws for the apps but not for the window server (ikernel's `--gpu-not
// backboardd`: a host that took the device under metal2vulkan's small floor, whose
// translator refuses the two-plane blends the watch's window server composites with) gets
// back only the words that are not the window server's: those of restoreFile but the first
// windowServerPatches patches' of the cache's list, in a file of the same form beside it.
const appsRestoreFile = "idroid-restore-apps"

const windowServerPatches = 2

// saveAppsRestore writes dir's appsRestoreFile from its restoreFile, where there is one for
// a cache with a list of its own.
func saveAppsRestore(dir string) error {
	b, err := os.ReadFile(filepath.Join(dir, restoreFile))
	if err != nil {
		return nil
	}
	lines := strings.Split(strings.TrimRight(string(b), "\n"), "\n")
	if !strings.HasPrefix(lines[0], "uuid ") {
		return nil
	}
	id := strings.TrimPrefix(lines[0], "uuid ")
	patches, ok := patchesByCache[id]
	if !ok || !restoreForGPUByCache[id] || len(patches) < windowServerPatches {
		return nil
	}
	server := map[uint64]bool{}
	for _, p := range patches[:windowServerPatches] {
		for i := range p.words {
			server[p.addr+uint64(i)*4] = true
		}
	}
	out := lines[0] + "\n"
	for _, l := range lines[1:] {
		var a uint64
		var w uint32
		if n, _ := fmt.Sscanf(l, "%x %x", &a, &w); n == 2 && !server[a] {
			out += l + "\n"
		}
	}
	path := filepath.Join(dir, appsRestoreFile)
	if old, err := os.ReadFile(path); err == nil && string(old) == out {
		return nil
	}
	return writeFileAtomic(path, []byte(out))
}

// saveRestoreFiles writes both files for the cache in dir, after its patches were made: a
// fresh preparation and a later run of the patches alone leave the same two.
func saveRestoreFiles(dir string) error {
	// A truncated set of subcaches can have a valid main UUID. Do not
	// acknowledge the display and input update unless every site was found.
	for addr := range replaced.pending { // all cache workers have joined
		return fmt.Errorf("missing shared cache mapping at %#x (cache %s)", addr, activeCacheUUID)
	}
	if err := saveCPUOverlay(dir); err != nil {
		return err
	}
	if err := saveReplaced(dir); err != nil {
		return err
	}
	return saveAppsRestore(dir)
}

// The phone and pad have different UIKit addresses. Only include explicitly
// verified targets on the pad. The overlays modify private mappings only:
// snapshots depend on the window server, app rendering on whether the process
// itself has Metal. Those can differ on the same boot.
const phoneCacheUUID = "2031cc2ca338374fac86d04d7e4b2b5c"
const padCacheUUID = "a9b5c49dec3a39079f126fb734da05a1"
const cpuFile = "idroid-cpu"
const cpuAppsFile = "idroid-cpu-apps"

// For what a system needs with a GPU as well: the patches ikernel makes in each process's own
// copy of the cache on iOS, whatever draws the window server (kernel/loader.cpp).
const alwaysFile = "idroid-always"

// Also runs on an existing install from fwprep job. Only read the
// subcaches the overlay uses, and never rebase or modify them.
func saveCPUOverlay(dir string) error {
	main := filepath.Join(dir, "dyld_shared_cache_arm64e")
	f, err := os.Open(main)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	var uuid [16]byte
	_, err = f.ReadAt(uuid[:], 0x58)
	f.Close()
	id := hex.EncodeToString(uuid[:])
	layout := cacheLayout(id)
	if err != nil || (layout != phoneCacheUUID && layout != phone273CacheUUID && layout != padCacheUUID) {
		return nil
	}
	if layout == phoneCacheUUID || layout == phone273CacheUUID {
		return errors.Join(saveCPUFile(main, dir, id, cpuFile), saveCPUFile(main, dir, id, cpuAppsFile),
			saveCPUFile(main, dir, id, alwaysFile))
	}
	return errors.Join(saveCPUFile(main, dir, id, cpuFile), saveCPUFile(main, dir, id, alwaysFile))
}

// The file a patch with cpuSubcache goes to.
func overlayFile(p codePatch) string {
	switch {
	case p.always:
		return alwaysFile
	case p.cpuApp:
		return cpuAppsFile
	}
	return cpuFile
}

func saveCPUFile(main, dir, id, name string) error {
	path := filepath.Join(dir, name)
	var out strings.Builder
	fmt.Fprintf(&out, "uuid %s\n", id)
	patches := codePatches
	if p, ok := phoneCachePatches(id); ok {
		patches = p
	} else if layout := cacheLayout(id); layout == phone273CacheUUID {
		patches = patchesByCache[layout]
	}
	for _, p := range patches {
		if p.cpuSubcache == "" || (id == padCacheUUID && !p.padCPU) || overlayFile(p) != name {
			continue
		}
		if err := checkCPUCode(main+p.cpuSubcache, p); err != nil {
			// An app boot can continue after a failed job. Discard a stale overlay.
			if e := os.Remove(path); e != nil && !os.IsNotExist(e) {
				return e
			}
			return err
		}
		for i, w := range p.words {
			fmt.Fprintf(&out, "%x %08x\n", p.addr+4*uint64(i), w)
		}
	}
	out.WriteString("end\n")
	if old, err := os.ReadFile(path); err == nil && string(old) == out.String() {
		return nil
	}
	return writeFileAtomic(path, []byte(out.String()))
}

func checkCPUCode(path string, p codePatch) error {
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil {
		return err
	}
	b, err := syscall.Mmap(int(f.Fd()), 0, int(info.Size()), syscall.PROT_READ, syscall.MAP_PRIVATE)
	if err != nil {
		return err
	}
	defer syscall.Munmap(b)
	maps, err := plainMappings(b)
	if err != nil {
		return err
	}
	size := uint64(len(p.words) * 4)
	for _, m := range maps {
		if m.initp&4 != 0 && p.addr >= m.addr && size <= m.size && p.addr-m.addr <= m.size-size {
			off := m.foff + (p.addr - m.addr)
			code := bytes.Clone(b[off : off+size])
			files, err := readLse(filepath.Dir(path), b[0x58:0x68])
			if err != nil {
				return err
			}
			files.original(code, p.addr)
			sum := sha256.Sum256(code)
			if hex.EncodeToString(sum[:]) == p.sum {
				return nil
			}
		}
	}
	return fmt.Errorf("%s: unexpected CPU patch target at %#x", filepath.Base(path), p.addr)
}

// In BluetoothAudio the controller-error logger returns to a branch back to
// dispatch_time(NOW, 1s). Only change the delay on that failure path. A minute
// still permits rediscovery, without polling every second for a pruned daemon.
// Identify the site by the logger's diagnostic, its caller and the retry edge,
// not by an address from a different release of macOS.
func macHFPDelay(text []byte, base uint64) (codePatch, bool) {
	const diagnostic = "Error getting controller info to determine HFP support\x00"
	at := bytes.Index(text, []byte(diagnostic))
	if at < 0 || bytes.Count(text, []byte(diagnostic)) != 1 {
		return codePatch{}, false
	}
	// movz/movk x1, nanoseconds. Round the longer delay down to a multiple of 65536 ns
	// so it too fits the original two instructions.
	second := []uint32{0x52800001 | (1_000_000_000&65535)<<5, 0x72a00001 | (1_000_000_000>>16)<<5}
	minute := []uint32{0xd2a00001 | ((60_000_000_000>>16)&65535)<<5, 0xf2c00001 | (60_000_000_000>>32)<<5}
	from, to := second, minute
	if !macDisabledDaemons["com.apple.bluetoothd"] {
		from, to = to, from
	}
	word := func(i int) uint32 { return le.Uint32(text[i:]) }
	var result codePatch
	for i := 0; i+16 <= at; i += 4 {
		// mov x0, #0 (DISPATCH_TIME_NOW), delay in x1, bl dispatch_time
		if word(i) != 0xd2800000 || word(i+12)>>26 != 0x25 {
			continue
		}
		a, b := word(i+4), word(i+8)
		if !(a == from[0] && b == from[1] || a == to[0] && b == to[1]) {
			continue
		}
		for j := i + 16; j+8 <= min(i+1024, at); j += 4 {
			if word(j)>>26 != 0x25 || word(j+4) != branch(base+uint64(j+4), base+uint64(i)) {
				continue
			}
			logger := j + int(int32(word(j)<<6)>>4)
			if logger < 0 || logger+28 > at {
				continue
			}
			page, add := adrpAdd(base+uint64(logger+20), 3, base+uint64(at))
			if word(logger+20) != page || word(logger+24) != add {
				continue
			}
			if result.addr != 0 {
				return codePatch{}, false
			}
			result = codePatch{addr: base + uint64(i+4), expect: from, words: to}
		}
	}
	return result, result.addr != 0
}

var macBluetoothAudio uint64
var activePatches = codePatches

// applyCodePatches makes the code patches in b. The patches that are not made already
// are all checked before any is made: one that does not fit (a cache they were not made
// for) leaves the cache as it was, and the words of the ones before it as the firmware's
// for restoreFile - made half way, they would look made already on the next run, and
// their words could never be kept for ikernel to put back.
func applyCodePatches(b []byte) (int, error) {
	maps, err := plainMappings(b)
	if err != nil {
		return 0, err
	}
	type located struct {
		p   *codePatch
		off uint64
	}
	var todo []located
	done := 0
	skipCamera := false
	patches := activePatches
	for _, m := range maps {
		if macBluetoothAudio == 0 || m.initp&4 == 0 || macBluetoothAudio < m.addr || macBluetoothAudio-m.addr >= m.size {
			continue
		}
		start := m.foff + (macBluetoothAudio - m.addr)
		if p, ok := macHFPDelay(b[start:min(start+65536, m.foff+m.size)], macBluetoothAudio); ok {
			patches = append(slices.Clone(patches), p)
		}
	}
	for i := range patches {
		p := &patches[i]
		if p.cpuSubcache != "" {
			continue
		}
		if p.camera && skipCamera {
			continue
		}
		for _, m := range maps {
			if p.addr < m.addr || p.addr >= m.addr+m.size {
				continue
			}
			off := m.foff + p.addr - m.addr
			if off > uint64(len(b)) || uint64(len(b))-off < uint64(max(len(p.words), len(p.expect)))*4 {
				return 0, fmt.Errorf("patch at %#x is out of range", p.addr)
			}
			same := true
			for i, w := range p.words {
				same = same && le.Uint32(b[off+uint64(i)*4:]) == w
			}
			if !same {
				// A generated patch's earlier form is a valid base too: an inventory
				// change rewrites it without the firmware's original bytes.
				generated := len(p.previous) > 0
				if generated {
					for i, w := range p.previous {
						if le.Uint32(b[off+uint64(i)*4:]) != w {
							generated = false
							break
						}
					}
				}
				if !generated && len(p.original) == 0 {
					ok := true
					for i, w := range p.expect {
						if have := le.Uint32(b[off+uint64(i)*4:]); have != w {
							ok = false
							break
						}
					}
					if ok {
						have := sha256.Sum256(b[off : off+uint64(len(p.words))*4])
						ok = p.sum == "" || hex.EncodeToString(have[:]) == p.sum
					}
					if !ok {
						if p.camera {
							// An unverifiable generated patch (a root patched by an older
							// build, with no restore file either): the whole CameraUI set
							// stays as found, so a stub's dependents never point at stale
							// code, and the boot's other updates still run.
							skipCamera = true
							break
						}
						return 0, fmt.Errorf("patch at %#x: not the code it was made for", p.addr)
					}
				}
				todo = append(todo, located{p, off})
			}
			done++
			replaced.Lock()
			delete(replaced.pending, p.addr)
			replaced.Unlock()
			break
		}
	}
	if skipCamera {
		kept := todo[:0]
		for _, l := range todo {
			if !l.p.camera {
				kept = append(kept, l)
			}
		}
		todo = kept
		cameraPatchesSkipped = true
		fmt.Fprintln(os.Stderr, "fwprep: CameraUI patches left as found (no verified original)")
	}
	replaced.Lock()
	for _, l := range todo {
		if l.p.camera {
			old := make([]uint32, len(l.p.words))
			for i := range old {
				old[i] = le.Uint32(b[l.off+uint64(i)*4:])
			}
			cameraWritten[l.p.addr] = old
		}
		for i, w := range l.p.words {
			if replaced.uuid != "" && !l.p.withGPU {
				replaced.words[l.p.addr+uint64(i)*4] = le.Uint32(b[l.off+uint64(i)*4:])
			}
			le.PutUint32(b[l.off+uint64(i)*4:], w)
		}
	}
	replaced.Unlock()
	return done, nil
}

// unpatchedAtomics puts back the atomics that rewriteLse replaced where a code patch goes, so that
// it finds the firmware's words. (None of the iPhone's goes over an atomic so far.) Those that a
// patch leaves there, or brings, ikernel does in software until the next rewriteLse.
func unpatchedAtomics(dir string, b []byte) error {
	files, err := readLse(dir, b[0x58:0x68])
	if err != nil || len(files) == 0 {
		return err
	}
	maps, err := plainMappings(b)
	if err != nil {
		return err
	}
	for _, p := range activePatches {
		size := uint64(max(len(p.words), len(p.expect))) * 4
		for _, m := range maps {
			if p.cpuSubcache == "" && p.addr >= m.addr && size <= m.size && p.addr-m.addr <= m.size-size {
				off := m.foff + p.addr - m.addr
				files.original(b[off:off+size], p.addr)
			}
		}
	}
	return nil
}

// Options are the host-dependent parts of the preparation.
type Options struct {
	Ldar    bool // LDAPR to LDAR: for a host without RCpc
	NoPauth bool // XPACI to NOP, the stubs' BRAA to BR: for a host without PAuth
	NoLse2  bool // objc_msgSend checks for an entry read in halves: for a host without LSE2
	NoLse   bool // atomics to LL/SC loops (rewriteLse, once all files are there): for a host without LSE
	// PACGA to a UDF that ikernel answers: for a host whose cores do not agree on it
	SoftPacga bool
}

// HostOptions are the options for the machine fwprep runs on (the phone, when the app
// installs the firmware). Elsewhere (a Mac preparing a cache for a device) they are the
// defaults, which suit a host with every feature.
func HostOptions() Options {
	o := hostOptions(runtime.GOOS, runtime.GOARCH, hostHWCap)
	o.SoftPacga = coresDiffer(pacgaByCore())
	return o
}

func hostOptions(goos, goarch string, hwcap func(uint64) bool) Options {
	linux := goos == "linux" || goos == "android"
	arm64 := goarch == "arm64"
	return Options{
		Ldar:    linux && arm64 && !hwcap(hwcapLRCPC),
		NoPauth: linux && arm64 && !hwcap(hwcapPACA),
		NoLse2:  linux && arm64 && !hwcap(hwcapUSCAT),
		NoLse:   linux && arm64 && !hwcap(hwcapATOMICS),
	}
}

const (
	atHWCap      = 16
	hwcapATOMICS = 1 << 8 // LSE
	hwcapLRCPC   = 1 << 15
	hwcapUSCAT   = 1 << 25 // LSE2
	hwcapPACA    = 1 << 30
)

// hostHWCap reports whether AT_HWCAP has bit; true where the auxiliary vector cannot be read.
func hostHWCap(bit uint64) bool {
	aux, err := os.ReadFile("/proc/self/auxv")
	if err != nil {
		return true
	}
	for i := 0; i+16 <= len(aux); i += 16 {
		if le.Uint64(aux[i:]) == atHWCap {
			return le.Uint64(aux[i+8:])&bit != 0
		}
	}
	return true
}

// An install can leave these out before unpacking. The standalone cache command
// also accepts a directory that already contains them.
func discardCacheFile(name string) bool {
	if !strings.HasPrefix(name, "dyld_shared_cache_arm64e") {
		return false
	}
	switch filepath.Ext(name) {
	case ".atlas", ".symbols", ".map":
		return true
	}
	return false
}

// prepareCache prepares the cache files in dir in place and deletes what the device has no
// use for (the symbols, the atlas).
func prepareCache(dir string, o Options, progress func(done, total int)) error {
	selectCodePatches(dir)
	// Generated CameraUI patches are transitions, not one-way preparation steps. Defer them
	// to cacheCmd's patchCache pass, which applies them with their previous forms and records
	// the firmware's originals for a later inventory change.
	static := activePatches[:0]
	for _, p := range activePatches {
		if !p.camera {
			static = append(static, p)
		}
	}
	activePatches = static
	all, err := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
	if err != nil {
		return err
	}
	sort.Strings(all)
	var files []string
	for _, p := range all {
		if discardCacheFile(filepath.Base(p)) {
			if err := os.Remove(p); err != nil {
				return err
			}
		} else {
			files = append(files, p)
		}
	}
	// The files are independent of each other: `workers` at once.
	var done atomic.Int64
	var failure error
	var mu sync.Mutex
	next := make(chan string)
	var wg sync.WaitGroup
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for p := range next {
				err := prepareCacheFile(p, o, true)
				mu.Lock()
				if err != nil && failure == nil {
					failure = fmt.Errorf("%s: %w", filepath.Base(p), err)
				}
				n := int(done.Add(1))
				if progress != nil {
					progress(n, len(files))
				}
				mu.Unlock()
			}
		}()
	}
	for _, p := range files {
		next <- p
	}
	close(next)
	wg.Wait()
	if failure != nil {
		return failure
	}
	if err := saveRestoreFiles(dir); err != nil || !o.NoLse {
		return err
	}
	return rewriteLse(dir)
}

// One index per executable mapping, including those with no reads. Workers may
// finish a subcache before the main file, so bind it to its own file's UUID.
// kernel/loader.cpp reads the little-endian count, UUID, mapping address and
// sorted (unslid PC << 5 | destination register) entries.
func writeTSDIndex(dir string, uuid []byte, addr uint64, sites []uint64) error {
	slices.Sort(sites)
	sites = slices.Compact(sites)
	buf := make([]byte, 32, 32+8*len(sites))
	copy(buf, "TSD1")
	le.PutUint32(buf[4:], uint32(len(sites)))
	copy(buf[8:24], uuid)
	le.PutUint64(buf[24:], addr)
	for _, site := range sites {
		buf = le.AppendUint64(buf, site)
	}
	return writeFileAtomic(filepath.Join(dir, fmt.Sprintf("idroid-tsd-%x", addr)), buf)
}

// The standalone cache command knows the UUID before any worker starts. During
// install a subcache may be unpacked before the main file, so leave the small
// UUID-dependent patch list for patchCache once all files are present.
func prepareCacheFile(path string, o Options, patch bool) error {
	return mapFile(path, func(b []byte) error {
		if !strings.HasPrefix(string(b[:7]), "dyld_v1") {
			return nil
		}
		slide, err := slideMappings(b)
		if err != nil {
			return err
		}
		for _, m := range slide {
			if m.sfsize == 0 {
				continue
			}
			if _, err := applySlideV5(b, m); err != nil {
				return err
			}
		}
		plain, err := plainMappings(b)
		if err != nil {
			return err
		}
		for _, m := range plain {
			if m.initp&4 != 0 {
				var sites []uint64
				rewriteCode(b, m, o, &sites)
				if err := writeTSDIndex(filepath.Dir(path), b[0x58:0x68], m.addr, sites); err != nil {
					return err
				}
				rewriteTpidrro(b, m)
			}
		}
		if patch {
			if err := unpatchedAtomics(filepath.Dir(path), b); err != nil {
				return err
			}
			_, err = applyCodePatches(b)
		}
		return err
	})
}

// mapFile gives fn the file, mapped shared and writable: what fn changes is the file's.
// Sealed read-only cache files (e.g. macOS after sealMacSystemFiles) are made temporarily
// owner-writable and restored to their original mode once unmapped. A symbolic link is refused:
// an OTA's can take a file's place before the file is mapped (otaWriter.entry).
func mapFile(path string, fn func(b []byte) error) error {
	var restoreMode os.FileMode
	restore := false
	f, err := os.OpenFile(path, os.O_RDWR|syscall.O_NOFOLLOW, 0)
	if err != nil && os.IsPermission(err) {
		if st, serr := os.Stat(path); serr == nil && st.Mode().Perm()&0o200 == 0 {
			if os.Chmod(path, st.Mode().Perm()|0o200) == nil {
				restoreMode = st.Mode().Perm()
				restore = true
				f, err = os.OpenFile(path, os.O_RDWR|syscall.O_NOFOLLOW, 0)
			}
		}
	}
	if restore {
		defer os.Chmod(path, restoreMode)
	}
	if err != nil {
		return err
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || info.Size() < 0x200 {
		return err
	}
	b, err := syscall.Mmap(int(f.Fd()), 0, int(info.Size()), syscall.PROT_READ|syscall.PROT_WRITE, syscall.MAP_SHARED)
	if err != nil {
		return err
	}
	defer syscall.Munmap(b)
	return fn(b)
}

// patchCache makes the code patches alone, in a prepared cache: for a patch added since.
// legacyCameraOriginals reads the firmware's words the GPU restore file kept for this
// cache: a root patched before the camera state file existed still has its originals here.
func legacyCameraOriginals(dir string) map[uint64]uint32 {
	words := map[uint64]uint32{}
	b, err := os.ReadFile(filepath.Join(dir, restoreFile))
	if err != nil {
		return words
	}
	lines := strings.Split(string(b), "\n")
	if len(lines) == 0 || lines[0] != "uuid "+activeCacheUUID {
		return map[uint64]uint32{}
	}
	for _, l := range lines[1:] {
		var a uint64
		var w uint32
		if n, _ := fmt.Sscanf(l, "%x %x", &a, &w); n == 2 {
			words[a] = w
		}
	}
	return words
}

// cameraLegacyOriginal returns the firmware's words for p from a pre-state-file restore
// record, but only when that record covers p's whole range and hashes to the digest p was
// made for. A partial or unrelated restore record proves nothing: in particular, missing
// words must not become zero-filled "originals" that bypass verification and are later
// written back over CameraUI.
func cameraLegacyOriginal(p *codePatch, legacy map[uint64]uint32) []uint32 {
	orig := make([]uint32, len(p.words))
	raw := make([]byte, len(orig)*4)
	for j := range orig {
		word, ok := legacy[p.addr+4*uint64(j)]
		if !ok {
			return nil
		}
		orig[j] = word
		le.PutUint32(raw[j*4:], word)
	}
	sum := sha256.Sum256(raw)
	if p.sum == "" || hex.EncodeToString(sum[:]) != p.sum {
		return nil
	}
	return orig
}

// cameraPatchTransitions attaches the previous generated state to the selected camera
// patches and queues restores for overrides the inventory dropped, returning the state
// recordCameraPatchState folds the run into.
func cameraPatchTransitions(dir string) map[uint64]cameraPatchState {
	cameraPatchesSkipped = false
	uuid, state := readCameraPatchState(dir)
	if uuid != activeCacheUUID {
		// Another firmware's state in this directory: neither a base nor something to
		// restore, or unrelated instructions would be overwritten.
		state = map[uint64]cameraPatchState{}
	}
	cameraWritten = map[uint64][]uint32{}
	covered := map[uint64]bool{}
	legacy := legacyCameraOriginals(dir)
	for i := range activePatches {
		if !activePatches[i].camera {
			continue
		}
		covered[activePatches[i].addr] = true
		if st, ok := state[activePatches[i].addr]; ok {
			activePatches[i].previous = st.Curr
		} else if len(legacy) > 0 {
			// A root patched before the state file existed: a complete, digest-verified
			// restore record proves the firmware's own words, so an earlier generated
			// form is a valid base. Anything else uses the ordinary verification.
			activePatches[i].original = cameraLegacyOriginal(&activePatches[i], legacy)
		}
	}
	for addr, st := range state {
		if !covered[addr] && len(st.Orig) > 0 {
			// Restore only from the exact generated form (expect), never over other content.
			activePatches = append(activePatches, codePatch{addr: addr, expect: st.Curr, words: st.Orig, previous: st.Curr, camera: true, unpatch: true})
		}
	}
	return state
}

// recordCameraPatchState writes the run's generated camera state, keeping the firmware's
// original words from the first patch.
func recordCameraPatchState(dir string, state map[uint64]cameraPatchState) error {
	if cameraPatchesSkipped {
		return nil // the old state still describes what is on the device
	}
	newState := map[uint64]cameraPatchState{}
	for _, p := range activePatches {
		if !p.camera || p.unpatch {
			continue
		}
		orig := cameraWritten[p.addr]
		if len(p.original) > 0 {
			orig = p.original // the restore file's, for a root patched before the state file
		}
		if st, ok := state[p.addr]; ok {
			orig = st.Orig // the firmware's words, from the first patch
		}
		if len(orig) == 0 {
			continue // patched before the state file existed: the original is unknown
		}
		newState[p.addr] = cameraPatchState{Orig: orig, Curr: p.words}
	}
	return writeCameraPatchState(dir, newState)
}

// cameraPatchOriginal reads a patch's verified original bytes before any file is modified.
// An already applied or earlier generated form has no original here: it must come from the
// existing transition state or a digest-verified legacy restore record instead.
func cameraPatchOriginal(dir string, p *codePatch) []uint32 {
	files, err := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
	if err != nil {
		return nil
	}
	for _, path := range files {
		if !cacheFileName.MatchString(filepath.Base(path)) {
			continue
		}
		b, err := os.ReadFile(path)
		if err != nil || len(b) < 7 || !strings.HasPrefix(string(b[:7]), "dyld_v1") {
			continue
		}
		maps, err := plainMappings(b)
		if err != nil {
			continue
		}
		for _, m := range maps {
			if p.addr < m.addr || p.addr >= m.addr+m.size {
				continue
			}
			off := m.foff + p.addr - m.addr
			n := uint64(len(p.words)) * 4
			if off > uint64(len(b)) || n > uint64(len(b))-off {
				return nil
			}
			raw := b[off : off+n]
			same := true
			for i, w := range p.words {
				same = same && le.Uint32(raw[i*4:]) == w
			}
			if same {
				return nil // already the intended words: no original to discover here
			}
			sum := sha256.Sum256(raw)
			if p.sum == "" || hex.EncodeToString(sum[:]) != p.sum {
				return nil // not verified as the firmware's original
			}
			orig := make([]uint32, len(p.words))
			for i := range orig {
				orig[i] = le.Uint32(raw[i*4:])
			}
			return orig
		}
	}
	return nil
}

// prepareCameraPatchState atomically records every intended transition before patchCache
// modifies a mapping. After an interruption, both sides are recoverable: original bytes are
// verified and patched again, while intended words retain their original from this record.
func prepareCameraPatchState(dir string, state map[uint64]cameraPatchState) error {
	pending := map[uint64]cameraPatchState{}
	for addr, st := range state {
		pending[addr] = st // an unpatch stays retryable until the final record
	}
	for i := range activePatches {
		p := &activePatches[i]
		if !p.camera || p.unpatch {
			continue
		}
		var orig []uint32
		if st, ok := state[p.addr]; ok {
			orig = st.Orig
		} else if len(p.original) > 0 {
			orig = p.original
		} else {
			orig = cameraPatchOriginal(dir, p)
		}
		if len(orig) == 0 {
			continue
		}
		pending[p.addr] = cameraPatchState{Orig: orig, Curr: append([]uint32(nil), p.words...)}
	}
	return writeCameraPatchState(dir, pending)
}

func patchCache(dir string) error {
	selectCodePatches(dir)
	state := cameraPatchTransitions(dir)
	all, err := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
	if err != nil {
		return err
	}
	if err := prepareCameraPatchState(dir, state); err != nil {
		return err // nothing has been mapped or modified yet
	}
	for _, p := range all {
		if !cacheFileName.MatchString(filepath.Base(p)) {
			continue
		}
		if err := mapFile(p, func(b []byte) error {
			if !strings.HasPrefix(string(b[:7]), "dyld_v1") {
				return nil
			}
			if err := unpatchedAtomics(dir, b); err != nil {
				return err
			}
			_, err := applyCodePatches(b)
			return err
		}); err != nil {
			return fmt.Errorf("%s: %w", filepath.Base(p), err)
		}
	}
	if err := recordCameraPatchState(dir, state); err != nil {
		return err
	}
	return saveRestoreFiles(dir)
}

// syncCache flushes the cache files in dir, before a stamp says they were changed. The changes
// are made in mapped pages, and the stamp is flushed as it is written: a phone that restarts on
// its own soon after would keep the stamp and lose the changes, and no later boot would make
// them again. Replaced in tests.
var syncCache = func(dir string) error {
	all, err := os.ReadDir(dir) // filepath.Glob hides a failed read
	if err != nil {
		return err
	}
	for _, e := range all {
		if !cacheFileName.MatchString(e.Name()) {
			continue
		}
		f, err := os.Open(filepath.Join(dir, e.Name()))
		if err != nil {
			return err
		}
		err = f.Sync()
		if cerr := f.Close(); err == nil {
			err = cerr
		}
		if err != nil {
			return fmt.Errorf("flush %s: %w", e.Name(), err)
		}
	}
	return nil
}

// A root prepared by an older fwprep gets the code patches added since, before a boot
// (`fwprep job`): the cache's files are patched in place, as `cache -patch-only` does, once for
// each version of the list (a patch already made is left). The Data volume is not touched.
const (
	watchCachePatchVersion = "2\n"              // 1: the empty face gallery; 2: appsRestoreFile
	phone18PatchVersion    = "ios18-1\n"        // 1: no rear light sensor; Camera without its binary archive (an older fwprep wrote phoneCachePatchVersion here)
	phoneCachePatchVersion = "phone-17-plus1\n" // 1: display gamut; 2: display query retry budget (also iPad); 3: ChronoServices PNG icons; 4: snapshots' gamut; 5: also iPad; 6: SpringBoard snapshot; 7: App Library search; 8: Clock and Calendar bases; 9: skip cameracaptured ISP shader prewarm; 10: AirPlay real-time PTP clock on host time; 11: HEVC streams past the rate control that needs Apple's encoder; 12: apps fill a screen of a size no iPhone has; 13: missing poster staging URL; 14: Vision subject masks on CPU; 15: H.264 export frame rate hint; 16: a FileProvider domain that cannot start stays off; 17: the same FileProvider fix in 24C101; plus1: camera zoom and video formats
)

func refreshCachePatches(root string) error {
	if isMac(root) {
		return nil // refreshMacCachePatches
	}
	version := phoneCachePatchVersion
	dirs := []string{"private/preboot/Cryptexes/OS/System/Library/Caches/com.apple.dyld", iosCacheDir}
	if isWatch(root) {
		version = watchCachePatchVersion
	} else if isVision(root) {
		if err := checkVisionRoot(root); err != nil {
			return err
		}
		version = "vision-4\n"
		dirs = []string{iosCacheDir}
	}
	dir := ""
	for _, rel := range dirs {
		d := filepath.Join(root, rel)
		if _, err := os.Stat(filepath.Join(d, "dyld_shared_cache_arm64e")); err == nil {
			dir = d
			break
		}
	}
	if dir == "" {
		return nil // no cache yet: an install prepares it with this list
	}
	if !isWatch(root) {
		// The CameraUI patches follow the camera inventory, so its signature is part of
		// the stamp: a changed or first inventory patches again, from what the patches
		// resolve for this directory, the same way the patching below does.
		if sig := cameraPatchSignature(cameraPatchParamsForCacheDir(dir)); sig != "" {
			version = strings.TrimSuffix(phoneCachePatchVersion, "\n") + sig + "\n"
		}
	}
	if cacheUUID(dir) == phone18CacheUUID {
		// Its own stamp, from upstream: the added crash patches reach an installed iOS 18
		// root before its next boot without making iOS 27 roots patch again.
		version = phone18PatchVersion
	}
	stamp := filepath.Join(root, "System/Library/Caches/idroid/cache-patches.version")
	if b, err := os.ReadFile(stamp); err == nil && string(b) == version {
		return nil
	}
	if err := patchCache(dir); err != nil {
		return err
	}
	if err := syncCache(dir); err != nil {
		return err
	}
	if cameraPatchesSkipped {
		return nil // no stamp for a transition that did not happen: the next boot retries
	}
	if err := os.MkdirAll(filepath.Dir(stamp), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(stamp, []byte(version))
}

// The images that have PACGA (iOS 27.2.1's: 732 of them).
var pacgaImages = []string{
	"/usr/lib/libobjc.A.dylib",
	"/usr/lib/system/libsystem_trace.dylib",
	"/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation",
	"/System/Library/Frameworks/CoreFoundation.framework/Versions/A/CoreFoundation",
	"/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics",
	"/System/Library/Frameworks/CoreGraphics.framework/Versions/A/CoreGraphics",
	"/System/Library/Frameworks/Foundation.framework/Foundation",
	"/System/Library/Frameworks/Foundation.framework/Versions/C/Foundation",
	"/System/Library/Frameworks/JavaScriptCore.framework/JavaScriptCore",
	"/System/Library/Frameworks/JavaScriptCore.framework/Versions/A/JavaScriptCore",
}

// pacgaProbe is injectable for tests of jobCmd's SoftPacga refresh path.
var pacgaProbe = pacgaByCore

// An iPhone's, iPad's or watch's cache whose PACGA were left, for want of the knowledge that this
// host's cores do not agree on it, has them rewritten before a boot (`fwprep job`): by an older
// fwprep, by one on a computer, or when Android let it run on some of the cores only. Preparing
// the firmware anew would mean downloading it again. Only the images above are looked at, which
// the main file's image table places. The stamp says it is done; where the cores agree, or cannot
// be asked, there is none, and the next boot asks them again.
const softPacgaVersion = "1\n"

func refreshSoftPacga(root string, cores func() []coreCode) error {
	dir := ""
	for _, rel := range []string{
		"System/Volumes/Preboot/Cryptexes/OS/System/Library/dyld",
		"private/preboot/Cryptexes/OS/System/Library/Caches/com.apple.dyld",
		"System/Library/Caches/com.apple.dyld",
	} {
		d := filepath.Join(root, rel)
		if _, err := os.Stat(filepath.Join(d, "dyld_shared_cache_arm64e")); err == nil {
			dir = d
			break
		}
	}
	if dir == "" {
		return nil // no cache yet: an install prepares it so
	}
	stamp := filepath.Join(root, "System/Library/Caches/idroid/soft-pacga.version")
	if b, err := os.ReadFile(stamp); err == nil && string(b) == softPacgaVersion {
		return nil
	}
	codes := cores()
	if !coresDiffer(codes) {
		return nil
	}
	fmt.Printf("this processor's cores do not agree on PACGA (%s): ikernel computes it for the shared cache\n",
		describeCores(codes))
	at, err := imageAddresses(filepath.Join(dir, "dyld_shared_cache_arm64e"), pacgaImages)
	if err != nil {
		return err
	}
	all, err := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
	if err != nil {
		return err
	}
	for _, p := range all {
		if !cacheFileName.MatchString(filepath.Base(p)) {
			continue
		}
		if err := mapFile(p, func(b []byte) error {
			if !strings.HasPrefix(string(b[:7]), "dyld_v1") {
				return nil
			}
			plain, err := plainMappings(b)
			if err != nil {
				return err
			}
			for _, m := range plain {
				for _, a := range at {
					if m.initp&4 != 0 && a >= m.addr && a+32 <= m.addr+m.size {
						rewriteImage(b, m, m.foff+a-m.addr, Options{SoftPacga: true}, nil)
					}
				}
			}
			return nil
		}); err != nil {
			return fmt.Errorf("%s: %w", filepath.Base(p), err)
		}
	}
	if err := syncCache(dir); err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(stamp), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(stamp, []byte(softPacgaVersion))
}

// imageAddresses looks the named images up in the image table of a cache's main file
// (dyld_cache_header's imagesOffset and imagesCount, or the older fields where those are 0):
// 32 bytes each, the header's address first and the path's file offset at 24.
func imageAddresses(main string, names []string) ([]uint64, error) {
	var at []uint64
	err := mapFile(main, func(b []byte) error {
		size := uint64(len(b))
		off, count := uint64(le.Uint32(b[0x1C0:])), uint64(le.Uint32(b[0x1C4:]))
		if count == 0 {
			off, count = uint64(le.Uint32(b[0x18:])), uint64(le.Uint32(b[0x1C:]))
		}
		if off+count*32 > size {
			return fmt.Errorf("image table outside the file")
		}
		for i := uint64(0); i < count; i++ {
			e := b[off+i*32:]
			path := uint64(le.Uint32(e[24:]))
			if path >= size {
				continue
			}
			name, _, _ := bytes.Cut(b[path:min(path+1024, size)], []byte{0})
			if slices.Contains(names, string(name)) {
				at = append(at, le.Uint64(e))
			}
		}
		return nil
	})
	return at, err
}

// mac-1: libmalloc fallback; mac-2: .resolve/33, umask perms, 8-bit FB, LaunchAgents prune;
// mac-3: HW cursor (CAUseSWCursor=false); mac-4: admin group darwin; mac-5: native-size CoreUI symbols;
// mac-6: opacity of vibrant text.
// mac-7: back off BluetoothAudio HFP discovery.
const macCachePatchVersion = "mac-7\n"

// The index still points at the old, empty symbols after upgrading CoreUI.
// Drop only the generated indexes before login. IconServices reuses the shared
// image store, including all the unrelated app icons.
const macIconIndexRetryFile = "System/Library/Caches/idroid/mac-icon-index-retry.json"

type macIconIndexIdentity struct {
	Path  string `json:"path"`
	Dev   uint64 `json:"dev"`
	Ino   uint64 `json:"ino"`
	Size  int64  `json:"size"`
	Mtime int64  `json:"mtime"`
}

func iconIndexIdentity(p string, info os.FileInfo) (macIconIndexIdentity, error) {
	if !info.Mode().IsRegular() {
		return macIconIndexIdentity{}, fmt.Errorf("not a regular icon index: %s", p)
	}
	st, ok := info.Sys().(*syscall.Stat_t)
	if !ok {
		return macIconIndexIdentity{}, fmt.Errorf("cannot identify icon index: %s", p)
	}
	return macIconIndexIdentity{Path: p, Dev: uint64(st.Dev), Ino: st.Ino,
		Size: info.Size(), Mtime: info.ModTime().UnixNano()}, nil
}

func sameMacIconIndex(a, b macIconIndexIdentity) bool {
	return a.Path == b.Path && a.Dev == b.Dev && a.Ino == b.Ino && a.Size == b.Size && a.Mtime == b.Mtime
}

func readMacIconIndexRetries(root *os.Root) ([]macIconIndexIdentity, error) {
	f, err := root.Open(macIconIndexRetryFile)
	if os.IsNotExist(err) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	defer f.Close()
	var pending []macIconIndexIdentity
	if err := json.NewDecoder(f).Decode(&pending); err != nil {
		return nil, err
	}
	return pending, nil
}

func writeMacIconIndexRetries(root string, pending []macIconIndexIdentity) error {
	path := filepath.Join(root, macIconIndexRetryFile)
	if len(pending) == 0 {
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			return err
		}
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	data, err := json.Marshal(pending)
	if err != nil {
		return err
	}
	return writeFileAtomic(path, data)
}

func retryMacIconIndexes(root string, pending []macIconIndexIdentity) error {
	r, err := os.OpenRoot(root)
	if err != nil {
		return err
	}
	defer r.Close()
	var remaining []macIconIndexIdentity
	var failures []error
	for _, expected := range pending {
		valid, err := path.Match("private/var/folders/??/*/C/com.apple.iconservices/store.index", expected.Path)
		if err != nil || !valid || !fs.ValidPath(expected.Path) {
			failures = append(failures, fmt.Errorf("invalid icon index path in retry state"))
			continue
		}
		info, err := r.Lstat(expected.Path)
		if os.IsNotExist(err) || err == nil && !info.Mode().IsRegular() {
			continue
		}
		if err != nil {
			failures = append(failures, err)
			remaining = append(remaining, expected)
			continue
		}
		actual, err := iconIndexIdentity(expected.Path, info)
		if err != nil {
			failures = append(failures, err)
			remaining = append(remaining, expected)
			continue
		}
		// The old index was replaced or changed after the failed removal. Keep
		// the regenerated index and forget this retry.
		if !sameMacIconIndex(actual, expected) {
			continue
		}
		if err := r.Remove(expected.Path); err != nil && !os.IsNotExist(err) {
			failures = append(failures, err)
			remaining = append(remaining, expected)
		}
	}
	if err := writeMacIconIndexRetries(root, remaining); err != nil {
		failures = append(failures, err)
	}
	return errors.Join(failures...)
}

func refreshMacIconIndexes(root string, discover bool) (bool, error) {
	r, err := os.OpenRoot(root)
	if err != nil {
		return false, err
	}
	defer r.Close()
	// The retry state is how a removal that fails in one boot is tried again in a
	// later one. If it cannot be read or written, the removal still has to happen
	// in this boot: keeping the old stamp would send the next boot through the
	// upgrade again, and that boot would take an index IconServices rebuilt after
	// the patch for a stale one and delete it.
	pending, stateErr := readMacIconIndexRetries(r)
	byPath := make(map[string]macIconIndexIdentity, len(pending))
	for _, item := range pending {
		byPath[item.Path] = item
	}
	if discover {
		indexes, err := fs.Glob(r.FS(), "private/var/folders/??/*/C/com.apple.iconservices/store.index")
		if err != nil {
			return false, err
		}
		for _, p := range indexes {
			if _, exists := byPath[p]; exists {
				continue
			}
			info, err := r.Lstat(p)
			if os.IsNotExist(err) || err == nil && !info.Mode().IsRegular() {
				continue
			}
			if err != nil {
				return false, err
			}
			item, err := iconIndexIdentity(p, info)
			if err != nil {
				return false, err
			}
			byPath[p] = item
		}
	}
	paths := make([]string, 0, len(byPath))
	for p := range byPath {
		paths = append(paths, p)
	}
	sort.Strings(paths)
	pending = pending[:0]
	for _, p := range paths {
		pending = append(pending, byPath[p])
	}
	snapshotErr := writeMacIconIndexRetries(root, pending)
	return true, errors.Join(stateErr, snapshotErr, retryMacIconIndexes(root, pending))
}

func refreshMacCachePatches(root string) error {
	if !isMac(root) {
		return nil
	}
	var dir string
	for _, rel := range []string{
		"System/Volumes/Preboot/Cryptexes/OS/System/Library/dyld",
		"System/Library/dyld",
	} {
		cand := filepath.Join(root, rel)
		if _, err := os.Stat(filepath.Join(cand, "dyld_shared_cache_arm64e")); err == nil {
			dir = cand
			break
		}
	}
	if dir == "" {
		return nil
	}
	stamp := filepath.Join(root, "System/Library/Caches/idroid/cache-patches.version")
	previous, err := os.ReadFile(stamp)
	if err == nil && string(previous) == macCachePatchVersion {
		if _, err := refreshMacIconIndexes(root, false); err != nil {
			fmt.Fprintf(os.Stderr, "fwprep: cannot retry macOS icon indexes: %v\n", err)
		}
		return nil
	}
	if err := patchCache(dir); err != nil {
		return err
	}
	if err := syncCache(dir); err != nil {
		return err
	}
	// mac-4 already has the data repairs. The code-only upgrades after it need not
	// rewrite preferences or rebuild the launchd directories a second time.
	if string(previous) != "mac-4\n" && string(previous) != "mac-5\n" && string(previous) != "mac-6\n" {
		if err := repairMacOSData(root); err != nil {
			return err
		}
	}
	switch string(previous) {
	case "", "mac-1\n", "mac-2\n", "mac-3\n", "mac-4\n":
		// Only invalidate on caches that received the glyph fix. A damaged
		// icon cache must not prevent a boot or affect other users' indexes.
		if slices.ContainsFunc(activePatches, func(p codePatch) bool { return p.addr == macNativeGlyphAddr }) {
			ready, err := refreshMacIconIndexes(root, true)
			if err != nil {
				fmt.Fprintf(os.Stderr, "fwprep: cannot refresh macOS icon indexes: %v\n", err)
			}
			if !ready {
				return nil // keep the old stamp so the retry state can be written next boot
			}
		}
	case "mac-5\n":
		// The indexes were invalidated by mac-5. Only retry a removal that failed then,
		// as a boot without an upgrade does.
		if _, err := refreshMacIconIndexes(root, false); err != nil {
			fmt.Fprintf(os.Stderr, "fwprep: cannot retry macOS icon indexes: %v\n", err)
		}
	}
	if err := os.MkdirAll(filepath.Dir(stamp), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(stamp, []byte(macCachePatchVersion))
}

// cloneCache puts the firmware's cache files from src into dir, as clones where the file
// system has them (APFS: only the blocks the preparation changes take space), for
// prepareCache to prepare: the main file and its subcaches, not the symbols, the atlas or
// what other tools leave beside them (ipsw's .a2s).
var cacheFileName = regexp.MustCompile(`^dyld_shared_cache_arm64e(\.[0-9]+(\.dyld[a-z]+)?)?$`)

func cloneCache(src, dir string) error {
	if dir == "" {
		return errors.New("missing cache destination directory")
	}
	// Match the paths filepath.Join will use for each cache file.
	src, dir = filepath.Clean(src), filepath.Clean(dir)
	all, err := fs.Glob(os.DirFS(src), "dyld_shared_cache_arm64e*")
	if err != nil {
		return err
	}
	if len(all) == 0 {
		return fmt.Errorf("no dyld_shared_cache_arm64e* in %s", src)
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	// Check the directories before unlinking any destination. Different paths
	// can name the same cache, including through a symlink.
	from, err := os.Stat(src)
	if err != nil {
		return err
	}
	dest, err := os.Stat(dir)
	if err != nil {
		return err
	}
	if os.SameFile(from, dest) {
		return errors.New("cache -from requires a separate destination directory")
	}
	for _, name := range all {
		if !cacheFileName.MatchString(name) {
			continue
		}
		p, to := filepath.Join(src, name), filepath.Join(dir, name)
		if err := os.Remove(to); err != nil && !os.IsNotExist(err) {
			return err
		}
		if runtime.GOOS == "darwin" && exec.Command("cp", "-c", p, to).Run() == nil {
			continue
		}
		if err := copyFile(p, to); err != nil {
			return err
		}
	}
	return nil
}

// optionFlags are the device features the cache's code is rewritten for, as flags whose
// defaults are this machine's (HostOptions): to prepare a cache for another device, such as
// the CPU an emulator gives the guest.
func optionFlags(fl *flag.FlagSet) *Options {
	o := HostOptions()
	fl.BoolVar(&o.Ldar, "ldar", o.Ldar, "rewrite LDAPR to LDAR, for a device without RCpc (the default on such a device)")
	fl.BoolVar(&o.SoftPacga, "softpacga", o.SoftPacga, "have ikernel compute PACGA, for a device whose cores do not agree on it (the default on such a device)")
	fl.BoolVar(&o.NoPauth, "nopauth", o.NoPauth, "rewrite XPACI and the stubs' BRAA, for a device without PAuth (the default on such a device)")
	fl.BoolVar(&o.NoLse2, "nolse2", o.NoLse2, "make objc_msgSend check for a method cache's entry read in halves, for a device without LSE2 (the default on such a device)")
	fl.BoolVar(&o.NoLse, "nolse", o.NoLse, "give the atomics LL/SC loops, for a device without LSE (the default on such a device); also with -patch-only")
	return &o
}

func cacheCmd(args []string) error {
	fl := flag.NewFlagSet("cache", flag.ExitOnError)
	from := fl.String("from", "", "the firmware's cache directory, copied into DIR first (DIR is otherwise prepared in place)")
	patchOnly := fl.Bool("patch-only", false, "only the code patches, in a prepared DIR")
	fl.StringVar(&cameraInventoryOverride, "camera-inventory", "", "the camera inventory for a standalone cache directory")
	o := optionFlags(fl)
	fl.Parse(args)
	if fl.NArg() != 1 || (*from != "" && *patchOnly) {
		usage()
	}
	dir := fl.Arg(0)
	if *patchOnly {
		if err := patchCache(dir); err != nil || !o.NoLse {
			return err
		}
		return rewriteLse(dir)
	}
	if *from != "" {
		if err := cloneCache(*from, dir); err != nil {
			return err
		}
	}
	if err := prepareCache(dir, *o, func(done, total int) { fmt.Printf("progress %d %d\n", done, total) }); err != nil {
		return err
	}
	return patchCache(dir)
}
