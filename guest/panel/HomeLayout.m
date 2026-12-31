// SPDX-License-Identifier: GPL-3.0-or-later
#import <Foundation/Foundation.h>
#import <objc/message.h>
#import <objc/runtime.h>
#include <dlfcn.h>
#include <math.h>
#include <string.h>

// SpringBoard keeps a layout of the Home Screen, the dock and the App Library for each iPhone's
// screen (24B156) and gives a screen of any other size a smaller iPhone's: 360x800 points gets
// that of 320x693, with 56 point icons and margins that line up with nothing. The iPhones'
// numbers grow evenly with the width, so on such a screen compute each number from those of
// two iPhones, at the screen's own width, and let the rows share the height that is there.
//
// iOS 27.3 renamed or dropped some of the layout configuration's selectors (and may stop
// exporting the grid class constants). Missing one optional value must not stop the whole
// layout from being blended, so every property is checked where it is used rather than when
// the library loads; the screen's own layout is left alone when its size is one SpringBoard
// already knows.
struct Size { double width, height; };
struct Edges { double top, left, bottom, right; };
struct Image { struct Size size; double scale, radius; };

#define SEND(type, ...) ((type(*)(id, SEL, ##__VA_ARGS__))objc_msgSend)
static SEL sel(const char *name) { return sel_registerName(name); }
static id get(id object, const char *name) { return SEND(id)(object, sel(name)); }
static BOOL responds(id object, const char *name) {
  return object && SEND(BOOL, SEL)(object, sel("respondsToSelector:"), sel(name));
}

// The types of the iPhone 14 zoomed (320x693), the 14 (390x844) and the 14 Plus (428x926).
static const struct { unsigned long type; double width; } phones[] = {{16, 320}, {17, 390}, {19, 428}};
static struct Size screen;  // in points, upright
static double pixels;       // of one point
static int below = -1;      // the phone to start from; -1: a screen SpringBoard knows
static BOOL known;          // the values above are set
static unsigned long optionsSeen;  // layout options of the provider being initialised
static id (*originalInit)(id, SEL, unsigned long, unsigned long);
static id (*originalLayout)(id, SEL, id);

// The numbers of a configuration, by the names of their getter and setter.
struct Field { const char *get, *set; unsigned count; };
static const struct Field listFields[] = {
  {"portraitLayoutInsets", "setPortraitLayoutInsets:", 4},
  {"portraitAdditionalWidgetLayoutInsets", "setPortraitAdditionalWidgetLayoutInsets:", 4},
  {"widgetContentMargins", "setWidgetContentMargins:", 4},
};
static const struct Field rootFields[] = {
  {"dockViewHeight", "setDockViewHeight:", 1},
  {"dockBackgroundViewCornerRadius", "setDockBackgroundViewCornerRadius:", 1},
  {"dockBackgroundViewInsets", "setDockBackgroundViewInsets:", 4},
  {"dockListViewInsets", "setDockListViewInsets:", 4},
  {"pageControlVerticalOffset", "setPageControlVerticalOffset:", 1},
};
static const struct Field libraryFields[] = {
  {"portraitCategoryPodIconSpacing", "setPortraitCategoryPodIconSpacing:", 2},
  {"expandedCategoryPodIconSpacing", "setExpandedCategoryPodIconSpacing:", 2},
};
static const char *const gridSizes[] = {
  "SBHIconGridSizeClassDefault", "SBHIconGridSizeClassSmall", "SBHIconGridSizeClassMedium",
  "SBHIconGridSizeClassLarge", "SBHIconGridSizeClassExtraLargePortrait",
};
static NSString *const gridNames[] = {
  @"SBHIconGridSizeClassDefault", @"SBHIconGridSizeClassSmall", @"SBHIconGridSizeClassMedium",
  @"SBHIconGridSizeClassLarge", @"SBHIconGridSizeClassExtraLargePortrait",
};
#define COUNT(a) (int)(sizeof(a) / sizeof(*(a)))

static double mix(double a, double b, double t) {
  return __builtin_round((a + (b - a) * t) * pixels) / pixels;
}

// How many doubles a struct return type holds, written as a type encoding, or -1 when the
// method does not return a struct of doubles (a renamed or changed property).
static int doublesIn(const char *type) {
  if (!type || *type != '{') return -1;
  int depth = 0, count = 0;
  BOOL name = NO;
  for (const char *p = type; *p; ++p) {
    if (*p == '{') {
      ++depth;
      name = YES;
      continue;
    }
    if (*p == '}') {
      if (--depth == 0) return count;
      name = NO;
      continue;
    }
    if (depth == 0) return -1;
    if (name) {
      if (*p == '=') name = NO;
      continue;
    }
    if (*p != 'd') return -1;
    ++count;
  }
  return -1;
}

static const char *methodType(id object, const char *name) {
  Class cls = object ? object_getClass(object) : Nil;
  Method m = cls ? class_getInstanceMethod(cls, sel(name)) : NULL;
  return m ? method_getTypeEncoding(m) : NULL;
}

// Whether the getter returns what its field expects: one double, two doubles (a size), or
// four doubles (insets).
static BOOL returnsNumbers(id object, const char *name, unsigned count) {
  const char *type = methodType(object, name);
  if (!type) return NO;
  if (count == 1) return type[0] == 'd';
  return doublesIn(type) == (int)count;
}

static BOOL returnsUnsigned(id object, const char *name) {
  const char *type = methodType(object, name);
  return type && type[0] == 'Q';
}

static id gridName(int index) {
  id *slot = dlsym(RTLD_DEFAULT, gridSizes[index]);
  if (slot && *slot && responds(*slot, "getCharacters:length:")) return *slot;
  return gridNames[index];
}

static id rootLocation(void) {
  id *slot = dlsym(RTLD_DEFAULT, "SBIconLocationRoot");
  if (slot && *slot) return *slot;
  return @"SBIconLocationRoot";
}

static BOOL stockSize(double width, double height) {
  static const struct Size stock[] = {
    {320, 480}, {320, 568}, {320, 693}, {375, 667}, {375, 812}, {390, 844}, {393, 852},
    {402, 874}, {414, 736}, {414, 896}, {428, 926}, {430, 932}, {440, 956},
  };
  for (int i = 0; i < COUNT(stock); ++i)
    if (stock[i].width == width && stock[i].height == height) return YES;
  return NO;
}

static void blendValues(id a, id b, const struct Field *field, int count, double t) {
  for (; count--; ++field) {
    if (!responds(a, field->get) || !responds(b, field->get) || !responds(a, field->set)) continue;
    if (!returnsNumbers(a, field->get, field->count) || !returnsNumbers(b, field->get, field->count))
      continue;
    if (field->count == 1) {
      SEND(void, double)(a, sel(field->set), mix(SEND(double)(a, sel(field->get)), SEND(double)(b, sel(field->get)), t));
    } else if (field->count == 2) {
      struct Size x = SEND(struct Size)(a, sel(field->get)), y = SEND(struct Size)(b, sel(field->get));
      SEND(void, struct Size)(a, sel(field->set), (struct Size){mix(x.width, y.width, t), mix(x.height, y.height, t)});
    } else {
      struct Edges x = SEND(struct Edges)(a, sel(field->get)), y = SEND(struct Edges)(b, sel(field->get));
      SEND(void, struct Edges)(a, sel(field->set), (struct Edges){mix(x.top, y.top, t), mix(x.left, y.left, t),
                                                                 mix(x.bottom, y.bottom, t), mix(x.right, y.right, t)});
    }
  }
}

static void blendGroup(id a, id b, const char *name, const struct Field *field, int count, double t) {
  if (!responds(a, name) || !responds(b, name)) return;
  id x = get(a, name), y = get(b, name);
  if (x && y) blendValues(x, y, field, count, t);
}

static struct Size listSize(id config, const char *name) {
  if (!responds(config, name) || !returnsNumbers(config, name, 2)) return (struct Size){0, 0};
  return SEND(struct Size)(config, sel(name));
}

static id configuration(unsigned long type, unsigned long options, id location) {
  Class providerClass = NSClassFromString(@"SBHDefaultIconListLayoutProvider");
  if (!providerClass || !originalInit || !originalLayout || !location) return nil;
  id provider = originalInit(SEND(id)((id)providerClass, sel("alloc")),
                             sel("initWithScreenType:layoutOptions:"), type, options);
  if (!provider) return nil;
  id layout = originalLayout(provider, sel("makeLayoutForIconLocation:"), location);
  id made = nil;
  if (layout && responds(layout, "layoutConfiguration")) {
    id config = get(layout, "layoutConfiguration");
    if (config && responds(config, "copy")) {
      id copied = SEND(id)(config, sel("copy"));
      if (copied) made = SEND(id)(copied, sel("autorelease"));
    }
  }
  get(provider, "release");
  return made;
}

// Screen types are an enum in SpringBoardHome that can be renumbered between iOS releases. When
// the two chosen types no longer produce layouts, find the pair of types whose list sizes sit on
// either side of this screen's width, once.
static BOOL discovered;
static BOOL discoverTypes(unsigned long options, unsigned long *lo, unsigned long *hi,
                          double *loWidth, double *hiWidth) {
  static unsigned long foundLo, foundHi;
  static double widthLo, widthHi;
  if (!discovered) {
    discovered = YES;
    unsigned long bestLo = 0, bestHi = 0;
    double bestLoWidth = -1, bestHiWidth = 1e9;
    id location = rootLocation();
    for (unsigned long type = 1; type <= 48; ++type) {
      id config = configuration(type, options, location);
      if (!config) continue;
      struct Size size = listSize(config, "portraitListSizeForIconSpacingCalculation");
      if (!(size.width > 0)) continue;
      if (size.width <= screen.width && size.width > bestLoWidth) {
        bestLoWidth = size.width, bestLo = type;
      }
      if (size.width > screen.width && size.width < bestHiWidth) {
        bestHiWidth = size.width, bestHi = type;
      }
    }
    if (bestLo && bestHi) {
      foundLo = bestLo, foundHi = bestHi, widthLo = bestLoWidth, widthHi = bestHiWidth;
    }
  }
  if (!foundLo || !foundHi) return NO;
  *lo = foundLo, *hi = foundHi, *loWidth = widthLo, *hiWidth = widthHi;
  return YES;
}

static id blended(unsigned long options, id location) {
  unsigned long lo = phones[below].type, hi = phones[below + 1].type;
  double loWidth = phones[below].width, hiWidth = phones[below + 1].width;
  id a = configuration(lo, options, location);
  id b = configuration(hi, options, location);
  if (!a || !b) {
    if (!discoverTypes(options, &lo, &hi, &loWidth, &hiWidth)) return nil;
    a = configuration(lo, options, location);
    b = configuration(hi, options, location);
    if (!a || !b) return nil;
  }
  double t = hiWidth > loWidth ? (screen.width - loWidth) / (hiWidth - loWidth) : 0;
  if (t < 0) t = 0;
  if (t > 1) t = 1;
  blendValues(a, b, listFields, COUNT(listFields), t);
  blendGroup(a, b, "rootFolderVisualConfiguration", rootFields, COUNT(rootFields), t);
  blendGroup(a, b, "appLibraryVisualConfiguration", libraryFields, COUNT(libraryFields), t);
  if (responds(a, "sidebarVisualConfiguration")) {
    id side = get(a, "sidebarVisualConfiguration");
    if (side && responds(side, "setContentWidth:")) SEND(void, double)(side, sel("setContentWidth:"), screen.width);
  }
  // The whole screen in most places, a folder's in the App Library, nothing in others.
  if (responds(a, "setPortraitListSizeForIconSpacingCalculation:")) {
    struct Size x = listSize(a, "portraitListSizeForIconSpacingCalculation");
    struct Size y = listSize(b, "portraitListSizeForIconSpacingCalculation");
    if (x.width > 0) {
      x = x.width == loWidth ? screen : (struct Size){mix(x.width, y.width, t), mix(x.height, y.height, t)};
      SEND(void, struct Size)(a, sel("setPortraitListSizeForIconSpacingCalculation:"), x);
    }
  }
  double icon = 0;
  BOOL getsIcons = responds(a, "iconImageInfoForGridSizeClass:") &&
                   returnsNumbers(a, "iconImageInfoForGridSizeClass:", 4);
  BOOL getsOtherIcons = responds(b, "iconImageInfoForGridSizeClass:") &&
                        returnsNumbers(b, "iconImageInfoForGridSizeClass:", 4);
  BOOL setsIcons = responds(a, "setIconImageInfo:forGridSizeClass:");
  if (getsIcons) {
    for (int i = 0; i < COUNT(gridSizes); ++i) {
      id name = gridName(i);
      if (!name) continue;
      struct Image x = SEND(struct Image, id)(a, sel("iconImageInfoForGridSizeClass:"), name);
      if (!(x.size.width > 0)) continue;
      if (getsOtherIcons) {
        struct Image y = SEND(struct Image, id)(b, sel("iconImageInfoForGridSizeClass:"), name);
        if (y.size.width > 0) {
          x.size = (struct Size){mix(x.size.width, y.size.width, t), mix(x.size.height, y.size.height, t)};
          x.radius += (y.radius - x.radius) * t;
        }
      }
      if (i == 0) {
        // The cache keeps icons for 57 to 60 points, 61 to 64 and so on, and never finds one of
        // 60.67: every start would draw the whole Home Screen's anew.
        x.size = (struct Size){__builtin_round(x.size.width), __builtin_round(x.size.height)};
        icon = x.size.height;
      }
      if (setsIcons) SEND(void, struct Image, id)(a, sel("setIconImageInfo:forGridSizeClass:"), x, name);
    }
  }
  BOOL haveInsets = responds(a, "portraitLayoutInsets") && returnsNumbers(a, "portraitLayoutInsets", 4);
  struct Edges in = haveInsets ? SEND(struct Edges)(a, sel("portraitLayoutInsets")) : (struct Edges){0, 0, 0, 0};
  if (haveInsets && icon > 0) {
    // The App Library is as wide as its icons, spaces and margins. Each of them was rounded, and a
    // page a point wider than the screen scrolls sideways, and drags the Home Screen's pages along.
    if (responds(a, "numberOfPortraitColumns") && returnsUnsigned(a, "numberOfPortraitColumns")) {
      unsigned long columns = SEND(unsigned long)(a, sel("numberOfPortraitColumns"));
      double most = columns > 1 ? (screen.width - in.left - in.right - columns * icon) / (columns - 1) : 0;
      if (most > 0 && responds(a, "appLibraryVisualConfiguration")) {
        id library = get(a, "appLibraryVisualConfiguration");
        for (int i = 0; library && i < COUNT(libraryFields); ++i) {
          const struct Field *field = &libraryFields[i];
          if (!responds(library, field->get) || !responds(library, field->set)) continue;
          if (!returnsNumbers(library, field->get, field->count)) continue;
          struct Size space = SEND(struct Size)(library, sel(field->get));
          if (space.width <= most) continue;
          space.width = __builtin_floor(most * pixels) / pixels;
          SEND(void, struct Size)(library, sel(field->set), space);
        }
      }
    }
    // A short screen has fewer rows rather than icons over each other's names.
    if (responds(a, "numberOfPortraitRows") && returnsUnsigned(a, "numberOfPortraitRows") &&
        responds(a, "setNumberOfPortraitRows:")) {
      unsigned long rows = SEND(unsigned long)(a, sel("numberOfPortraitRows"));
      if (rows == 6) {
        while (rows > 4 && (screen.height - in.top - in.bottom) / rows < icon + 18) --rows;
        SEND(void, unsigned long)(a, sel("setNumberOfPortraitRows:"), rows);
      }
    }
  }
  return a;
}

static id layoutHere(id self, SEL cmd, id location) {
  id layout = originalLayout(self, cmd, location);
  if (below < 0 || !layout) return layout;
  unsigned long options = responds(self, "layoutOptions") ? SEND(unsigned long)(self, sel("layoutOptions")) : optionsSeen;
  id config = blended(options, location);
  if (!config) return layout;
  Class cls = object_getClass(layout);
  if (!cls || !class_getInstanceMethod(cls, sel("initWithLayoutConfiguration:"))) return layout;
  id made = SEND(id, id)(SEND(id)((id)cls, sel("alloc")), sel("initWithLayoutConfiguration:"), config);
  return made ? get(made, "autorelease") : layout;
}

static id initHere(id self, SEL cmd, unsigned long type, unsigned long options) {
  optionsSeen = options;
  if (!known) {
    known = YES;
    id main = (id)NSClassFromString(@"UIScreen");
    if (main && responds(main, "mainScreen")) {
      main = get(main, "mainScreen");
      if (main && responds(main, "bounds") && responds(main, "scale")) {
        struct Edges b = SEND(struct Edges)(main, sel("bounds"));  // x, y, width, height
        double width = b.bottom < b.right ? b.bottom : b.right, height = b.bottom < b.right ? b.right : b.bottom;
        if (width >= 300 && height >= width * 1.7) {
          struct Size own = {0, 0};
          id config = configuration(type, options, rootLocation());
          if (config) own = listSize(config, "portraitListSizeForIconSpacingCalculation");
          BOOL unknown = own.width > 0
              ? own.width != width || own.height != height
              : !stockSize(width, height);
          if (unknown) {
            screen = (struct Size){width, height};
            pixels = SEND(double)(main, sel("scale"));
            below = width < phones[1].width ? 0 : 1;
          }
        }
      }
    }
  }
  return originalInit(self, cmd, below >= 0 ? phones[below].type : type, options);
}

__attribute__((constructor)) static void installHomeLayout(void) {
  @autoreleasepool {
    Class provider = NSClassFromString(@"SBHDefaultIconListLayoutProvider");
    Method init = provider ? class_getInstanceMethod(provider, sel("initWithScreenType:layoutOptions:")) : NULL;
    Method make = provider ? class_getInstanceMethod(provider, sel("makeLayoutForIconLocation:")) : NULL;
    // Each takes self, _cmd, the screen type and the options (or the icon location).
    if (!init || !make || method_getNumberOfArguments(init) != 4 || method_getNumberOfArguments(make) != 3)
      return;
    originalLayout = (void *)method_setImplementation(make, (IMP)layoutHere);
    originalInit = (void *)method_setImplementation(init, (IMP)initHere);
  }
}
