#!/usr/bin/env python3
"""Audit the multi-AI sync branches of this repository (read-only).

The `.ai-sync/*.md` protocol asks every task to keep its own record on an
`ai-sync/<task>` branch. Nothing checked, until now, that the *shared* picture
stays consistent: whether a branch still needs merging, whether it drags
somebody else's record backwards, whether it carries a stale duplicate of a
commit that already landed on `main`, and where two pending branches touch the
same file. This script answers those questions in one pass and changes nothing
in the repository (apart from an optional throw-away worktree used by
`--dry-merge`, which is removed before exiting).

Usage:
    scripts/ai-sync-check.py                  # audit against origin/main
    scripts/ai-sync-check.py --fetch          # git fetch --all --prune first
    scripts/ai-sync-check.py --dry-merge      # also simulate the merges
    scripts/ai-sync-check.py --markdown       # tables ready for a sync record
    scripts/ai-sync-check.py --strict         # exit 1 on a boundary violation

Findings it reports:
    * unmerged     : commits on ai-sync/<task> that `main` does not have yet
    * stale dup    : a branch commit whose subject already exists on `main`
                     under another hash (a pre-rebase copy). Merging such a
                     branch replays the old content, so it must be rebased or
                     merged with the conflicting paths taken from `main`.
    * boundary     : a branch edits `.ai-sync/<other>.md` — the one thing the
                     protocol forbids.
    * overlap      : two pending branches modify the same non-record file.
"""

import argparse
import subprocess
import sys
from pathlib import Path

RECORD_DIR = ".ai-sync/"

# Set by repo_root(); every later git call runs here, so the script also works
# from outside the checkout.
_ROOT = None


def git(*args, cwd=None, check=True):
    proc = subprocess.run(
        ["git", *args], cwd=cwd or _ROOT, capture_output=True, text=True)
    if check and proc.returncode != 0:
        raise SystemExit(
            "git %s failed (%d): %s" % (" ".join(args),
                                        proc.returncode,
                                        proc.stderr.strip()))
    return proc


def repo_root():
    """The checkout this script lives in, so it also runs from elsewhere."""
    for start in (Path(__file__).resolve().parent, Path.cwd()):
        proc = git("rev-parse", "--show-toplevel", cwd=start, check=False)
        if proc.returncode == 0 and proc.stdout.strip():
            root = Path(proc.stdout.strip())
            globals()["_ROOT"] = str(root)
            return root
    raise SystemExit("not inside a git checkout of iDroid-plus")


def remote_branches():
    out = git("for-each-ref", "--format=%(refname:short)",
              "refs/remotes/origin/ai-sync").stdout
    return [line.strip() for line in out.splitlines() if line.strip()]


def task_name(branch):
    # origin/ai-sync/<task> -> <task>
    return branch.split("ai-sync/", 1)[-1]


def commits(base, branch):
    out = git("log", "--format=%H%x09%s", "%s..%s" % (base, branch)).stdout
    rows = []
    for line in out.splitlines():
        if not line.strip():
            continue
        sha, _, subject = line.partition("\t")
        rows.append((sha, subject))
    return rows


def changed_files(base, branch):
    """Files the branch's own commits touch — not `diff base...branch`.

    A branch that is merely behind `base` would otherwise "change" every file
    the baseline advanced, and a stale copy of an old commit would look like
    the branch had edited somebody else's record when it only sits behind.
    What matters is what its commits actually edit: `log --name-only` over the
    commits `base` does not already contain.
    """
    out = git("log", "--format=", "--name-only",
              "%s..%s" % (base, branch)).stdout
    return sorted({line.strip() for line in out.splitlines() if line.strip()})


def content_differs(base, branch, path):
    """True when the branch's version of `path` differs from the baseline's.

    A commit may touch a file and still leave it exactly as `base` has it (a
    duplicated delivery commit replayed by `pull --rebase` does that). Those
    touch nothing when merged, so they must not be reported as a change.
    """
    proc = git("diff", "--quiet", base, branch, "--", path, check=False)
    return proc.returncode == 1


def stale_notes(base, branch, stale):
    """Split duplicated commits into harmful and content-neutral ones."""
    harmful = neutral = 0
    for sha in stale:
        touched = [line.strip() for line in git(
            "show", "--format=", "--name-only", sha).stdout.splitlines()
            if line.strip()]
        if any(content_differs(base, branch, path) for path in touched):
            harmful += 1
        else:
            neutral += 1
    return harmful, neutral


def last_update(branch):
    return git("log", "-1", "--format=%ci", branch).stdout.strip()


def main_subjects(base):
    out = git("log", "--format=%s", base).stdout
    return {line.strip() for line in out.splitlines() if line.strip()}


def dry_merge_conflicts(root, base, branches):
    """Simulate `git merge <branch>` for each branch in a throw-away worktree."""
    import tempfile

    results = {}
    with tempfile.TemporaryDirectory(prefix="ai-sync-") as tmp:
        probe = str(Path(tmp) / "probe")
        git("worktree", "add", "--detach", "-q", probe, base, cwd=root)
        try:
            for branch in branches:
                merge = git("merge", "--no-commit", "--no-ff", branch,
                            cwd=probe, check=False)
                if merge.returncode == 0:
                    results[branch] = []
                else:
                    conflicted = git("diff", "--name-only", "--diff-filter=U",
                                     cwd=probe, check=False).stdout
                    names = [n.strip() for n in conflicted.splitlines() if n.strip()]
                    if not names:
                        # an unrelated failure (dirty worktree, missing identity)
                        names = ["<merge failed: %s>" % merge.stderr.strip().splitlines()[-1:]]
                    results[branch] = names
                git("merge", "--abort", cwd=probe, check=False)
                git("reset", "--hard", "-q", "HEAD", cwd=probe, check=False)
        finally:
            git("worktree", "remove", "--force", probe, cwd=root, check=False)
    return results


def audit(base, with_dry_merge):
    rows = []
    subjects_on_main = main_subjects(base)
    for branch in remote_branches():
        task = task_name(branch)
        ahead = commits(base, branch)
        touched = changed_files(base, branch) if ahead else []
        files = [f for f in touched if content_differs(base, branch, f)]
        stale = [sha for sha, subject in ahead if subject in subjects_on_main]
        boundary = sorted(
            f for f in files
            if f.startswith(RECORD_DIR)
            and f[len(RECORD_DIR):] != task + ".md")
        rows.append({
            "branch": branch,
            "task": task,
            "ahead": ahead,
            "behind": int(git("rev-list", "--count",
                              "%s..%s" % (branch, base)).stdout.strip() or 0),
            "files": files,
            "stale": stale,
            "stale_neutral": stale_notes(base, branch, stale) if stale else (0, 0),
            "boundary": boundary,
            "updated": last_update(branch),
            "conflicts": [],
        })

    pending = [r for r in rows if r["ahead"]]
    if with_dry_merge and pending:
        conflicts = dry_merge_conflicts(
            repo_root(), base, [r["branch"] for r in pending])
        for row in pending:
            row["conflicts"] = conflicts.get(row["branch"], [])

    overlaps = []
    for i, left in enumerate(pending):
        left_code = {f for f in left["files"] if not f.startswith(RECORD_DIR)}
        for right in pending[i + 1:]:
            right_code = {f for f in right["files"] if not f.startswith(RECORD_DIR)}
            shared = sorted(left_code & right_code)
            if shared:
                overlaps.append((left["task"], right["task"], shared))
    return rows, pending, overlaps


def merge_advice(row):
    """A stale duplicate usually means the conflicts are all "keep main"."""
    if not row["conflicts"] or not row["stale"]:
        return ""
    return ("重复提交带回了旧内容：冲突按 main 一侧解决后再提交，"
            "只保留本任务的代码改动")


def print_report(rows, pending, overlaps, markdown, base, dry):
    if markdown:
        print("| 同步分支 | 未合入提交 | 待更新 | 状态 | 最后更新 |")
        print("|---|---|---|---|---|")
        for r in rows:
            if r["ahead"]:
                notes = []
                if r["stale"]:
                    harmful, neutral = r["stale_neutral"]
                    if harmful:
                        notes.append("含 %d 个已落后于 main 的重复提交（会改内容）"
                                     % harmful)
                    if neutral:
                        notes.append("%d 个重复提交内容中性（合并后不改变内容）"
                                     % neutral)
                if r["boundary"]:
                    notes.append("越界改 %s" % "、".join(
                        "`%s`" % f for f in r["boundary"]))
                if r["conflicts"]:
                    notes.append("合并冲突 %s" % "、".join(
                        "`%s`" % f for f in r["conflicts"]))
                state = "；".join(notes) if notes else "可干净合并"
                print("| `%s` | %d | 落后 %d | %s | %s |"
                      % (r["branch"], len(r["ahead"]), r["behind"],
                         state, r["updated"]))
            else:
                print("| `%s` | 0（已合入） | 落后 %d | 无待合并改动 | %s |"
                      % (r["branch"], r["behind"], r["updated"]))
        advice = [(r["task"], merge_advice(r)) for r in pending]
        advice = [(task, note) for task, note in advice if note]
        if advice:
            print()
            for task, note in advice:
                print("`%s`：%s。" % (task, note))
        if overlaps:
            print("\n| 分支 A | 分支 B | 共同修改的代码文件 |")
            print("|---|---|---|")
            for left, right, shared in overlaps:
                print("| `%s` | `%s` | %s |"
                      % (left, right, "、".join("`%s`" % s for s in shared)))
        return

    print("基准: %s（%s）" % (base, git("log", "-1", "--format=%h %s", base)
                              .stdout.strip()))
    for r in rows:
        if not r["ahead"]:
            print("\n[已合入] %s — 落后基准 %d 个提交，最后更新 %s"
                  % (r["branch"], r["behind"], r["updated"]))
            continue
        print("\n[待合并] %s — %d 个提交，落后基准 %d，最后更新 %s"
              % (r["branch"], len(r["ahead"]), r["behind"], r["updated"]))
        for sha, subject in r["ahead"]:
            mark = "  ! 与基准同名提交（重复副本）" if sha in r["stale"] else ""
            print("  %s %s%s" % (sha[:8], subject, mark))
        code = [f for f in r["files"] if not f.startswith(RECORD_DIR)]
        print("  代码文件: %s" % ("、".join(code) if code else "（无）"))
        if r["boundary"]:
            print("  ! 越界: 修改了他人记录 %s" % "、".join(r["boundary"]))
        if dry:
            print("  试合并: %s" % ("、".join(r["conflicts"]) if r["conflicts"]
                                   else "无冲突"))
            advice = merge_advice(r)
            if advice:
                print("  建议: %s" % advice)
    if overlaps:
        print("\n[跨分支重叠]")
        for left, right, shared in overlaps:
            print("  %s × %s → %s" % (left, right, "、".join(shared)))
    else:
        print("\n[跨分支重叠] 无")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base", default="origin/main",
                        help="baseline to compare against (default: origin/main)")
    parser.add_argument("--fetch", action="store_true",
                        help="run `git fetch --all --prune` first")
    parser.add_argument("--dry-merge", action="store_true",
                        help="simulate each pending merge in a temporary worktree")
    parser.add_argument("--markdown", action="store_true",
                        help="print markdown tables instead of prose")
    parser.add_argument("--strict", action="store_true",
                        help="exit 1 when a boundary violation or conflict is found")
    args = parser.parse_args()

    root = repo_root()
    if args.fetch:
        git("fetch", "--all", "--prune", cwd=root)

    rows, pending, overlaps = audit(args.base, args.dry_merge)
    print_report(rows, pending, overlaps, args.markdown, args.base, args.dry_merge)

    violations = [r for r in rows if r["boundary"] or r["conflicts"]]
    if args.strict and violations:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
