// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"archive/tar"
	"bufio"
	"bytes"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"syscall"

	"golang.org/x/sys/unix"
)

// A data backup is a versioned envelope, a streaming PAX volume and a SHA-256
// trailer. The checksum detects incomplete or damaged backups, not their origin.
// No IPSW, system root, host settings, disks or recovery snapshots are traversed.
const volumePath = "private/var"

func realDir(p string) error {
	st, err := os.Lstat(p)
	if err != nil {
		return err
	}
	if !st.IsDir() {
		return fmt.Errorf("expected a directory: %s", p)
	}
	return nil
}

func dataVolume(root string) (string, error) {
	for _, dir := range []string{root, filepath.Join(root, "private"), filepath.Join(root, volumePath), filepath.Join(root, volumePath, "mobile")} {
		if err := realDir(dir); err != nil {
			return "", err
		}
	}
	return filepath.Join(root, volumePath), nil
}

func dataAttributes(path string) (map[string]string, error) {
	f, err := os.OpenFile(path, os.O_RDONLY|unix.O_NOFOLLOW|unix.O_NONBLOCK, 0)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	fd := int(f.Fd())
	n, err := unix.Flistxattr(fd, nil)
	if err != nil || n == 0 {
		return nil, err
	}
	names := make([]byte, n)
	n, err = unix.Flistxattr(fd, names)
	if err != nil {
		return nil, err
	}
	attrs := make(map[string]string)
	for _, k := range strings.Split(string(names[:n]), "\x00") {
		if !strings.HasPrefix(k, "user.") {
			continue
		}
		size, err := unix.Fgetxattr(fd, k, nil)
		if err != nil {
			return nil, err
		}
		value := make([]byte, size)
		got, err := unix.Fgetxattr(fd, k, value)
		if err != nil {
			return nil, err
		}
		if got != size {
			return nil, errors.New("extended attribute changed")
		}
		attrs[k] = string(value)
	}
	return attrs, nil
}

func visitData(dir string, visit func(string, *tar.Header) error) error {
	links := map[[2]uint64]string{}
	return filepath.Walk(dir, func(path string, info os.FileInfo, err error) error {
		if err != nil {
			return err
		}
		name, err := filepath.Rel(dir, path)
		if err != nil {
			return err
		}
		mode := info.Mode()
		if mode&(os.ModeSocket|os.ModeDevice|os.ModeNamedPipe) != 0 {
			return nil
		}
		target := ""
		if mode&os.ModeSymlink != 0 {
			target, err = os.Readlink(path)
			if err != nil {
				return err
			}
			if !validDataLink(name, target) {
				return errors.New("unsupported symbolic link in user data")
			}
		}
		h, err := tar.FileInfoHeader(info, target)
		if err != nil {
			return err
		}
		h.Name = name
		h.Format = tar.FormatPAX
		h.Uname, h.Gname = "", ""
		h.Uid, h.Gid = 0, 0
		if mode.IsRegular() {
			stat := info.Sys().(*syscall.Stat_t)
			key := [2]uint64{uint64(stat.Dev), stat.Ino}
			if first, ok := links[key]; ok {
				h.Typeflag, h.Linkname, h.Size = tar.TypeLink, first, 0
			} else if stat.Nlink > 1 {
				links[key] = name
			}
		}
		return visit(path, h)
	})
}

func envelope(model, build string) string { return "iDroid+ Data v1\n" + model + "\n" + build + "\n" }

func exportData(dir, model, build string, out io.Writer) error {
	sum := sha256.New()
	w := io.MultiWriter(out, sum)
	if _, err := io.WriteString(w, envelope(model, build)); err != nil {
		return err
	}
	tw := tar.NewWriter(w)
	err := visitData(dir, func(path string, h *tar.Header) error {
		if h.Typeflag == tar.TypeReg || h.Typeflag == tar.TypeDir {
			attrs, err := dataAttributes(path)
			if err != nil {
				return err
			}
			h.Xattrs = attrs
		}
		if err := tw.WriteHeader(h); err != nil {
			return err
		}
		if h.Typeflag != tar.TypeReg {
			return nil
		}
		f, err := os.OpenFile(path, os.O_RDONLY|unix.O_NOFOLLOW|unix.O_NONBLOCK, 0)
		if err != nil {
			return err
		}
		defer f.Close()
		if _, err = io.CopyN(tw, f, h.Size); err != nil {
			return err
		}
		st, err := f.Stat()
		if err != nil {
			return err
		}
		if !st.Mode().IsRegular() || st.Size() != h.Size || !st.ModTime().Equal(h.ModTime) {
			return errors.New("file changed during backup")
		}
		return nil
	})
	if err != nil {
		return err
	}
	if err = tw.Close(); err != nil {
		return err
	}
	_, err = out.Write(sum.Sum(nil))
	return err
}

// Resolve lexically in the guest namespace. Reject host storage paths and
// relative targets above the guest root. Never open the target during restore.
func validDataLink(name, target string) bool {
	if target == "" || len(target) > 4096 {
		return false
	}
	if !filepath.IsAbs(target) {
		target = filepath.Join(volumePath, filepath.Dir(name), target)
		if !filepath.IsLocal(target) {
			return false
		}
	}
	top, _, _ := strings.Cut(strings.TrimPrefix(filepath.Clean(target), "/"), "/")
	switch top {
	case "data", "storage", "sdcard", "proc", "sys", "mnt", "apex":
		return false
	}
	return true
}

func restoreMeta(dir string, h *tar.Header) error {
	path := filepath.Join(dir, h.Name)
	for k, value := range h.Xattrs {
		if !strings.HasPrefix(k, "user.") {
			return errors.New("unexpected extended attribute")
		}
		if err := unix.Lsetxattr(path, k, []byte(value), 0); err != nil {
			return err
		}
	}
	if err := os.Chmod(path, h.FileInfo().Mode()&(os.ModePerm|os.ModeSticky)); err != nil {
		return err
	}
	return os.Chtimes(path, h.ModTime, h.ModTime)
}

// Only create children of directories already created by this pass. Neither a
// symlink nor a hard link may be a parent, even when its target is inside dir.
// dir must be fresh. An empty destination checks the stream without restoring.
func readData(in io.Reader, dir, model, build string, limit int64) error {
	sum := sha256.New()
	r := io.TeeReader(in, sum)
	header := envelope(model, build)
	b := make([]byte, len(header))
	if _, err := io.ReadFull(r, b); err != nil {
		return err
	}
	if string(b) != header {
		return errors.New("wrong data format, device or system build")
	}
	tr := tar.NewReader(r)
	kinds := map[string]byte{}
	var dirs []*tar.Header
	var root *os.Root
	if dir != "" {
		var err error
		root, err = os.OpenRoot(dir)
		if err != nil {
			return err
		}
		defer root.Close()
	}
	for {
		h, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return err
		}
		name := h.Name
		if !filepath.IsLocal(name) || filepath.Clean(name) != name || len(name) > 4096 || kinds[name] != 0 ||
			(name == "." && h.Typeflag != tar.TypeDir) || (name != "." && kinds[filepath.Dir(name)] != tar.TypeDir) {
			return errors.New("invalid or duplicate data path")
		}
		if len(kinds) >= 4000000 || h.Size < 0 || h.Size > limit || (h.Typeflag != tar.TypeReg && h.Size != 0) {
			return errors.New("data exceeds restore limit")
		}
		// Count directory entries and rounded file allocation, including empty files.
		cost := 4096 + ((h.Size + 4095) &^ 4095)
		if cost > limit {
			return errors.New("data exceeds restore limit")
		}
		limit -= cost
		for k := range h.Xattrs {
			if !strings.HasPrefix(k, "user.") {
				return errors.New("unexpected extended attribute")
			}
		}
		kinds[name] = h.Typeflag
		switch h.Typeflag {
		case tar.TypeDir:
			if root != nil {
				if name != "." {
					err = root.Mkdir(name, 0700)
				}
				dirs = append(dirs, h)
			}
		case tar.TypeReg:
			if root == nil {
				_, err = io.CopyN(io.Discard, tr, h.Size)
			} else {
				f, e := root.OpenFile(name, os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0600)
				if e != nil {
					return e
				}
				_, err = io.CopyN(f, tr, h.Size)
				if e = f.Close(); err == nil {
					err = e
				}
				if err == nil {
					err = restoreMeta(dir, h)
				}
			}
		case tar.TypeLink:
			if kinds[h.Linkname] != tar.TypeReg {
				return errors.New("invalid hard link")
			}
			if root != nil {
				err = root.Link(h.Linkname, name)
			}
		case tar.TypeSymlink:
			// Preserve guest paths verbatim, including absolute iOS paths. No read or
			// metadata update in this pass ever dereferences an archive link.
			if !validDataLink(name, h.Linkname) {
				return errors.New("invalid symbolic link")
			}
			if root != nil {
				err = root.Symlink(h.Linkname, name)
			}
		default:
			return errors.New("unsupported data entry")
		}
		if err != nil {
			return err
		}
	}
	if kinds["mobile"] != tar.TypeDir {
		return errors.New("missing mobile data")
	}
	var digest [sha256.Size]byte
	if _, err := io.ReadFull(in, digest[:]); err != nil {
		return err
	}
	if !bytes.Equal(sum.Sum(nil), digest[:]) {
		return errors.New("backup checksum mismatch")
	}
	if n, err := io.ReadFull(in, b[:1]); n != 0 || err != io.EOF {
		return errors.New("unexpected backup trailer")
	}
	for i := len(dirs) - 1; i >= 0; i-- {
		if err := restoreMeta(dir, dirs[i]); err != nil {
			return err
		}
	}
	return nil
}

// Stream directly between independent trees. No third copy of large libraries.
func migrateData(oldRoot, newRoot, model string) error {
	if _, ok := phoneProfiles[model]; !ok {
		return errors.New("phone upgrade only")
	}
	if err := checkInstalledModel(oldRoot, model); err != nil {
		return err
	}
	src, err := dataVolume(oldRoot)
	if err != nil {
		return err
	}
	dst := filepath.Join(newRoot, volumePath)
	if err = realDir(filepath.Dir(dst)); err != nil {
		return err
	}
	if err = realDir(dst); err != nil {
		return err
	}
	seed := dst + ".seed"
	if err = os.Rename(dst, seed); err != nil {
		return err
	}
	if err = os.Mkdir(dst, 0700); err != nil {
		return err
	}
	r, w := io.Pipe()
	done := make(chan error, 1)
	go func() {
		err := exportData(src, model, "migration", w)
		w.CloseWithError(err)
		done <- err
	}()
	err = readData(r, dst, model, "migration", 1<<50)
	r.CloseWithError(err)
	if sendErr := <-done; err != nil {
		return err
	} else if sendErr != nil {
		return sendErr
	}
	// New removable Apple apps are staged by prepareData into the existing
	// containers. Keep old preferences, documents, keybags and device identity.
	entries, err := os.ReadDir(seed)
	if err != nil {
		return err
	}
	for _, e := range entries {
		target := filepath.Join(dst, e.Name())
		if e.Name() == "staged_system_apps" {
			if err = os.RemoveAll(target); err != nil {
				return err
			}
		}
		if _, err = os.Lstat(target); os.IsNotExist(err) {
			if err = os.Rename(filepath.Join(seed, e.Name()), target); err != nil {
				return err
			}
		} else if err != nil {
			return err
		}
	}
	return os.RemoveAll(seed)
}

// Probe both rename operations on the actual destination filesystem before
// downloading firmware or streaming a large backup from a document provider.
func checkDataExchange() error {
	tmp, err := os.MkdirTemp(".", ".exchange-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmp)
	a, b, c := filepath.Join(tmp, "a"), filepath.Join(tmp, "b"), filepath.Join(tmp, "c")
	if err = os.Mkdir(a, 0700); err != nil {
		return err
	}
	if err = os.Mkdir(b, 0700); err != nil {
		return err
	}
	if err = unix.Renameat2(unix.AT_FDCWD, a, unix.AT_FDCWD, c, unix.RENAME_NOREPLACE); err != nil {
		return fmt.Errorf("atomic rename unavailable: %w", err)
	}
	if err = unix.Renameat2(unix.AT_FDCWD, c, unix.AT_FDCWD, b, unix.RENAME_EXCHANGE); err != nil {
		return fmt.Errorf("atomic exchange unavailable: %w", err)
	}
	return nil
}

func exchangeData(active, other string) error {
	for _, path := range []string{active, other} {
		if err := realDir(path); err != nil {
			return err
		}
	}
	if err := syncRoot(active); err != nil {
		return err
	}
	if err := unix.Renameat2(unix.AT_FDCWD, active, unix.AT_FDCWD, other, unix.RENAME_EXCHANGE); err != nil {
		return fmt.Errorf("atomic exchange unavailable: %w", err)
	}
	if err := syncRoot(active); err != nil {
		return fmt.Errorf("switched, flush failed: %w", err)
	}
	return nil
}

func userData(args []string) error {
	if len(args) != 2 {
		return errors.New("expected operation and device")
	}
	action, model := args[0], args[1]
	releases, phone := phoneProfiles[model]
	if _, ok := firmwares[model]; !ok && !phone {
		return errors.New("unknown device")
	}
	const root = "root"
	if err := checkInstalledModel(root, model); err != nil {
		return err
	}
	dir, err := dataVolume(root)
	if err != nil {
		return err
	}
	version, build, err := systemRelease(root)
	if err != nil {
		return err
	}
	if filepath.Base(build) != build || build == "." || build == ".." {
		return errors.New("invalid build")
	}
	snapshot := "data.previous-" + build
	switch action {
	case "version":
		fmt.Println(version, build)
		return nil
	case "size":
		if err = checkDataExchange(); err != nil {
			return err
		}
		var size int64
		err = visitData(dir, func(_ string, h *tar.Header) error { size += 4096 + ((h.Size + 4095) &^ 4095); return nil })
		if err == nil {
			fmt.Println(size)
		}
		return err
	case "export":
		out := bufio.NewWriterSize(os.Stdout, 256<<10)
		if err = exportData(dir, model, build, out); err != nil {
			return err
		}
		return out.Flush()
	case "verify":
		return readData(bufio.NewReaderSize(os.Stdin, 256<<10), "", model, build, 1<<50)
	case "publish", "rollback":
		if !phone {
			return errors.New("phone upgrade only")
		}
		const prior = "root.previous"
		if action == "publish" {
			v, b, e := systemRelease("root.new")
			if e != nil || v != releases[phoneBuild].version || b != phoneBuild {
				return errors.New("unexpected upgrade version")
			}
			if e = checkInstalledModel("root.new", model); e != nil {
				return e
			}
			if _, e = dataVolume("root.new"); e != nil {
				return e
			}
			if e = syncRoot("root.new"); e != nil {
				return e
			}
			if e = unix.Renameat2(unix.AT_FDCWD, "root.new", unix.AT_FDCWD, prior, unix.RENAME_NOREPLACE); e != nil {
				return e
			}
		}
		if err = checkInstalledModel(prior, model); err != nil {
			return err
		}
		if _, err = dataVolume(prior); err != nil {
			return err
		}
		if st, e := os.Lstat(filepath.Join(prior, "sbin/launchd")); e != nil || !st.Mode().IsRegular() {
			return errors.New("incomplete system snapshot")
		}
		return exchangeData(root, prior)
	case "import", "undo":
		if action == "import" {
			if _, err = os.Lstat(snapshot); !os.IsNotExist(err) {
				return errors.New("recovery snapshot already exists or is inaccessible")
			}
			if err = checkDataExchange(); err != nil {
				return err
			}
			const staging = "data.new"
			if err = os.RemoveAll(staging); err != nil {
				return err
			}
			if err = os.Mkdir(staging, 0700); err != nil {
				return err
			}
			defer os.RemoveAll(staging)
			var fs unix.Statfs_t
			if err = unix.Statfs(staging, &fs); err != nil {
				return err
			}
			available := int64(fs.Bavail)*int64(fs.Bsize) - (256 << 20)
			if err = readData(bufio.NewReaderSize(os.Stdin, 256<<10), staging, model, build, available); err != nil {
				return err
			}
			if err = syncRoot(staging); err != nil {
				return err
			}
			if err = unix.Renameat2(unix.AT_FDCWD, staging, unix.AT_FDCWD, snapshot, unix.RENAME_NOREPLACE); err != nil {
				return err
			}
		}
		if err = realDir(snapshot); err != nil {
			return err
		}
		if err = realDir(filepath.Join(snapshot, "mobile")); err != nil {
			return err
		}
		// On the next boot, regenerate device-dependent properties from restored data.
		stamp := filepath.Join(root, registryDir, registryStamp)
		if err = os.Remove(stamp); err != nil && !os.IsNotExist(err) {
			return err
		}
		return exchangeData(dir, snapshot)
	default:
		return errors.New("unknown user data operation")
	}
}
