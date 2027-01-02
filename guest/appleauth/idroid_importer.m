// SPDX-License-Identifier: GPL-3.0-or-later
//
// iAuth authorization importer: a small standalone UIKit app in
// the bootstrap's /Applications.  It lets the user pick a FairPlay authorization file
// (.fpauth or 16-byte credential) via an in-process file browser (or "Open in
// iAuth" from Files) and POSTs the bytes to the idroid-fairplayd loopback API
// (127.0.0.1:6968); the root daemon owns the private key files and the actual
// decryption.  Using an in-process browser avoids UIDocumentPickerViewController
// hanging on a full-screen blank remote scene when iDroid's fileproviderd/bird
// stalls on unsupported FPFS ACLs.  It also signs in to the Apple Configurator
// session of idroid-anisetted (127.0.0.1:6969), including the two-factor code.

#import <Foundation/Foundation.h>
#import <UIKit/UIKit.h>
#import <fcntl.h>
#import <sys/stat.h>
#import <unistd.h>
#import "jbroot.h"

static NSString *const kIDroidFairPlayService = @"http://127.0.0.1:6968";
static NSString *const kIDroidStoreService = @"http://127.0.0.1:6969";
static const NSUInteger kIDroidMaxImportBytes = 16u * 1024u * 1024u;
static const NSUInteger kIDroidScanMaxDepth = 3u;
static const NSUInteger kIDroidScanMaxVisited = 1000u;

typedef NS_ENUM(NSInteger, IDroidAuthFileHint) {
  IDroidAuthFileHintNone = 0,
  IDroidAuthFileHintMacFPAuth = 1,
  IDroidAuthFileHintPhoneCredential = 2,
};

// The English text is the key; <language>.lproj/Localizable.strings holds the translations.
static NSString *IDroidText(NSString *english) {
  return [NSBundle.mainBundle localizedStringForKey:english value:nil table:nil];
}

static NSString *IDroidUnreachableText(NSString *service) {
  return [NSString stringWithFormat:@"%@\n%@", [NSString stringWithFormat:IDroidText(@"Can't reach %@"), service],
                                    IDroidText(@"If you just installed iAuth, restart iDroid.")];
}

static NSString *IDroidNotRunningText(NSString *service) {
  return [NSString stringWithFormat:IDroidText(@"Make sure %@ is running."), service];
}

// The bootstrap's temporary directory: /var/jb/tmp, or the one in RootHide's root.
static NSString *IDroidBootstrapTmp(void) {
  static NSString *path = nil;
  static dispatch_once_t onceToken;
  dispatch_once(&onceToken, ^{
    path = @(idroid_jbpath("/tmp"));
  });
  return path;
}

static UILabel *IDroidMakeLabel(NSString *text, UIFont *font, UIColor *color) {
  UILabel *label = [[UILabel alloc] init];
  label.text = text;
  label.font = font;
  label.textColor = color;
  label.numberOfLines = 0;
  label.translatesAutoresizingMaskIntoConstraints = NO;
  return label;
}

static UIButton *IDroidMakeButton(NSString *title, UIColor *color) {
  UIButton *button = [UIButton buttonWithType:UIButtonTypeSystem];
  [button setTitle:title forState:UIControlStateNormal];
  [button setTitleColor:color forState:UIControlStateNormal];
  button.titleLabel.font = [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline];
  button.titleLabel.adjustsFontSizeToFitWidth = YES;
  button.titleLabel.minimumScaleFactor = 0.6;
  button.layer.cornerRadius = 12;
  button.layer.borderWidth = 1;
  button.layer.borderColor = color.CGColor;
  button.translatesAutoresizingMaskIntoConstraints = NO;
  return button;
}

static NSString *IDroidFormatByteCount(unsigned long long bytes) {
  if (bytes < 1024ull) {
    return [NSString stringWithFormat:@"%llu B", bytes];
  }
  if (bytes < 1024ull * 1024ull) {
    return [NSString stringWithFormat:@"%.1f KB", (double)bytes / 1024.0];
  }
  return [NSString stringWithFormat:@"%.1f MB", (double)bytes / (1024.0 * 1024.0)];
}

static BOOL IDroidHasFPAuthMagic(NSString *path) {
  if (!path.length) return NO;
  int fd = open(path.fileSystemRepresentation, O_RDONLY | O_NONBLOCK);
  if (fd < 0) return NO;
  struct stat st;
  BOOL ok = NO;
  if (fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_size >= 8 &&
      (unsigned long long)st.st_size <= kIDroidMaxImportBytes) {
    char magic[8] = {0};
    ssize_t n = read(fd, magic, sizeof(magic));
    if (n == 8 && memcmp(magic, "IPATFPA1", 8) == 0) {
      ok = YES;
    }
  }
  close(fd);
  return ok;
}

static BOOL IDroidIsIgnoredExtensionForAutoDetect(NSString *ext) {
  if (!ext.length) return NO;
  static NSSet<NSString *> *ignored = nil;
  static dispatch_once_t onceToken;
  dispatch_once(&onceToken, ^{
    ignored = [NSSet setWithArray:@[
      @"log", @"plist", @"sqlite", @"sqlite-shm", @"sqlite-wal", @"db", @"db-shm", @"db-wal",
      @"txt", @"json", @"xml", @"html", @"png", @"jpg", @"jpeg", @"heic", @"webp", @"gif",
      @"mp4", @"mov", @"m4a", @"mp3", @"wav", @"zip", @"ipa", @"deb", @"tar", @"gz", @"pdf",
      @"lock", @"pid", @"sock", @"dylib", @"so", @"a", @"o", @"js", @"css", @"sh"
    ]];
  });
  return [ignored containsObject:ext];
}

static IDroidAuthFileHint IDroidClassifyFile(NSString *path, unsigned long long size, BOOL strictTempDir) {
  if (size == 0 || size > kIDroidMaxImportBytes) return IDroidAuthFileHintNone;
  NSString *name = path.lastPathComponent;
  if (!name.length || [name hasPrefix:@"."]) return IDroidAuthFileHintNone;
  NSString *ext = name.pathExtension.lowercaseString;
  if ([ext isEqualToString:@"fpauth"]) {
    return IDroidAuthFileHintMacFPAuth;
  }
  if (size <= 256ull * 1024ull && !IDroidIsIgnoredExtensionForAutoDetect(ext)) {
    if (IDroidHasFPAuthMagic(path)) {
      return IDroidAuthFileHintMacFPAuth;
    }
  }
  if (size == 16ull && !IDroidIsIgnoredExtensionForAutoDetect(ext)) {
    if (!strictTempDir) {
      return IDroidAuthFileHintPhoneCredential;
    }
    NSString *lower = name.lowercaseString;
    if ([ext isEqualToString:@"bin"] || [ext isEqualToString:@"cred"] ||
        [ext isEqualToString:@"credential"] || [lower containsString:@"cred"] ||
        [lower containsString:@"fairplay"] || [lower containsString:@"fpauth"]) {
      return IDroidAuthFileHintPhoneCredential;
    }
  }
  return IDroidAuthFileHintNone;
}

static NSString *IDroidHintLabel(IDroidAuthFileHint hint) {
  switch (hint) {
    case IDroidAuthFileHintMacFPAuth:
      return IDroidText(@"Mac authorization (.fpauth)");
    case IDroidAuthFileHintPhoneCredential:
      return IDroidText(@"iPhone key (16 bytes)");
    default:
      return nil;
  }
}

@interface IDroidBrowseLocation : NSObject
@property (nonatomic, copy) NSString *title;
@property (nonatomic, copy) NSString *subtitle;
@property (nonatomic, copy) NSString *path;
@property (nonatomic, copy) NSString *symbolName;
@property (nonatomic, assign) BOOL strictTempDir;
@end

@implementation IDroidBrowseLocation
@end

@interface IDroidFileEntry : NSObject
@property (nonatomic, copy) NSString *name;
@property (nonatomic, copy) NSString *path;
@property (nonatomic, copy) NSString *locationLabel;
@property (nonatomic, assign) BOOL isDirectory;
@property (nonatomic, assign) unsigned long long fileSize;
@property (nonatomic, strong) NSDate *modifiedDate;
@property (nonatomic, assign) IDroidAuthFileHint hint;
@end

@implementation IDroidFileEntry
@end

static NSString *IDroidFindLocalStoragePath(void) {
  NSFileManager *fm = [NSFileManager defaultManager];
  NSString *appGroupRoot = @"/private/var/mobile/Containers/Shared/AppGroup";
  NSArray<NSString *> *groups = [fm contentsOfDirectoryAtPath:appGroupRoot error:nil];
  for (NSString *entry in groups) {
    NSString *groupDir = [appGroupRoot stringByAppendingPathComponent:entry];
    NSString *storageDir = [groupDir stringByAppendingPathComponent:@"File Provider Storage"];
    BOOL isDir = NO;
    if (![fm fileExistsAtPath:storageDir isDirectory:&isDir] || !isDir) continue;
    NSString *metaPath = [groupDir stringByAppendingPathComponent:@".com.apple.mobile_container_manager.metadata.plist"];
    NSData *metaData = [NSData dataWithContentsOfFile:metaPath options:0 error:nil];
    if (!metaData.length) continue;
    id plist = [NSPropertyListSerialization propertyListWithData:metaData options:0 format:NULL error:nil];
    if (![plist isKindOfClass:[NSDictionary class]]) continue;
    NSString *ident = plist[@"MCMMetadataIdentifier"];
    if ([ident isKindOfClass:[NSString class]] &&
        [ident isEqualToString:@"group.com.apple.FileProvider.LocalStorage"]) {
      if ([fm contentsOfDirectoryAtPath:storageDir error:nil] != nil) {
        return storageDir;
      }
    }
  }
  return nil;
}

static NSArray<IDroidBrowseLocation *> *IDroidDiscoverLocations(void) {
  NSFileManager *fm = [NSFileManager defaultManager];
  NSMutableArray<IDroidBrowseLocation *> *locations = [NSMutableArray array];
  NSMutableSet<NSString *> *seen = [NSMutableSet set];

  void (^addLocation)(NSString *, NSString *, NSString *, NSString *, BOOL, BOOL) =
      ^(NSString *title, NSString *subtitle, NSString *path, NSString *symbolName,
        BOOL createIfNeeded, BOOL strictTempDir) {
        if (!path.length) return;
        if (createIfNeeded) {
          [fm createDirectoryAtPath:path withIntermediateDirectories:YES attributes:nil error:nil];
        }
        BOOL isDir = NO;
        if (![fm fileExistsAtPath:path isDirectory:&isDir] || !isDir) return;
        if ([fm contentsOfDirectoryAtPath:path error:nil] == nil) return;
        NSString *std = [NSURL fileURLWithPath:path isDirectory:YES].URLByStandardizingPath.path ?: path;
        if ([seen containsObject:std]) return;
        [seen addObject:std];
        IDroidBrowseLocation *loc = [[IDroidBrowseLocation alloc] init];
        loc.title = title;
        loc.subtitle = subtitle;
        loc.path = std;
        loc.symbolName = symbolName;
        loc.strictTempDir = strictTempDir;
        [locations addObject:loc];
      };

  NSString *localStorage = IDroidFindLocalStoragePath();
  if (localStorage.length) {
    addLocation(IDroidText(@"On My iPhone"), IDroidText(@"Files app and Safari downloads"), localStorage, @"iphone", NO, NO);
  }

  NSString *appDocs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES).firstObject;
  addLocation(IDroidText(@"iAuth Documents"), IDroidText(@"Files app → On My iPhone → iAuth"), appDocs, @"folder.badge.person.crop", YES, NO);
  addLocation(IDroidText(@"iDroid Shared Folder"), @"/var/mobile/Media/iDroidShare", @"/private/var/mobile/Media/iDroidShare",
              @"arrow.left.arrow.right.square", NO, NO);
  addLocation(IDroidText(@"Downloads"), @"/var/mobile/Downloads", @"/private/var/mobile/Downloads", @"arrow.down.circle", NO, NO);
  addLocation(IDroidText(@"Documents"), @"/var/mobile/Documents", @"/private/var/mobile/Documents", @"doc.on.doc", NO, NO);
  NSString *jbTmp = IDroidBootstrapTmp();
  addLocation(IDroidText(@"Temporary Files"), jbTmp, jbTmp, @"terminal", NO, YES);
  addLocation(IDroidText(@"System Temporary Files"), @"/private/tmp", @"/private/tmp", @"folder", NO, YES);

  return locations;
}

static BOOL IDroidIsSkippedScanDirectory(NSString *name) {
  static NSSet<NSString *> *skipped = nil;
  static dispatch_once_t onceToken;
  dispatch_once(&onceToken, ^{
    skipped = [NSSet setWithArray:@[
      @"com.apple.springboard.appLibrary", @"Library", @"SystemData", @"PhotoData",
      @"DCIM", @"iTunes_Control", @"MediaAnalysis", @"DownloadStage"
    ]];
  });
  return [name hasPrefix:@"."] || [skipped containsObject:name];
}

static NSArray<IDroidFileEntry *> *IDroidScanCandidateFiles(NSArray<IDroidBrowseLocation *> *locations) {
  NSFileManager *fm = [NSFileManager defaultManager];
  NSMutableArray<IDroidFileEntry *> *results = [NSMutableArray array];
  NSMutableSet<NSString *> *seenPaths = [NSMutableSet set];
  NSUInteger visited = 0;

  for (IDroidBrowseLocation *loc in locations) {
    if (visited >= kIDroidScanMaxVisited) break;
    NSMutableArray<NSDictionary *> *queue = [NSMutableArray arrayWithObject:@{
      @"path": loc.path,
      @"rel": @"",
      @"depth": @0,
    }];
    while (queue.count > 0 && visited < kIDroidScanMaxVisited) {
      NSDictionary *node = queue.firstObject;
      [queue removeObjectAtIndex:0];
      NSString *dirPath = node[@"path"];
      NSString *relPath = node[@"rel"];
      NSUInteger depth = [node[@"depth"] unsignedIntegerValue];

      NSArray<NSString *> *items = [fm contentsOfDirectoryAtPath:dirPath error:nil];
      for (NSString *name in items) {
        if (visited >= kIDroidScanMaxVisited) break;
        if (!name.length || [name hasPrefix:@"."]) continue;
        visited++;

        NSString *fullPath = [dirPath stringByAppendingPathComponent:name];
        struct stat st;
        if (lstat(fullPath.fileSystemRepresentation, &st) != 0) continue;

        if (S_ISDIR(st.st_mode)) {
          if (depth + 1 < kIDroidScanMaxDepth && !IDroidIsSkippedScanDirectory(name)) {
            NSString *childRel = relPath.length ? [relPath stringByAppendingPathComponent:name] : name;
            [queue addObject:@{@"path": fullPath, @"rel": childRel, @"depth": @(depth + 1)}];
          }
          continue;
        }
        if (!S_ISREG(st.st_mode)) continue;

        unsigned long long size = (unsigned long long)st.st_size;
        IDroidAuthFileHint hint = IDroidClassifyFile(fullPath, size, loc.strictTempDir);
        if (hint == IDroidAuthFileHintNone) continue;

        NSString *std = [NSURL fileURLWithPath:fullPath].URLByStandardizingPath.path ?: fullPath;
        if ([seenPaths containsObject:std]) continue;
        [seenPaths addObject:std];

        IDroidFileEntry *entry = [[IDroidFileEntry alloc] init];
        entry.name = name;
        entry.path = std;
        entry.isDirectory = NO;
        entry.fileSize = size;
        entry.modifiedDate = [NSDate dateWithTimeIntervalSince1970:(NSTimeInterval)st.st_mtime];
        entry.hint = hint;
        entry.locationLabel = relPath.length
                                  ? [NSString stringWithFormat:@"%@/%@", loc.title, relPath]
                                  : loc.title;
        [results addObject:entry];
      }
    }
  }

  [results sortUsingComparator:^NSComparisonResult(IDroidFileEntry *a, IDroidFileEntry *b) {
    NSComparisonResult dateCmp = [b.modifiedDate compare:a.modifiedDate];
    if (dateCmp != NSOrderedSame) return dateCmp;
    return [a.name localizedStandardCompare:b.name];
  }];
  return results;
}

static NSArray<IDroidFileEntry *> *IDroidListDirectory(NSString *dirPath, BOOL strictTempDir) {
  NSFileManager *fm = [NSFileManager defaultManager];
  NSArray<NSString *> *items = [fm contentsOfDirectoryAtPath:dirPath error:nil];
  NSMutableArray<IDroidFileEntry *> *dirs = [NSMutableArray array];
  NSMutableArray<IDroidFileEntry *> *files = [NSMutableArray array];

  for (NSString *name in items) {
    if (!name.length || [name hasPrefix:@"."]) continue;
    NSString *fullPath = [dirPath stringByAppendingPathComponent:name];
    struct stat st;
    if (lstat(fullPath.fileSystemRepresentation, &st) != 0) continue;
    // Follow symlinks to regular files only; ignore symlinks to directories to avoid loops.
    if (S_ISLNK(st.st_mode)) {
      if (stat(fullPath.fileSystemRepresentation, &st) != 0 || !S_ISREG(st.st_mode)) continue;
    }
    if (!S_ISDIR(st.st_mode) && !S_ISREG(st.st_mode)) continue;

    IDroidFileEntry *entry = [[IDroidFileEntry alloc] init];
    entry.name = name;
    entry.path = fullPath;
    entry.isDirectory = S_ISDIR(st.st_mode);
    entry.fileSize = entry.isDirectory ? 0ull : (unsigned long long)st.st_size;
    entry.modifiedDate = [NSDate dateWithTimeIntervalSince1970:(NSTimeInterval)st.st_mtime];
    if (entry.isDirectory) {
      [dirs addObject:entry];
    } else {
      entry.hint = IDroidClassifyFile(fullPath, entry.fileSize, strictTempDir);
      [files addObject:entry];
    }
  }

  [dirs sortUsingComparator:^NSComparisonResult(IDroidFileEntry *a, IDroidFileEntry *b) {
    return [a.name localizedStandardCompare:b.name];
  }];
  [files sortUsingComparator:^NSComparisonResult(IDroidFileEntry *a, IDroidFileEntry *b) {
    if ((a.hint != IDroidAuthFileHintNone) != (b.hint != IDroidAuthFileHintNone)) {
      return a.hint != IDroidAuthFileHintNone ? NSOrderedAscending : NSOrderedDescending;
    }
    return [a.name localizedStandardCompare:b.name];
  }];

  NSMutableArray<IDroidFileEntry *> *combined = [NSMutableArray arrayWithCapacity:dirs.count + files.count];
  [combined addObjectsFromArray:dirs];
  [combined addObjectsFromArray:files];
  return combined;
}

typedef void (^IDroidFilePickHandler)(NSURL *url);

@interface IDroidDirectoryViewController : UITableViewController
@property (nonatomic, copy) NSString *directoryPath;
@property (nonatomic, assign) BOOL strictTempDir;
@property (nonatomic, copy) IDroidFilePickHandler pickHandler;
@property (nonatomic, strong) NSArray<IDroidFileEntry *> *entries;
- (instancetype)initWithTitle:(NSString *)title
                         path:(NSString *)path
                strictTempDir:(BOOL)strictTempDir
                  pickHandler:(IDroidFilePickHandler)pickHandler;
@end

@implementation IDroidDirectoryViewController

- (instancetype)initWithTitle:(NSString *)title
                         path:(NSString *)path
                strictTempDir:(BOOL)strictTempDir
                  pickHandler:(IDroidFilePickHandler)pickHandler {
  self = [super initWithStyle:UITableViewStyleInsetGrouped];
  if (self) {
    self.title = title;
    self.directoryPath = path;
    self.strictTempDir = strictTempDir;
    self.pickHandler = pickHandler;
    self.entries = @[];
  }
  return self;
}

- (void)viewDidLoad {
  [super viewDidLoad];
  self.navigationItem.rightBarButtonItem =
      [[UIBarButtonItem alloc] initWithBarButtonSystemItem:UIBarButtonSystemItemRefresh
                                                    target:self
                                                    action:@selector(reloadEntries)];
  UIRefreshControl *refresh = [[UIRefreshControl alloc] init];
  [refresh addTarget:self action:@selector(reloadEntries) forControlEvents:UIControlEventValueChanged];
  self.refreshControl = refresh;
  [self reloadEntries];
}

- (void)reloadEntries {
  NSString *path = self.directoryPath;
  BOOL strictTemp = self.strictTempDir;
  __weak typeof(self) weakSelf = self;
  dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
    NSArray<IDroidFileEntry *> *list = IDroidListDirectory(path, strictTemp);
    dispatch_async(dispatch_get_main_queue(), ^{
      typeof(self) self = weakSelf;
      if (!self) return;
      self.entries = list;
      [self.refreshControl endRefreshing];
      [self.tableView reloadData];
    });
  });
}

- (NSInteger)numberOfSectionsInTableView:(UITableView *)tableView {
  (void)tableView;
  return 1;
}

- (NSInteger)tableView:(UITableView *)tableView numberOfRowsInSection:(NSInteger)section {
  (void)tableView;
  (void)section;
  return (NSInteger)self.entries.count;
}

- (NSString *)tableView:(UITableView *)tableView titleForFooterInSection:(NSInteger)section {
  (void)tableView;
  (void)section;
  if (self.entries.count == 0) {
    return IDroidText(@"No files here. In the Files app, copy a .fpauth file or a 16-byte key to On My iPhone or its iAuth folder, then refresh.");
  }
  return IDroidText(@"Tap a file to import it (.fpauth or a 16-byte iPhone key).");
}

- (UITableViewCell *)tableView:(UITableView *)tableView cellForRowAtIndexPath:(NSIndexPath *)indexPath {
  static NSString *const kCellId = @"DirEntryCell";
  UITableViewCell *cell = [tableView dequeueReusableCellWithIdentifier:kCellId];
  if (!cell) {
    cell = [[UITableViewCell alloc] initWithStyle:UITableViewCellStyleSubtitle reuseIdentifier:kCellId];
  }
  IDroidFileEntry *entry = self.entries[(NSUInteger)indexPath.row];
  cell.textLabel.text = entry.name;
  cell.textLabel.lineBreakMode = NSLineBreakByTruncatingMiddle;
  if (entry.isDirectory) {
    cell.detailTextLabel.text = IDroidText(@"Folder");
    cell.detailTextLabel.textColor = [UIColor secondaryLabelColor];
    cell.imageView.image = [UIImage systemImageNamed:@"folder.fill"];
    cell.imageView.tintColor = [UIColor systemBlueColor];
    cell.accessoryType = UITableViewCellAccessoryDisclosureIndicator;
  } else {
    NSString *sizeText = IDroidFormatByteCount(entry.fileSize);
    NSString *badge = IDroidHintLabel(entry.hint);
    cell.detailTextLabel.text = badge ? [NSString stringWithFormat:@"%@ · %@", badge, sizeText] : sizeText;
    cell.detailTextLabel.textColor =
        entry.hint != IDroidAuthFileHintNone ? [UIColor systemBlueColor] : [UIColor secondaryLabelColor];
    cell.imageView.image =
        [UIImage systemImageNamed:entry.hint != IDroidAuthFileHintNone ? @"key.fill" : @"doc"];
    cell.imageView.tintColor =
        entry.hint != IDroidAuthFileHintNone ? [UIColor systemBlueColor] : [UIColor secondaryLabelColor];
    cell.accessoryType = UITableViewCellAccessoryNone;
  }
  return cell;
}

- (void)tableView:(UITableView *)tableView didSelectRowAtIndexPath:(NSIndexPath *)indexPath {
  [tableView deselectRowAtIndexPath:indexPath animated:YES];
  IDroidFileEntry *entry = self.entries[(NSUInteger)indexPath.row];
  if (entry.isDirectory) {
    IDroidDirectoryViewController *child =
        [[IDroidDirectoryViewController alloc] initWithTitle:entry.name
                                                        path:entry.path
                                               strictTempDir:self.strictTempDir
                                                 pickHandler:self.pickHandler];
    [self.navigationController pushViewController:child animated:YES];
    return;
  }
  NSURL *url = [NSURL fileURLWithPath:entry.path];
  IDroidFilePickHandler handler = self.pickHandler;
  UIViewController *presenter = self.navigationController ?: self;
  [presenter dismissViewControllerAnimated:YES completion:^{
    if (handler) handler(url);
  }];
}

@end

@interface IDroidFileBrowserViewController : UITableViewController
@property (nonatomic, copy) IDroidFilePickHandler pickHandler;
@property (nonatomic, strong) NSArray<IDroidBrowseLocation *> *locations;
@property (nonatomic, strong) NSArray<IDroidFileEntry *> *candidates;
@property (nonatomic, assign) BOOL scanning;
- (instancetype)initWithPickHandler:(IDroidFilePickHandler)pickHandler;
@end

@implementation IDroidFileBrowserViewController

- (instancetype)initWithPickHandler:(IDroidFilePickHandler)pickHandler {
  self = [super initWithStyle:UITableViewStyleInsetGrouped];
  if (self) {
    self.title = IDroidText(@"Choose Authorization File");
    self.pickHandler = pickHandler;
    self.locations = @[];
    self.candidates = @[];
  }
  return self;
}

- (void)viewDidLoad {
  [super viewDidLoad];
  self.navigationItem.leftBarButtonItem =
      [[UIBarButtonItem alloc] initWithTitle:IDroidText(@"Cancel")
                                       style:UIBarButtonItemStylePlain
                                      target:self
                                      action:@selector(cancelTapped)];
  self.navigationItem.rightBarButtonItem =
      [[UIBarButtonItem alloc] initWithBarButtonSystemItem:UIBarButtonSystemItemRefresh
                                                    target:self
                                                    action:@selector(reloadDataAsync)];
  UIRefreshControl *refresh = [[UIRefreshControl alloc] init];
  [refresh addTarget:self action:@selector(reloadDataAsync) forControlEvents:UIControlEventValueChanged];
  self.refreshControl = refresh;
  [self reloadDataAsync];
}

- (void)cancelTapped {
  [self dismissViewControllerAnimated:YES completion:nil];
}

- (void)reloadDataAsync {
  if (self.scanning) return;
  self.scanning = YES;
  __weak typeof(self) weakSelf = self;
  dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
    NSArray<IDroidBrowseLocation *> *locs = IDroidDiscoverLocations();
    NSArray<IDroidFileEntry *> *cands = IDroidScanCandidateFiles(locs);
    dispatch_async(dispatch_get_main_queue(), ^{
      typeof(self) self = weakSelf;
      if (!self) return;
      self.locations = locs;
      self.candidates = cands;
      self.scanning = NO;
      [self.refreshControl endRefreshing];
      [self.tableView reloadData];
    });
  });
}

- (NSInteger)numberOfSectionsInTableView:(UITableView *)tableView {
  (void)tableView;
  return 3;
}

- (NSInteger)tableView:(UITableView *)tableView numberOfRowsInSection:(NSInteger)section {
  (void)tableView;
  if (section == 0) return self.candidates.count > 0 ? (NSInteger)self.candidates.count : 1;
  if (section == 1) return (NSInteger)self.locations.count;
  return 1;
}

- (NSString *)tableView:(UITableView *)tableView titleForHeaderInSection:(NSInteger)section {
  (void)tableView;
  if (section == 0) return IDroidText(@"Authorization Files Found");
  if (section == 1) return IDroidText(@"Browse Folders");
  return IDroidText(@"Other Options");
}

- (NSString *)tableView:(UITableView *)tableView titleForFooterInSection:(NSInteger)section {
  (void)tableView;
  if (section == 0 && self.candidates.count == 0) {
    return IDroidText(@"In the Files app, put authorization.fpauth or a 16-byte key in On My iPhone or its iAuth folder. You can also tap a .fpauth file there to open it with iAuth.");
  }
  return nil;
}

- (UITableViewCell *)tableView:(UITableView *)tableView cellForRowAtIndexPath:(NSIndexPath *)indexPath {
  if (indexPath.section == 0 && self.candidates.count == 0) {
    static NSString *const kEmptyId = @"EmptyCandidateCell";
    UITableViewCell *cell = [tableView dequeueReusableCellWithIdentifier:kEmptyId];
    if (!cell) {
      cell = [[UITableViewCell alloc] initWithStyle:UITableViewCellStyleDefault reuseIdentifier:kEmptyId];
    }
    cell.textLabel.text = self.scanning ? IDroidText(@"Looking for authorization files…") : IDroidText(@"No .fpauth file or 16-byte key found");
    cell.textLabel.textColor = [UIColor secondaryLabelColor];
    cell.selectionStyle = UITableViewCellSelectionStyleNone;
    cell.accessoryType = UITableViewCellAccessoryNone;
    return cell;
  }

  static NSString *const kSubId = @"BrowserSubtitleCell";
  UITableViewCell *cell = [tableView dequeueReusableCellWithIdentifier:kSubId];
  if (!cell) {
    cell = [[UITableViewCell alloc] initWithStyle:UITableViewCellStyleSubtitle reuseIdentifier:kSubId];
  }
  cell.selectionStyle = UITableViewCellSelectionStyleDefault;
  cell.textLabel.textColor = [UIColor labelColor];
  cell.textLabel.lineBreakMode = NSLineBreakByTruncatingMiddle;

  if (indexPath.section == 0) {
    IDroidFileEntry *entry = self.candidates[(NSUInteger)indexPath.row];
    NSString *badge = IDroidHintLabel(entry.hint) ?: @"";
    cell.textLabel.text = entry.name;
    cell.detailTextLabel.text =
        [NSString stringWithFormat:@"%@ · %@ · %@", entry.locationLabel, badge, IDroidFormatByteCount(entry.fileSize)];
    cell.detailTextLabel.textColor = [UIColor secondaryLabelColor];
    cell.imageView.image = [UIImage systemImageNamed:@"key.fill"];
    cell.imageView.tintColor = [UIColor systemBlueColor];
    cell.accessoryType = UITableViewCellAccessoryNone;
    return cell;
  }

  if (indexPath.section == 1) {
    IDroidBrowseLocation *loc = self.locations[(NSUInteger)indexPath.row];
    cell.textLabel.text = loc.title;
    cell.detailTextLabel.text = loc.subtitle;
    cell.detailTextLabel.textColor = [UIColor secondaryLabelColor];
    cell.imageView.image = [UIImage systemImageNamed:loc.symbolName ?: @"folder.fill"];
    cell.imageView.tintColor = [UIColor systemBlueColor];
    cell.accessoryType = UITableViewCellAccessoryDisclosureIndicator;
    return cell;
  }

  cell.textLabel.text = IDroidText(@"Enter File Path");
  cell.detailTextLabel.text = [NSString stringWithFormat:IDroidText(@"For example: %@"),
                                                         @"/var/mobile/Downloads/authorization.fpauth"];
  cell.detailTextLabel.textColor = [UIColor secondaryLabelColor];
  cell.imageView.image = [UIImage systemImageNamed:@"pencil.and.ellipsis.rectangle"];
  cell.imageView.tintColor = [UIColor systemBlueColor];
  cell.accessoryType = UITableViewCellAccessoryNone;
  return cell;
}

- (void)tableView:(UITableView *)tableView didSelectRowAtIndexPath:(NSIndexPath *)indexPath {
  [tableView deselectRowAtIndexPath:indexPath animated:YES];
  if (indexPath.section == 0) {
    if (self.candidates.count == 0) return;
    IDroidFileEntry *entry = self.candidates[(NSUInteger)indexPath.row];
    NSURL *url = [NSURL fileURLWithPath:entry.path];
    IDroidFilePickHandler handler = self.pickHandler;
    [self dismissViewControllerAnimated:YES completion:^{
      if (handler) handler(url);
    }];
    return;
  }

  if (indexPath.section == 1) {
    IDroidBrowseLocation *loc = self.locations[(NSUInteger)indexPath.row];
    IDroidDirectoryViewController *dirVC =
        [[IDroidDirectoryViewController alloc] initWithTitle:loc.title
                                                        path:loc.path
                                               strictTempDir:loc.strictTempDir
                                                 pickHandler:self.pickHandler];
    [self.navigationController pushViewController:dirVC animated:YES];
    return;
  }

  [self promptManualPath];
}

- (void)promptManualPath {
  UIAlertController *alert =
      [UIAlertController alertControllerWithTitle:IDroidText(@"Enter File Path")
                                          message:IDroidText(@"Enter the full path of a .fpauth file or a 16-byte key on this device.")
                                   preferredStyle:UIAlertControllerStyleAlert];
  [alert addTextFieldWithConfigurationHandler:^(UITextField *textField) {
    textField.placeholder = @"/var/mobile/Downloads/authorization.fpauth";
    textField.autocorrectionType = UITextAutocorrectionTypeNo;
    textField.autocapitalizationType = UITextAutocapitalizationTypeNone;
    textField.clearButtonMode = UITextFieldViewModeWhileEditing;
  }];
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"Cancel") style:UIAlertActionStyleCancel handler:nil]];
  __weak typeof(self) weakSelf = self;
  __weak UIAlertController *weakAlert = alert;
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"Import")
                                            style:UIAlertActionStyleDefault
                                          handler:^(UIAlertAction *action) {
                                            (void)action;
                                            typeof(self) self = weakSelf;
                                            UIAlertController *strongAlert = weakAlert;
                                            if (!self || !strongAlert) return;
                                            NSString *raw =
                                                [strongAlert.textFields.firstObject.text
                                                    stringByTrimmingCharactersInSet:
                                                        [NSCharacterSet whitespaceAndNewlineCharacterSet]];
                                            if (!raw.length) return;
                                            NSURL *url = [NSURL fileURLWithPath:raw];
                                            IDroidFilePickHandler handler = self.pickHandler;
                                            UIViewController *presenter = self.navigationController ?: self;
                                            [presenter dismissViewControllerAnimated:YES completion:^{
                                              if (handler) handler(url);
                                            }];
                                          }]];
  [self presentViewController:alert animated:YES completion:nil];
}

@end

@interface IDroidFairPlayImportViewController : UIViewController
@property (nonatomic, strong) UILabel *statusLabel;
@property (nonatomic, strong) UILabel *detailLabel;
@property (nonatomic, strong) UIButton *chooseButton;
@property (nonatomic, strong) UIButton *refreshButton;
@property (nonatomic, strong) UIButton *eraseButton;
@property (nonatomic, strong) UILabel *storeStatusLabel;
@property (nonatomic, strong) UIButton *storeSignInButton;
@property (nonatomic, assign) BOOL busy;
@property (nonatomic, assign) BOOL available;
@property (nonatomic, assign) BOOL pendingPresentPicker;
@property (nonatomic, strong) NSURL *pendingImportURL;
- (void)presentFilePicker;
- (void)importFileAtURL:(NSURL *)url;
@end

@implementation IDroidFairPlayImportViewController

- (instancetype)init {
  self = [super initWithNibName:nil bundle:nil];
  if (self) {
    self.title = @"iAuth";
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(applicationDidBecomeActive:)
                                                 name:UIApplicationDidBecomeActiveNotification
                                               object:nil];
  }
  return self;
}

- (void)dealloc {
  [[NSNotificationCenter defaultCenter] removeObserver:self];
}

- (void)viewDidLoad {
  [super viewDidLoad];
  self.view.backgroundColor = [UIColor systemGroupedBackgroundColor];
  self.navigationItem.largeTitleDisplayMode = UINavigationItemLargeTitleDisplayModeNever;

  UIScrollView *scroll = [[UIScrollView alloc] init];
  scroll.translatesAutoresizingMaskIntoConstraints = NO;
  scroll.alwaysBounceVertical = YES;
  [self.view addSubview:scroll];

  UIStackView *stack = [[UIStackView alloc] init];
  stack.translatesAutoresizingMaskIntoConstraints = NO;
  stack.axis = UILayoutConstraintAxisVertical;
  stack.spacing = 16;
  stack.alignment = UIStackViewAlignmentFill;
  [scroll addSubview:stack];

  UILayoutGuide *safe = self.view.safeAreaLayoutGuide;
  [NSLayoutConstraint activateConstraints:@[
    [scroll.topAnchor constraintEqualToAnchor:safe.topAnchor],
    [scroll.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor],
    [scroll.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor],
    [scroll.bottomAnchor constraintEqualToAnchor:safe.bottomAnchor],
  ]];
  [NSLayoutConstraint activateConstraints:@[
    [stack.topAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.topAnchor constant:16],
    [stack.leadingAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.leadingAnchor constant:16],
    [stack.trailingAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.trailingAnchor constant:-16],
    [stack.bottomAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.bottomAnchor constant:-24],
    [stack.widthAnchor constraintEqualToAnchor:scroll.frameLayoutGuide.widthAnchor constant:-32],
  ]];

  UIView *statusCard = [[UIView alloc] init];
  statusCard.translatesAutoresizingMaskIntoConstraints = NO;
  statusCard.backgroundColor = [UIColor secondarySystemGroupedBackgroundColor];
  statusCard.layer.cornerRadius = 14;
  statusCard.directionalLayoutMargins = NSDirectionalEdgeInsetsMake(16, 16, 16, 16);

  self.statusLabel = IDroidMakeLabel(IDroidText(@"Checking authorization…"), [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline],
                                     [UIColor labelColor]);
  self.detailLabel = IDroidMakeLabel(@" ", [UIFont preferredFontForTextStyle:UIFontTextStyleFootnote],
                                     [UIColor secondaryLabelColor]);

  UIStackView *statusStack = [[UIStackView alloc] initWithArrangedSubviews:@[self.statusLabel, self.detailLabel]];
  statusStack.translatesAutoresizingMaskIntoConstraints = NO;
  statusStack.axis = UILayoutConstraintAxisVertical;
  statusStack.spacing = 6;
  [statusCard addSubview:statusStack];
  [NSLayoutConstraint activateConstraints:@[
    [statusStack.topAnchor constraintEqualToAnchor:statusCard.layoutMarginsGuide.topAnchor],
    [statusStack.leadingAnchor constraintEqualToAnchor:statusCard.layoutMarginsGuide.leadingAnchor],
    [statusStack.trailingAnchor constraintEqualToAnchor:statusCard.layoutMarginsGuide.trailingAnchor],
    [statusStack.bottomAnchor constraintEqualToAnchor:statusCard.layoutMarginsGuide.bottomAnchor],
  ]];
  [stack addArrangedSubview:statusCard];

  self.chooseButton = IDroidMakeButton(IDroidText(@"Choose Authorization File"), [UIColor systemBlueColor]);
  [self.chooseButton setTitleColor:[UIColor whiteColor] forState:UIControlStateNormal];
  self.chooseButton.backgroundColor = [UIColor systemBlueColor];
  self.chooseButton.layer.borderWidth = 0;
  [self.chooseButton addTarget:self action:@selector(chooseFileTapped) forControlEvents:UIControlEventTouchUpInside];
  [self.chooseButton.heightAnchor constraintEqualToConstant:48].active = YES;
  [stack addArrangedSubview:self.chooseButton];

  self.refreshButton = IDroidMakeButton(IDroidText(@"Refresh"), [UIColor systemBlueColor]);
  [self.refreshButton addTarget:self action:@selector(refreshTapped) forControlEvents:UIControlEventTouchUpInside];
  self.eraseButton = IDroidMakeButton(IDroidText(@"Erase Authorization"), [UIColor systemRedColor]);
  [self.eraseButton addTarget:self action:@selector(eraseTapped) forControlEvents:UIControlEventTouchUpInside];
  [self.refreshButton.heightAnchor constraintEqualToConstant:44].active = YES;
  [self.eraseButton.heightAnchor constraintEqualToConstant:44].active = YES;
  UIStackView *buttonRow = [[UIStackView alloc] initWithArrangedSubviews:@[self.refreshButton, self.eraseButton]];
  buttonRow.axis = UILayoutConstraintAxisHorizontal;
  buttonRow.spacing = 12;
  buttonRow.distribution = UIStackViewDistributionFillEqually;
  buttonRow.translatesAutoresizingMaskIntoConstraints = NO;
  [stack addArrangedSubview:buttonRow];

  [stack addArrangedSubview:IDroidMakeLabel(IDroidText(@"iPhone-only apps"),
                                            [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline],
                                            [UIColor labelColor])];
  self.storeStatusLabel = IDroidMakeLabel(@" ", [UIFont preferredFontForTextStyle:UIFontTextStyleFootnote],
                                          [UIColor secondaryLabelColor]);
  [stack addArrangedSubview:self.storeStatusLabel];
  self.storeSignInButton = IDroidMakeButton(IDroidText(@"Sign In to Download…"), [UIColor systemBlueColor]);
  [self.storeSignInButton addTarget:self
                             action:@selector(storeSignInTapped)
                   forControlEvents:UIControlEventTouchUpInside];
  [self.storeSignInButton.heightAnchor constraintEqualToConstant:44].active = YES;
  [stack addArrangedSubview:self.storeSignInButton];

  UILabel *helpTitle = IDroidMakeLabel(IDroidText(@"How to Get an Authorization"), [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline],
                                       [UIColor labelColor]);
  [stack addArrangedSubview:helpTitle];

  NSString *help = [@[
    IDroidText(@"Use the same Apple Account that you download apps with."),
    IDroidText(@"Mac authorization: on a Mac with Apple silicon, sign in to that account and install at least one iPhone or iPad app. Then export a .fpauth file with iOSStore's ipadownload-fpauth or with ipatool-rs fairplay-export-auth."),
    IDroidText(@"iPhone key: on a jailbroken iPhone, create the 16-byte credential file with ipadecrypt."),
    IDroidText(@"Put the file in On My iPhone or its iAuth folder, import it here, then download the app again in the App Store."),
  ] componentsJoinedByString:@"\n\n"];
  UILabel *helpLabel = IDroidMakeLabel(help, [UIFont preferredFontForTextStyle:UIFontTextStyleFootnote],
                                       [UIColor secondaryLabelColor]);
  [stack addArrangedSubview:helpLabel];

  UIButton *docsButton = IDroidMakeButton(IDroidText(@"View Instructions"), [UIColor systemBlueColor]);
  [docsButton addTarget:self action:@selector(openDocs) forControlEvents:UIControlEventTouchUpInside];
  [docsButton.heightAnchor constraintEqualToConstant:44].active = YES;
  [stack addArrangedSubview:docsButton];

  [self updateControls];
}

- (void)viewWillAppear:(BOOL)animated {
  [super viewWillAppear:animated];
  [self refreshStatus];
}

- (void)viewDidAppear:(BOOL)animated {
  [super viewDidAppear:animated];
  [self runPendingActionIfReady];
}

- (void)runPendingActionIfReady {
  if (self.busy || self.presentedViewController || !self.viewIfLoaded.window) return;
  if (self.pendingImportURL) {
    NSURL *url = self.pendingImportURL;
    self.pendingImportURL = nil;
    self.pendingPresentPicker = NO;
    [self importFileAtURL:url];
    return;
  }
  if (self.pendingPresentPicker) {
    self.pendingPresentPicker = NO;
    [self presentFilePicker];
  }
}

- (void)applicationDidBecomeActive:(NSNotification *)notification {
  (void)notification;
  if (!self.busy) [self refreshStatus];
}

- (void)updateControls {
  BOOL idle = !self.busy;
  self.chooseButton.enabled = idle;
  self.refreshButton.enabled = idle;
  self.storeSignInButton.enabled = idle;
  self.storeSignInButton.alpha = idle ? 1.0 : 0.55;
  self.eraseButton.enabled = idle && self.available;
  self.chooseButton.alpha = idle ? 1.0 : 0.55;
  self.refreshButton.alpha = idle ? 1.0 : 0.55;
  self.eraseButton.alpha = (idle && self.available) ? 1.0 : 0.55;
}

- (void)setBusy:(BOOL)busy {
  _busy = busy;
  [self updateControls];
}

- (void)requestMethod:(NSString *)method
                 path:(NSString *)path
                 body:(NSData *)body
          contentType:(NSString *)contentType
           completion:(void (^)(NSDictionary *json, long status, NSError *error))completion {
  [self requestService:kIDroidFairPlayService
                method:method
                  path:path
                  body:body
           contentType:contentType
               timeout:30.0
            completion:completion];
}

- (void)requestService:(NSString *)service
                method:(NSString *)method
                  path:(NSString *)path
                  body:(NSData *)body
           contentType:(NSString *)contentType
               timeout:(NSTimeInterval)timeout
            completion:(void (^)(NSDictionary *json, long status, NSError *error))completion {
  NSURL *url = [NSURL URLWithString:[service stringByAppendingString:path]];
  NSMutableURLRequest *request = [NSMutableURLRequest requestWithURL:url
                                                          cachePolicy:NSURLRequestReloadIgnoringLocalCacheData
                                                      timeoutInterval:timeout];
  request.HTTPMethod = method;
  if (body) request.HTTPBody = body;
  if (contentType.length) [request setValue:contentType forHTTPHeaderField:@"Content-Type"];
  [request setValue:@"application/json" forHTTPHeaderField:@"Accept"];

  NSURLSessionDataTask *task = [[NSURLSession sharedSession]
      dataTaskWithRequest:request
        completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
          long status = [response isKindOfClass:[NSHTTPURLResponse class]]
                            ? (long)[(NSHTTPURLResponse *)response statusCode]
                            : 0;
          id object = nil;
          if (data.length) object = [NSJSONSerialization JSONObjectWithData:data options:0 error:nil];
          NSDictionary *json = [object isKindOfClass:[NSDictionary class]] ? (NSDictionary *)object : nil;
          dispatch_async(dispatch_get_main_queue(), ^{ completion(json, status, error); });
        }];
  [task resume];
}

// The Apple Configurator session idroid-anisetted downloads iPhone-only apps with. Apple ends it
// after a while and wants a two-factor code for a new one, which the App Store has no way to ask for.
- (void)refreshStoreStatus {
  __weak typeof(self) weakSelf = self;
  [self requestService:kIDroidStoreService
                method:@"GET"
                  path:@"/v1/configurator/status"
                  body:nil
           contentType:nil
               timeout:30.0
            completion:^(NSDictionary *json, long status, NSError *error) {
              (void)error;
              typeof(self) self = weakSelf;
              if (!self) return;
              if (status != 200 || !json) {
                self.storeStatusLabel.text = IDroidUnreachableText(@"idroid-anisetted");
              } else if ([json[@"authenticated"] boolValue]) {
                self.storeStatusLabel.text = IDroidText(@"Signed in. If the App Store still says an app is not compatible, sign in again.");
              } else {
                self.storeStatusLabel.text = IDroidText(@"Not signed in. The App Store will say “App Not Compatible” for apps that aren't offered on Macs.");
              }
            }];
}

- (void)storeSignInTapped {
  UIAlertController *alert = [UIAlertController
      alertControllerWithTitle:IDroidText(@"Sign In to Apple Account")
                       message:IDroidText(@"Use the account you use in the App Store. The password goes to Apple only and is not saved.")
                preferredStyle:UIAlertControllerStyleAlert];
  [alert addTextFieldWithConfigurationHandler:^(UITextField *textField) {
    textField.placeholder = IDroidText(@"Email or Phone Number");
    textField.keyboardType = UIKeyboardTypeEmailAddress;
    textField.autocorrectionType = UITextAutocorrectionTypeNo;
    textField.autocapitalizationType = UITextAutocapitalizationTypeNone;
  }];
  [alert addTextFieldWithConfigurationHandler:^(UITextField *textField) {
    textField.placeholder = IDroidText(@"Password");
    textField.secureTextEntry = YES;
  }];
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"Cancel")
                                            style:UIAlertActionStyleCancel
                                          handler:nil]];
  __weak typeof(self) weakSelf = self;
  __weak UIAlertController *weakAlert = alert;
  [alert addAction:[UIAlertAction
                       actionWithTitle:IDroidText(@"Sign In")
                                 style:UIAlertActionStyleDefault
                               handler:^(UIAlertAction *action) {
                                 (void)action;
                                 NSArray<UITextField *> *fields = weakAlert.textFields;
                                 if (fields.count < 2) return;
                                 NSString *account = [fields[0].text
                                     stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
                                 NSString *password = fields[1].text;
                                 if (!account.length || !password.length) return;
                                 [weakSelf storeSignInWithAccount:account password:password code:nil];
                               }]];
  [self presentViewController:alert animated:YES completion:nil];
}

- (void)promptStoreCodeForAccount:(NSString *)account password:(NSString *)password retry:(BOOL)retry {
  NSString *message =
      retry ? IDroidText(@"Apple didn't accept the code or the password. Enter the code again, or cancel and start over.")
            : IDroidText(@"Enter the code Apple sent to your other devices. If none arrives, cancel and check the password.");
  UIAlertController *alert = [UIAlertController alertControllerWithTitle:IDroidText(@"Two-Factor Authentication")
                                                                 message:message
                                                          preferredStyle:UIAlertControllerStyleAlert];
  [alert addTextFieldWithConfigurationHandler:^(UITextField *textField) {
    textField.placeholder = @"123456";
    textField.keyboardType = UIKeyboardTypeNumberPad;
    textField.textContentType = UITextContentTypeOneTimeCode;
  }];
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"Cancel")
                                            style:UIAlertActionStyleCancel
                                          handler:nil]];
  __weak typeof(self) weakSelf = self;
  __weak UIAlertController *weakAlert = alert;
  [alert addAction:[UIAlertAction
                       actionWithTitle:IDroidText(@"Continue")
                                 style:UIAlertActionStyleDefault
                               handler:^(UIAlertAction *action) {
                                 (void)action;
                                 NSString *code = [weakAlert.textFields.firstObject.text
                                     stringByReplacingOccurrencesOfString:@" "
                                                               withString:@""];
                                 if (!code.length) return;
                                 [weakSelf storeSignInWithAccount:account password:password code:code];
                               }]];
  [self presentViewController:alert animated:YES completion:nil];
}

- (void)storeSignInWithAccount:(NSString *)account password:(NSString *)password code:(NSString *)code {
  if (self.busy) return;
  NSMutableDictionary *payload = [NSMutableDictionary dictionaryWithDictionary:@{
    @"email": account,
    @"password": password,
  }];
  if (code.length) payload[@"code"] = code;
  NSData *body = [NSJSONSerialization dataWithJSONObject:payload options:0 error:nil];
  if (!body) return;
  self.busy = YES;
  self.storeStatusLabel.text = IDroidText(@"Signing in…");
  __weak typeof(self) weakSelf = self;
  [self requestService:kIDroidStoreService
                method:@"POST"
                  path:@"/v1/configurator/auth"
                  body:body
           contentType:@"application/json"
               timeout:120.0
            completion:^(NSDictionary *json, long status, NSError *error) {
              typeof(self) self = weakSelf;
              if (!self) return;
              self.busy = NO;
              [self refreshStoreStatus];
              if (status == 200) {
                [self alertTitle:IDroidText(@"Signed In")
                         message:IDroidText(@"Go back to the App Store and download the app again.")
                            then:^{ [self runPendingActionIfReady]; }];
                return;
              }
              if ([json[@"needs_2fa"] boolValue]) {
                [self promptStoreCodeForAccount:account password:password retry:code.length > 0];
                return;
              }
              NSString *reason = [json[@"error"] isKindOfClass:[NSString class]]
                                     ? json[@"error"]
                                     : (error.localizedDescription
                                            ?: IDroidNotRunningText(@"idroid-anisetted"));
              [self alertTitle:IDroidText(@"Sign-In Failed")
                       message:reason
                          then:^{ [self runPendingActionIfReady]; }];
            }];
}

- (void)refreshStatus {
  if (self.busy) return;
  [self refreshStoreStatus];
  self.busy = YES;
  self.statusLabel.text = IDroidText(@"Checking authorization…");
  __weak typeof(self) weakSelf = self;
  [self requestMethod:@"GET"
                  path:@"/v1/fairplay/status"
                  body:nil
           contentType:nil
            completion:^(NSDictionary *json, long status, NSError *error) {
              typeof(self) self = weakSelf;
              if (!self) return;
              self.busy = NO;
              if (error || status != 200 || !json) {
                self.available = NO;
                self.statusLabel.text = [NSString stringWithFormat:IDroidText(@"Can't reach %@"), @"idroid-fairplayd"];
                NSString *hint = IDroidText(@"If you just installed iAuth, restart iDroid.");
                NSString *reason = error.localizedDescription;
                self.detailLabel.text = reason ? [NSString stringWithFormat:@"%@\n%@", reason, hint] : hint;
                [self updateControls];
                [self runPendingActionIfReady];
                return;
              }
              BOOL authorization = [json[@"authorization"] boolValue];
              NSInteger credentials = [json[@"credentials"] integerValue];
              BOOL available = [json[@"available"] boolValue];
              self.available = available;
              self.statusLabel.text = available ? IDroidText(@"Authorization imported") : IDroidText(@"No authorization imported");
              NSMutableArray<NSString *> *parts = [NSMutableArray array];
              if (authorization) [parts addObject:IDroidText(@"Mac authorization (.fpauth)")];
              if (credentials > 0) [parts addObject:[NSString stringWithFormat:IDroidText(@"iPhone keys: %ld"), (long)credentials]];
              if (parts.count == 0) [parts addObject:IDroidText(@"Choose a .fpauth file or a 16-byte key.")];
              if ([json[@"authorization_error"] isKindOfClass:[NSString class]] &&
                  [(NSString *)json[@"authorization_error"] length] > 0) {
                [parts addObject:[NSString stringWithFormat:IDroidText(@"Invalid authorization file: %@"), json[@"authorization_error"]]];
              }
              self.detailLabel.text = [parts componentsJoinedByString:@"\n"];
              [self updateControls];
              [self runPendingActionIfReady];
            }];
}

- (void)chooseFileTapped {
  [self presentFilePicker];
}

- (void)presentFilePicker {
  if (self.busy || self.presentedViewController || !self.viewIfLoaded.window) {
    self.pendingPresentPicker = YES;
    return;
  }
  __weak typeof(self) weakSelf = self;
  IDroidFileBrowserViewController *browser =
      [[IDroidFileBrowserViewController alloc] initWithPickHandler:^(NSURL *url) {
        typeof(self) self = weakSelf;
        if (self && url) [self importFileAtURL:url];
      }];
  UINavigationController *nav = [[UINavigationController alloc] initWithRootViewController:browser];
  nav.modalPresentationStyle = UIModalPresentationPageSheet;
  [self presentViewController:nav animated:YES completion:nil];
}

- (void)cleanupTempCopyIfOwned:(NSURL *)url {
  if (!url.isFileURL) return;
  NSString *tmpRoot = [[NSURL fileURLWithPath:NSTemporaryDirectory() isDirectory:YES]
                           .URLByStandardizingPath.path stringByAppendingString:@"/"];
  NSString *filePath = url.URLByStandardizingPath.path;
  if (tmpRoot.length > 1 && [filePath hasPrefix:tmpRoot]) {
    [[NSFileManager defaultManager] removeItemAtURL:url error:nil];
  }
}

- (void)importFileAtURL:(NSURL *)url {
  if (!url) return;
  if (self.busy) {
    self.pendingImportURL = url;
    return;
  }
  if (self.presentedViewController) {
    __weak typeof(self) weakSelf = self;
    [self dismissViewControllerAnimated:YES completion:^{
      [weakSelf importFileAtURL:url];
    }];
    return;
  }
  BOOL scoped = [url startAccessingSecurityScopedResource];
  struct stat st;
  if (!url.isFileURL || stat(url.fileSystemRepresentation, &st) != 0 || !S_ISREG(st.st_mode)) {
    if (scoped) [url stopAccessingSecurityScopedResource];
    [self cleanupTempCopyIfOwned:url];
    [self alertTitle:IDroidText(@"Can't Read File") message:IDroidText(@"The file doesn't exist or isn't a regular file.")];
    return;
  }
  if ((unsigned long long)st.st_size > kIDroidMaxImportBytes) {
    if (scoped) [url stopAccessingSecurityScopedResource];
    [self cleanupTempCopyIfOwned:url];
    [self alertTitle:IDroidText(@"File Too Large") message:IDroidText(@"Authorization files can't be larger than 16 MB.")];
    return;
  }
  NSError *readError = nil;
  NSData *data = [NSData dataWithContentsOfURL:url options:0 error:&readError];
  if (scoped) [url stopAccessingSecurityScopedResource];
  [self cleanupTempCopyIfOwned:url];
  if (!data.length) {
    [self alertTitle:IDroidText(@"Can't Read File") message:readError.localizedDescription ?: IDroidText(@"The file is empty or can't be read.")];
    return;
  }
  if (data.length > kIDroidMaxImportBytes) {
    [self alertTitle:IDroidText(@"File Too Large") message:IDroidText(@"Authorization files can't be larger than 16 MB.")];
    return;
  }
  [self performImportData:data];
}

- (void)performImportData:(NSData *)data {
  if (self.busy) return;
  self.busy = YES;
  self.statusLabel.text = IDroidText(@"Importing authorization…");
  __weak typeof(self) weakSelf = self;
  [self requestMethod:@"POST"
                  path:@"/v1/fairplay/import?replace=1"
                  body:data
           contentType:@"application/octet-stream"
            completion:^(NSDictionary *json, long status, NSError *error) {
              typeof(self) self = weakSelf;
              if (!self) return;
              self.busy = NO;
              if (status == 200 && [json[@"ok"] boolValue]) {
                NSString *kind = [json[@"kind"] isKindOfClass:[NSString class]] ? json[@"kind"] : @"";
                NSString *message = [kind isEqualToString:@"credential"] ? IDroidText(@"iPhone key (16 bytes)")
                                                                           : IDroidText(@"Mac authorization (.fpauth)");
                [self alertTitle:IDroidText(@"Authorization imported") message:message then:^{ [self refreshStatus]; }];
              } else {
                NSString *reason = [json[@"error"] isKindOfClass:[NSString class]]
                                       ? json[@"error"]
                                       : (error.localizedDescription ?: IDroidNotRunningText(@"idroid-fairplayd"));
                [self alertTitle:IDroidText(@"Import Failed") message:reason then:^{ [self refreshStatus]; }];
              }
            }];
}

- (void)eraseTapped {
  UIAlertController *alert =
      [UIAlertController alertControllerWithTitle:IDroidText(@"Erase FairPlay authorization?")
                                          message:IDroidText(@"This deletes the saved .fpauth file and iPhone keys and clears decrypted temporary apps. You'll need to import them again.")
                                   preferredStyle:UIAlertControllerStyleAlert];
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"Cancel") style:UIAlertActionStyleCancel handler:nil]];
  __weak typeof(self) weakSelf = self;
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"Erase")
                                            style:UIAlertActionStyleDestructive
                                          handler:^(UIAlertAction *action) {
                                            (void)action;
                                            [weakSelf performErase];
                                          }]];
  [self presentViewController:alert animated:YES completion:nil];
}

- (void)performErase {
  if (self.busy) return;
  self.busy = YES;
  __weak typeof(self) weakSelf = self;
  NSData *body = [@"{}" dataUsingEncoding:NSUTF8StringEncoding];
  [self requestMethod:@"POST"
                  path:@"/v1/fairplay/erase"
                  body:body
           contentType:@"application/json"
            completion:^(NSDictionary *json, long status, NSError *error) {
              typeof(self) self = weakSelf;
              if (!self) return;
              self.busy = NO;
              if (status == 200) {
                [self alertTitle:IDroidText(@"Authorization Erased") message:IDroidText(@"Import an authorization again before you download new apps.") then:^{ [self refreshStatus]; }];
              } else {
                NSString *reason = [json[@"error"] isKindOfClass:[NSString class]]
                                       ? json[@"error"]
                                       : (error.localizedDescription ?: IDroidNotRunningText(@"idroid-fairplayd"));
                [self alertTitle:IDroidText(@"Erase Failed") message:reason then:^{ [self refreshStatus]; }];
              }
            }];
}

- (void)refreshTapped {
  [self refreshStatus];
}

- (void)openDocs {
  NSURL *url = [NSURL URLWithString:@"https://github.com/tiann/iauth/blob/main/README.md"];
  if (url) [[UIApplication sharedApplication] openURL:url options:@{} completionHandler:nil];
}

- (void)alertTitle:(NSString *)title message:(NSString *)message then:(void (^)(void))then {
  UIAlertController *alert = [UIAlertController alertControllerWithTitle:title
                                                                 message:message
                                                          preferredStyle:UIAlertControllerStyleAlert];
  [alert addAction:[UIAlertAction actionWithTitle:IDroidText(@"OK")
                                            style:UIAlertActionStyleDefault
                                          handler:^(UIAlertAction *action) {
                                            (void)action;
                                            if (then) then();
                                          }]];
  [self presentViewController:alert animated:YES completion:nil];
}

- (void)alertTitle:(NSString *)title message:(NSString *)message {
  [self alertTitle:title message:message then:nil];
}

@end

@interface IDroidFairPlayImportAppDelegate : UIResponder <UIApplicationDelegate>
@end

@implementation IDroidFairPlayImportAppDelegate

- (BOOL)application:(UIApplication *)application didFinishLaunchingWithOptions:(NSDictionary *)launchOptions {
  (void)application;
  (void)launchOptions;
  return YES;
}

@end

@interface IDroidFairPlayImportSceneDelegate : UIResponder <UIWindowSceneDelegate>
@property (nonatomic, strong) UIWindow *window;
@property (nonatomic, strong) IDroidFairPlayImportViewController *controller;
@end

@implementation IDroidFairPlayImportSceneDelegate

- (void)scene:(UIScene *)scene
    willConnectToSession:(UISceneSession *)session
                 options:(UISceneConnectionOptions *)connectionOptions {
  (void)session;
  if (![scene isKindOfClass:[UIWindowScene class]]) return;
  self.controller = [[IDroidFairPlayImportViewController alloc] init];
  UINavigationController *navigation =
      [[UINavigationController alloc] initWithRootViewController:self.controller];
  self.window = [[UIWindow alloc] initWithWindowScene:(UIWindowScene *)scene];
  self.window.rootViewController = navigation;
  [self.window makeKeyAndVisible];
  if (connectionOptions.URLContexts.count) {
    NSSet<UIOpenURLContext *> *contexts = connectionOptions.URLContexts;
    dispatch_async(dispatch_get_main_queue(), ^{ [self handleURLContexts:contexts]; });
  }
}

- (void)handleURLContexts:(NSSet<UIOpenURLContext *> *)URLContexts {
  for (UIOpenURLContext *context in URLContexts) {
    NSURL *url = context.URL;
    if ([url.scheme.lowercaseString isEqualToString:@"idroidappleauth"]) {
      [self.controller presentFilePicker];
      break;
    }
    if (url.isFileURL) {
      [self.controller importFileAtURL:url];
      break;
    }
  }
}

- (void)scene:(UIScene *)scene openURLContexts:(NSSet<UIOpenURLContext *> *)URLContexts {
  (void)scene;
  [self handleURLContexts:URLContexts];
}

@end

int main(int argc, char *argv[]) {
  @autoreleasepool {
    return UIApplicationMain(argc, argv, nil, NSStringFromClass([IDroidFairPlayImportAppDelegate class]));
  }
}
