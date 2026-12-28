import json

from .core import REGISTRY, ToolError, run_process, s_array, s_bool, s_int, s_string

REPO = "Comett1225/AbsentMotion"
FORK = "krutkrutaya/AbsentMotion"


def gh(argv, timeout: int = 120, json_output: bool = False):
    result = run_process(["gh"] + argv, cwd=".", timeout=timeout)
    if result["returncode"] != 0:
        raise ToolError(f"gh failed: {(result.stderr or result.stdout).strip()[:400]}")
    if json_output:
        text = (result.get("stdout") or "").strip()
        return json.loads(text) if text else None
    return result


def jout(result):
    text = (result.get("stdout") or "").strip()
    return json.loads(text) if text else None


@REGISTRY.register("github.issue_list", "github", "List repository issues (state/labels filter).",
                   properties={"repo": s_string("owner/name", default=REPO), "state": s_string("open | closed | all", enum=["open", "closed", "all"], default="open"),
                               "limit": s_int("Max issues", minimum=1, maximum=100, default=30), "label": s_string("Filter by label")},
                   read_only=True, tags=["github"])
def github_issue_list(root, args):
    repo = args.get("repo") or REPO
    argv = ["issue", "list", "--repo", repo, "--state", args.get("state", "open"), "--limit", str(args.get("limit", 30)),
            "--json", "number,title,labels,state"]
    if args.get("label"):
        argv += ["--label", args["label"]]
    raw = gh(argv, json_output=True)
    return {"count": len(raw or []), "issues": [{"number": i["number"], "title": i["title"], "state": i["state"],
                                                 "labels": [l["name"] for l in i.get("labels", [])]} for i in (raw or [])]}


@REGISTRY.register("github.issue_view", "github", "Read one issue with its body and comments count.",
                   properties={"repo": s_string("Value", default=REPO), "number": s_int("Issue number", minimum=1)},
                   required=["number"], read_only=True, tags=["github"])
def github_issue_view(root, args):
    repo = args.get("repo") or REPO
    raw = gh(["issue", "view", str(args["number"]), "--repo", repo, "--json", "title,body,state,comments,labels"], json_output=True)
    return {"number": args["number"], "title": raw.get("title"), "state": raw.get("state"),
            "body": (raw.get("body") or "")[:6000], "comments": len(raw.get("comments") or []),
            "labels": [l["name"] for l in raw.get("labels", [])]}


@REGISTRY.register("github.issue_create", "github", "Create an issue in a repository.",
                   properties={"repo": s_string("Value", default=REPO), "title": s_string("Issue title"), "body": s_string("Issue body"),
                               "labels": s_array("Labels")},
                   required=["title", "body"], idempotent=False, tags=["github"])
def github_issue_create(root, args):
    repo = args.get("repo") or REPO
    argv = ["issue", "create", "--repo", repo, "--title", args["title"], "--body", args["body"]]
    for label in args.get("labels") or []:
        argv += ["--label", label]
    raw = gh(argv)
    return {"created": (raw.get("stdout") or "").strip()}


@REGISTRY.register("github.issue_comment", "github", "Add a comment to an issue or PR.",
                   properties={"repo": s_string("Value", default=REPO), "number": s_int("Issue/PR number", minimum=1), "text": s_string("Comment text")},
                   required=["number", "text"], idempotent=False, tags=["github"])
def github_issue_comment(root, args):
    repo = args.get("repo") or REPO
    gh(["issue", "comment", str(args["number"]), "--repo", repo, "--body", args["text"]])
    return {"commented": args["number"]}


@REGISTRY.register("github.issue_close", "github", "Close or reopen an issue.",
                   properties={"repo": s_string("Value", default=REPO), "number": s_int("Count", minimum=1),
                               "reopen": s_bool("Reopen instead of close", default=False)},
                   required=["number"], idempotent=False, tags=["github"])
def github_issue_close(root, args):
    repo = args.get("repo") or REPO
    gh(["issue", "reopen" if args.get("reopen") else "close", str(args["number"]), "--repo", repo])
    return {"number": args["number"], "state": "open" if args.get("reopen") else "closed"}


@REGISTRY.register("github.pr_list", "github", "List pull requests of a repository.",
                   properties={"repo": s_string("Value", default=REPO), "state": s_string("open | closed | merged | all", enum=["open", "closed", "merged", "all"], default="open"),
                               "author": s_string("Filter by author login"), "limit": s_int("Count", minimum=1, maximum=50, default=20)},
                   read_only=True, tags=["github"])
def github_pr_list(root, args):
    repo = args.get("repo") or REPO
    argv = ["pr", "list", "--repo", repo, "--state", args.get("state", "open"), "--limit", str(args.get("limit", 20)),
            "--json", "number,title,headRefName,state"]
    if args.get("author"):
        argv += ["--author", args["author"]]
    raw = gh(argv, json_output=True)
    return {"count": len(raw or []), "prs": raw or []}


@REGISTRY.register("github.pr_view", "github", "Read a PR: title, body, files, CI status summary.",
                   properties={"repo": s_string("Value", default=REPO), "number": s_int("Count", minimum=1)},
                   required=["number"], read_only=True, tags=["github"])
def github_pr_view(root, args):
    repo = args.get("repo") or REPO
    raw = gh(["pr", "view", str(args["number"]), "--repo", repo, "--json", "title,body,state,files,statusCheckRollup,mergeable"], json_output=True)
    checks = [{"name": c.get("name"), "status": c.get("status"), "conclusion": c.get("conclusion")} for c in raw.get("statusCheckRollup") or []]
    return {"number": args["number"], "title": raw.get("title"), "state": raw.get("state"),
            "mergeable": raw.get("mergeable"), "files": [f["path"] for f in raw.get("files", [])][:50], "checks": checks}


@REGISTRY.register("github.pr_comment", "github", "Comment on a pull request.",
                   properties={"repo": s_string("Value", default=REPO), "number": s_int("Count", minimum=1), "text": s_string("Comment text")},
                   required=["number", "text"], idempotent=False, tags=["github"])
def github_pr_comment(root, args):
    repo = args.get("repo") or REPO
    gh(["pr", "comment", str(args["number"]), "--repo", repo, "--body", args["text"]])
    return {"commented": args["number"]}


@REGISTRY.register("github.release_list", "github", "List releases of a repository with assets.",
                   properties={"repo": s_string("Value", default=FORK), "limit": s_int("Count", minimum=1, maximum=20, default=5)},
                   read_only=True, tags=["github"])
def github_release_list(root, args):
    repo = args.get("repo") or FORK
    raw = gh(["release", "list", "--repo", repo, "--limit", str(args.get("limit", 5)), "--json", "tagName,name,assets,isLatest"], json_output=True)
    return {"releases": [{"tag": r.get("tagName"), "name": r.get("name"), "latest": r.get("isLatest"),
                          "assets": [a["name"] for a in r.get("assets", [])]} for r in (raw or [])]}


@REGISTRY.register("github.release_download", "github", "Download a release asset into the workspace.",
                   properties={"repo": s_string("Value", default=FORK), "tag": s_string("Release tag"), "asset": s_string("Asset name or pattern"),
                               "out_dir": s_string("Value", default="build/mcp/work/releases")},
                   required=["tag", "asset"], idempotent=False, tags=["github"])
def github_release_download(root, args):
    repo = args.get("repo") or FORK
    out_dir = root / (args.get("out_dir") or "build/mcp/work/releases")
    out_dir.mkdir(parents=True, exist_ok=True)
    gh(["release", "download", args["tag"], "--repo", repo, "--pattern", args["asset"], "--dir", str(out_dir), "--clobber"])
    files = [p.name for p in out_dir.rglob("*") if p.is_file()]
    return {"downloaded": files, "dir": str(out_dir)}


@REGISTRY.register("github.repo_view", "github", "Repository snapshot: stars, open issues, default branch, description.",
                   properties={"repo": s_string("Value", default=REPO)}, read_only=True, tags=["github"])
def github_repo_view(root, args):
    repo = args.get("repo") or REPO
    raw = gh(["repo", "view", repo, "--json", "name,description,stargazerCount,openIssues,defaultBranchRef,pushedAt"], json_output=True)
    d = raw or {}
    return {"name": d.get("name"), "description": d.get("description"), "stars": d.get("stargazerCount"),
            "open_issues": d.get("openIssues"), "default_branch": (d.get("defaultBranchRef") or {}).get("name"),
            "pushed_at": d.get("pushedAt")}


@REGISTRY.register("github.auth_status", "github", "Who am I authenticated as, and with which scopes.",
                   read_only=True, tags=["github"])
def github_auth_status(root, args):
    raw = gh(["auth", "status", "--json", "user,scopes"], json_output=True) or {}
    user = raw.get("user") or {}
    return {"login": user.get("login"), "scopes": raw.get("scopes")}
