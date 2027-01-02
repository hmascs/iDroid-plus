// SPDX-License-Identifier: GPL-3.0-or-later
//
// What a daemon needs from its bootstrap before it opens a log or a state file.
#pragma once

#include "jbroot.h"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

// Makes the directories the daemons write to. A bootstrap holds only what its packages
// brought, and none of them promises a /tmp. For the same reason the LaunchDaemon plists
// name no StandardErrorPath: launchd does not start a job whose log it cannot open. So
// when stderr goes nowhere, send it (and stdout) to <root>/tmp/<name>-stderr.log here.
static inline void idroid_daemon_setup(const char *name) {
  const char *tmp = idroid_jbpath("/tmp");
  if (mkdir(tmp, 01777) == 0) chmod(tmp, 01777);  // mkdir applies the umask
  mkdir(idroid_jbpath("/var"), 0755);
  mkdir(idroid_jbpath("/var/db"), 0755);

  struct stat null_st, err_st;
  if (stat("/dev/null", &null_st) != 0) return;
  if (fstat(STDERR_FILENO, &err_st) == 0 &&
      !(S_ISCHR(err_st.st_mode) && err_st.st_rdev == null_st.st_rdev)) {
    return;  // a terminal, a pipe or a file: someone reads it
  }
  char relative[96];
  snprintf(relative, sizeof(relative), "/tmp/%s-stderr.log", name);
  const int fd = open(idroid_jbpath(relative), O_WRONLY | O_CREAT | O_APPEND | O_NOFOLLOW, 0644);
  if (fd < 0) return;
  dup2(fd, STDOUT_FILENO);
  dup2(fd, STDERR_FILENO);
  if (fd > STDERR_FILENO) close(fd);
}
