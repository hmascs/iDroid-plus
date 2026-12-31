// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;

class FirmwareDownload {
    static File file(File directory, String member) { return new File(directory, member.substring(member.lastIndexOf('/') + 1)); }
    static boolean deleteMember(File directory, String member) { return file(directory, member).delete(); }
}
