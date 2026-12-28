import re
from pathlib import Path

from .core import (REGISTRY, ToolError, git, rel, resolve, s_array, s_bool, s_int, s_string, s_object)


def _out(result, decode=True):
    if result["returncode"] != 0:
        raise ToolError(f"git failed ({result['returncode']}): {result['stderr'].strip() or result['stdout'].strip()}")
    return result["stdout"]


def _lines(text):
    return [line for line in text.splitlines() if line.strip()]


def _commit(root, sha):
    fmt = "%H%n%h%n%an%n%ae%n%at%n%cn%n%ce%n%ct%n%s%n%b%n%x1e%P"
    raw = _out(git(root, "show", "-s", f"--format={fmt}", sha))
    body_part, _, parents = raw.rpartition("\x1e")
    lines = body_part.split("\n")
    while lines and not lines[-1].strip():
        lines.pop()
    return {
        "hash": lines[0], "short": lines[1], "author_name": lines[2], "author_email": lines[3],
        "author_time": int(lines[4]), "committer_name": lines[5], "committer_email": lines[6],
        "committer_time": int(lines[7]), "subject": lines[8],
        "body": "\n".join(lines[9:]).strip(),
        "parents": parents.split(),
    }


def _stat(root, rev, path):
    cmd = ["show", "--numstat", "--format=", rev]
    if path:
        cmd += ["--", path]
    raw = _out(git(root, *cmd))
    files = []
    for line in _lines(raw):
        bits = line.split("\t")
        if len(bits) >= 3:
            files.append({"added": bits[0], "deleted": bits[1], "path": bits[2]})
    return files


@REGISTRY.register("repo.read_at_ref", "repo", "Read a file at any git revision (branch, tag, hash or HEAD~N).",
                   properties={"path": s_string("Repo-relative file path"), "ref": s_string("Git revision", default="HEAD"),
                               "start": s_int("First line to return, 1-based", minimum=1),
                               "count": s_int("Max lines", minimum=1, maximum=5000, default=400)},
                   required=["path"], read_only=True, tags=["repo", "git"])
def repo_read_at_ref(root, args):
    path = rel(root, resolve(root, args["path"]))
    ref = args.get("ref") or "HEAD"
    text = _out(git(root, "show", f"{ref}:{path}"))
    lines = text.splitlines()
    start = args.get("start") or 1
    count = args.get("count") or 400
    window = lines[start - 1:start - 1 + count]
    numbered = [{"line": start + i, "text": value} for i, value in enumerate(window)]
    return {"ref": ref, "path": path, "total_lines": len(lines), "start": start,
            "count": len(window), "lines": numbered, "sha256": None}


@REGISTRY.register("repo.exists_at_ref", "repo", "Check whether a path exists in a given git revision.",
                   properties={"path": s_string("Repo-relative path"), "ref": s_string("Git revision", default="HEAD")},
                   required=["path"], read_only=True, tags=["repo", "git"])
def repo_exists_at_ref(root, args):
    path = rel(root, resolve(root, args["path"]))
    ref = args.get("ref") or "HEAD"
    result = git(root, "cat-file", "-e", f"{ref}:{path}")
    return {"ref": ref, "path": path, "exists": result["returncode"] == 0}


@REGISTRY.register("repo.git_log", "repo", "List commits with author, date, subject and changed files.",
                   properties={"ref": s_string("Branch or range", default="HEAD"), "count": s_int("Max commits", minimum=1, maximum=500, default=30),
                               "path": s_string("Only commits touching this path"), "grep": s_string("Regex on the subject"),
                               "oneline": s_bool("Return compact lines", default=False)},
                   read_only=True, tags=["repo", "git"])
def repo_git_log(root, args):
    cmd = ["log", f"-{args.get('count', 30)}", "--date=iso"]
    if args.get("oneline"):
        cmd += ["--oneline"]
    else:
        cmd += ["--format=%H%x1f%h%x1f%an%x1f%ae%x1f%ad%x1f%s"]
    if args.get("grep"):
        cmd += ["--grep", args["grep"]]
    if args.get("path"):
        cmd += ["--", rel(root, resolve(root, args["path"], must_exist=True))]
    else:
        cmd += ["--"]
    raw = _out(git(root, *cmd))
    if args.get("oneline"):
        return {"commits": [{"short": line.split(" ", 1)[0], "subject": line.split(" ", 1)[1] if " " in line else ""}
                            for line in raw.splitlines() if line.strip()]}
    commits = []
    for line in raw.splitlines():
        if "\x1f" not in line:
            continue
        h, short, an, ae, ad, subject = line.split("\x1f")
        commits.append({"hash": h, "short": short, "author": an, "email": ae, "date": ad, "subject": subject})
    return {"count": len(commits), "commits": commits}


@REGISTRY.register("repo.git_show", "repo", "Show one commit: metadata, changed files and numstat.",
                   properties={"sha": s_string("Commit hash"), "stat": s_bool("Include numstat", default=True)},
                   required=["sha"], read_only=True, tags=["repo", "git"])
def repo_git_show(root, args):
    sha = args["sha"]
    info = _commit(root, sha)
    files = _stat(root, sha, "") if args.get("stat", True) else []
    return {"commit": info, "files": files}


@REGISTRY.register("repo.git_diff", "repo", "Unified diff between revisions or of the working tree.",
                   properties={"base": s_string("Base revision", default="HEAD"), "target": s_string("Target revision or empty for worktree"),
                               "path": s_string("Restrict to a path"), "stat_only": s_bool("Only summary stats", default=False),
                               "context": s_int("Context lines", minimum=0, maximum=20, default=3)},
                   read_only=True, tags=["repo", "git"])
def repo_git_diff(root, args):
    cmd = ["diff", f"--unified={args.get('context', 3)}"]
    if args.get("stat_only"):
        cmd.append("--stat")
    base = args.get("base") or "HEAD"
    target = args.get("target")
    cmd.append(base)
    if target:
        cmd.append(target)
    if args.get("path"):
        cmd += ["--", rel(root, resolve(root, args["path"]))]
    raw = _out(git(root, *cmd))
    return {"diff": raw, "changed": bool(raw.strip()), "bytes": len(raw.encode("utf-8"))}


@REGISTRY.register("repo.git_grep", "repo", "Search tracked content with git grep, optionally at a revision.",
                   properties={"pattern": s_string("Regex pattern"), "ref": s_string("Revision, empty for worktree"),
                               "glob": s_string("Path glob filter"), "ignore_case": s_bool("Case-insensitive", default=False),
                               "max": s_int("Max matches", minimum=1, maximum=2000, default=200)},
                   required=["pattern"], read_only=True, tags=["repo", "git"])
def repo_git_grep(root, args):
    cmd = ["grep", "-n", "-I", "-E"]
    if args.get("ignore_case"):
        cmd.append("-i")
    cmd.append(args["pattern"])
    if args.get("glob"):
        cmd += ["--", args["glob"]]
    if args.get("ref"):
        cmd.append(args["ref"])
    raw = git(root, *cmd)
    if raw["returncode"] not in (0, 1):
        raise ToolError(f"git grep failed: {raw['stderr'].strip()}")
    matches = []
    for line in raw["stdout"].splitlines():
        if ":" not in line:
            continue
        path, rest = line.split(":", 1)
        num, _, text = rest.partition(":")
        matches.append({"path": path, "line": num, "text": text.strip()})
        if len(matches) >= args.get("max", 200):
            break
    return {"count": len(matches), "matches": matches}


@REGISTRY.register("repo.merge_base", "repo", "Best common ancestor of two revisions.",
                   properties={"a": s_string("First revision", default="HEAD"), "b": s_string("Second revision", default="origin/main")},
                   required=["a", "b"], read_only=True, tags=["repo", "git"])
def repo_merge_base(root, args):
    raw = _out(git(root, "merge-base", args["a"], args["b"])).strip()
    behind = _out(git(root, "rev-list", "--count", f"{raw}..{args['a']}"))
    ahead = _out(git(root, "rev-list", "--count", f"{raw}..{args['b']}"))
    return {"merge_base": raw.strip(), "ahead": int(ahead.strip() or 0), "behind": int(behind.strip() or 0)}


@REGISTRY.register("repo.branch_list", "repo", "List local and remote branches with their tips.",
                   properties={"pattern": s_string("Name filter substring"), "all": s_bool("Include remote branches", default=True)},
                   read_only=True, tags=["repo", "git"])
def repo_branch_list(root, args):
    cmd = ["branch", "--format=%(refname:short)\t%(objectname:short)\t%(upstream:short)\t%(upstream:track)"]
    if args.get("all", True):
        cmd.append("-a")
    raw = _out(git(root, *cmd))
    branches = []
    for line in raw.splitlines():
        bits = line.split("\t")
        if len(bits) < 2:
            continue
        branches.append({"name": bits[0].strip().lstrip("* ").replace("(detached)", "DETACHED"),
                         "tip": bits[1], "upstream": bits[2] if len(bits) > 2 else "",
                         "track": bits[3] if len(bits) > 3 else ""})
    if args.get("pattern"):
        branches = [b for b in branches if args["pattern"] in b["name"]]
    return {"count": len(branches), "branches": branches}


@REGISTRY.register("repo.branch_create", "repo", "Create a branch from a start point without switching.",
                   properties={"name": s_string("New branch name"), "start": s_string("Start point", default="HEAD"),
                               "switch": s_bool("Also switch to it", default=False)},
                   required=["name"], idempotent=False, tags=["repo", "git"])
def repo_branch_create(root, args):
    _out(git(root, "branch", args["name"], args.get("start") or "HEAD"))
    if args.get("switch"):
        _out(git(root, "switch", args["name"]))
    return {"created": args["name"], "switched": bool(args.get("switch"))}


@REGISTRY.register("repo.branch_delete", "repo", "Delete a local branch; refuses unmerged branches unless forced.",
                   properties={"name": s_string("Branch name"), "force": s_bool("Force delete", default=False)},
                   required=["name"], idempotent=False, tags=["repo", "git"])
def repo_branch_delete(root, args):
    cmd = ["branch", "-D" if args.get("force") else "-d", args["name"]]
    _out(git(root, *cmd))
    return {"deleted": args["name"]}


@REGISTRY.register("repo.worktrees", "repo", "List git worktrees linked to this repository.",
                   read_only=True, tags=["repo", "git"])
def repo_worktrees(root, args):
    raw = _out(git(root, "worktree", "list", "--porcelain"))
    items, current = [], None
    for line in raw.splitlines():
        if line.startswith("worktree "):
            if current:
                items.append(current)
            current = {"path": line[9:]}
        elif current:
            if line.startswith("HEAD "):
                current["head"] = line[5:]
            elif line.startswith("branch "):
                current["branch"] = line[7:]
            elif line.startswith("detached"):
                current["branch"] = None
            elif line.startswith("prunable"):
                current["prunable"] = True
    if current:
        items.append(current)
    return {"count": len(items), "worktrees": items}


@REGISTRY.register("repo.blame", "repo", "Per-line authorship of a file.",
                   properties={"path": s_string("Repo-relative path"), "start": s_int("First line", minimum=1), "count": s_int("Max lines", minimum=1, maximum=2000, default=200)},
                   required=["path"], read_only=True, tags=["repo", "git"])
def repo_blame(root, args):
    path = rel(root, resolve(root, args["path"], must_exist=True))
    cmd = ["blame", "--porcelain", "-L", f"{args.get('start', 1)},+{args.get('count', 200)}", "--", path]
    raw = _out(git(root, *cmd))
    lines, commit = [], None
    for line in raw.splitlines():
        if line.startswith("\t"):
            lines.append({"sha": commit, "text": line[1:]})
        elif line and line[0].isdigit() or line.startswith("^"):
            fields = line.split()
            if fields:
                commit = fields[0]
    return {"path": path, "count": len(lines), "lines": lines}


@REGISTRY.register("repo.tag_list", "repo", "List tags sorted by version desc with their targets.",
                   read_only=True, tags=["repo", "git", "release"])
def repo_tag_list(root, args):
    raw = _out(git(root, "tag", "--sort=-creatordate", "--format=%(refname:short)\t%(objectname:short)\t%(creatordate:iso)"))
    tags = []
    for line in raw.splitlines():
        bits = line.split("\t")
        if len(bits) >= 2:
            tags.append({"tag": bits[0], "target": bits[1], "date": bits[2] if len(bits) > 2 else ""})
    return {"count": len(tags), "tags": tags}


@REGISTRY.register("repo.commit", "repo", "Stage paths (or all) and create a commit.",
                   properties={"message": s_string("Commit message"), "paths": s_array("Paths to stage; empty stages all"),
                               "add_all": s_bool("Stage all changes", default=True)},
                   required=["message"], idempotent=False, tags=["repo", "git"])
def repo_commit(root, args):
    if args.get("add_all", True) or not args.get("paths"):
        _out(git(root, "add", "-A"))
    else:
        for path in args["paths"]:
            _out(git(root, "add", rel(root, resolve(root, path, must_exist=True))))
    result = git(root, "commit", "-m", args["message"])
    if result["returncode"] != 0 and "nothing to commit" not in result["stdout"] + result["stderr"]:
        raise ToolError(f"git commit failed: {result['stderr'].strip()}")
    status = git(root, "rev-parse", "HEAD")
    return {"committed": "nothing to commit" in (result["stdout"] + result["stderr"]) and result["returncode"] != 0,
            "head": status["stdout"].strip()}


@REGISTRY.register("repo.push", "repo", "Push the current branch to a remote.",
                   properties={"remote": s_string("Remote name", default="origin"), "branch": s_string("Branch, default current"),
                               "force": s_bool("Force with lease", default=False)},
                   idempotent=False, tags=["repo", "git"])
def repo_push(root, args):
    branch = args.get("branch") or _out(git(root, "rev-parse", "--abbrev-ref", "HEAD")).strip()
    cmd = ["push", args.get("remote") or "origin", branch]
    if args.get("force"):
        cmd.insert(1, "--force-with-lease")
    raw = _out(git(root, *cmd, timeout=120))
    return {"pushed": branch, "output": raw.strip()[-800:]}


@REGISTRY.register("repo.git_stash", "repo", "Stash the working tree or list existing stashes.",
                   properties={"action": s_string("list | push | pop | apply", enum=["list", "push", "pop", "apply"]),
                               "message": s_string("Stash message for push")},
                   read_only=False, tags=["repo", "git"])
def repo_git_stash(root, args):
    action = args.get("action") or "list"
    if action == "list":
        raw = _out(git(root, "stash", "list", "--format=%gd\t%gs"))
        stashes = [{"ref": line.split("\t")[0], "title": line.split("\t", 1)[1] if "\t" in line else ""}
                   for line in raw.splitlines()]
        return {"action": "list", "stashes": stashes, "count": len(stashes)}
    if action == "push":
        cmd = ["stash", "push", "-m", args.get("message") or "mcp stash"]
        raw = _out(git(root, *cmd))
        return {"action": "push", "output": raw.strip()}
    _out(git(root, "stash", action))
    return {"action": action}


@REGISTRY.register("repo.file_history", "repo", "Commit list that touched one file, newest first.",
                   properties={"path": s_string("Repo-relative path"), "count": s_int("Max commits", minimum=1, maximum=200, default=20)},
                   required=["path"], read_only=True, tags=["repo", "git"])
def repo_file_history(root, args):
    path = rel(root, resolve(root, args["path"], must_exist=True))
    raw = _out(git(root, "log", f"-{args.get('count', 20)}", "--format=%h%x1f%at%x1f%an%x1f%s", "--follow", "--", path))
    commits = []
    for line in raw.splitlines():
        if "\x1f" in line:
            short, at, an, subject = line.split("\x1f")
            commits.append({"short": short, "time": int(at), "author": an, "subject": subject})
    return {"path": path, "count": len(commits), "commits": commits}


@REGISTRY.register("repo.cherry_pick", "repo", "Cherry-pick a commit onto the current branch without committing.",
                   properties={"sha": s_string("Commit to pick"), "commit": s_bool("Also commit", default=False)},
                   required=["sha"], idempotent=False, tags=["repo", "git"])
def repo_cherry_pick(root, args):
    cmd = ["cherry-pick", args["sha"]]
    if not args.get("commit", False):
        cmd.insert(1, "-n")
    result = git(root, *cmd)
    if result["returncode"] != 0:
        raise ToolError(f"cherry-pick failed: {result['stderr'].strip()[:400]}")
    return {"picked": args["sha"], "committed": bool(args.get("commit", False))}


@REGISTRY.register("repo.status_detail", "repo", "Porcelain working-tree status with staged/untracked split.",
                   read_only=True, tags=["repo", "git"])
def repo_status_detail(root, args):
    raw = _out(git(root, "status", "--porcelain=v1", "-b"))
    staged, unstaged, untracked = [], [], []
    for line in raw.splitlines()[0:] if False else raw.splitlines():
        if line.startswith("##"):
            head = line[2:].strip()
            continue
        if not line.strip():
            continue
        code, path = line[:2], line[3:].strip()
        item = {"code": code, "path": path}
        if code == "??":
            untracked.append(item)
        elif code.strip() and code[0] != " ":
            staged.append(item)
        else:
            unstaged.append(item)
    return {"head": head if raw.splitlines() and raw.splitlines()[0].startswith("##") else "",
            "staged": staged, "unstaged": unstaged, "untracked": untracked}


@REGISTRY.register("repo.count_pattern", "repo", "Count regex matches per file across a tree, like the audit counters.",
                   properties={"path": s_string("Base path", default="."), "pattern": s_string("Python regex"),
                               "glob": s_string("Filename glob", default="*.md"), "ignore_case": s_bool("Flag", default=False)},
                   required=["pattern"], read_only=True, tags=["repo", "text"])
def repo_count_pattern(root, args):
    import re as _re
    flags = _re.IGNORECASE if args.get("ignore_case") else 0
    rx = _re.compile(args["pattern"], flags)
    start = resolve(root, args.get("path") or ".", must_exist=True)
    results = []
    total = 0
    for f in sorted(start.rglob(args.get("glob") or "*.md")):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        try:
            text = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        n = len(rx.findall(text))
        if n:
            results.append({"path": rel(root, f), "count": n})
            total += n
    return {"total": total, "files": len(results), "matches": results[:200]}
