// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

import static java.nio.file.FileVisitResult.CONTINUE;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The unpublished installation, separate from both the installed root and the download. */
final class FirmwareStaging {
    static File dir(File home) {
        return new File(home, "root.new");
    }

    static boolean exists(File home) {
        return Files.isDirectory(home.toPath(), NOFOLLOW_LINKS)
                && Files.isDirectory(dir(home).toPath(), NOFOLLOW_LINKS);
    }

    static File trash(File home) {
        return new File(home, "maintenance.trash");
    }

    // Detach a snapshot before deleting any of its files. If cleanup is interrupted,
    // the remaining files can only be cleaned up, never selected for recovery.
    static File detach(File home, File snapshot) throws IOException {
        File trash = trash(home);
        String name = snapshot.getName();
        if (!home.equals(snapshot.getParentFile())
                || !(name.equals("root.previous") || name.matches("data[.]previous-[A-Za-z0-9]+"))
                || !Files.isDirectory(home.toPath(), NOFOLLOW_LINKS)
                || !Files.isDirectory(snapshot.toPath(), NOFOLLOW_LINKS)
                || !Files.notExists(trash.toPath(), NOFOLLOW_LINKS))
            throw new IOException("Cannot detach " + name);
        Files.move(snapshot.toPath(), trash.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return trash;
    }

    static void clear(File home) throws IOException {
        if (!exists(home)) throw new IOException("No staging directory");
        // 只清理解包目录。固件内的符号链接只删除链接本身，中断后可再次清理。
        Files.walkFileTree(dir(home).toPath(), new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return CONTINUE;
            }
        });
    }
}
