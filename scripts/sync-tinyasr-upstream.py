#!/usr/bin/env python3
"""Sync branch with latest stable upstream tag of Xime for the TinyASR fork.

- Picks newest vX.Y.Z tag from UPSTREAM_REPO (ignores alpha/beta/nightly).
- On merge conflict: aborts merge, writes build/merge-conflict-summary.md, outputs conflict=true.
- On clean merge: updates tinyasr-upstream.json and commits metadata if changed.
- Use --check for a read-only API check (no git changes).
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import urllib.request

STABLE_TAG_RE = re.compile(r"^v(\d+)\.(\d+)\.(\d+)$")
GIT_AUTHOR = ["-c", "user.name=github-actions[bot]", "-c", "user.email=github-actions[bot]@users.noreply.github.com", "-c", "commit.gpgsign=false"]


def git(args: list[str], check: bool = True, capture: bool = False) -> subprocess.CompletedProcess:
    return subprocess.run(["git", *args], check=check, capture_output=capture, text=True)


def fetch_tags(repo: str, token: str) -> list[dict]:
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "Xime-TinyASR-Sync"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    url = f"https://api.github.com/repos/{repo}/tags?per_page=100"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=40) as resp:
        data = json.load(resp)
    return data if isinstance(data, list) else []


def write_outputs(values: dict[str, str], summary: dict) -> None:
    for k, v in values.items():
        print(f"{k}={v}")
    out_path = os.environ.get("GITHUB_OUTPUT")
    if out_path:
        with open(out_path, "a", encoding="utf-8") as f:
            for k, v in values.items():
                f.write(f"{k}={v}\n")
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as f:
            f.write("### TinyASR 上游同步\n\n```json\n" + json.dumps(summary, ensure_ascii=False, indent=2) + "\n```\n")


def main() -> int:
    root = Path(__file__).resolve().parent.parent
    meta_path = root / "tinyasr-upstream.json"
    meta = json.loads(meta_path.read_text(encoding="utf-8"))

    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="read-only check, do not touch git")
    parser.add_argument("--tag", default=os.environ.get("INPUT_TAG", "").strip())
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--revision", type=int, default=0)
    args = parser.parse_args()

    token = os.environ.get("GITHUB_TOKEN", "")
    tags = fetch_tags(meta["upstream_repo"], token)
    stable = [t["name"] for t in tags if STABLE_TAG_RE.match(t.get("name", "")) and t.get("commit", {}).get("sha")]
    stable.sort(key=lambda name: tuple(int(x) for x in STABLE_TAG_RE.match(name).groups()), reverse=True)
    if not stable and not args.tag:
        raise SystemExit(f"no stable vX.Y.Z tags found in {meta['upstream_repo']}")

    latest_tag = args.tag or stable[0]
    cur_tag = meta.get("upstream_tag", "")
    force = args.force or os.environ.get("FORCE", "").lower() == "true"
    rev = args.revision or int(os.environ.get("REVISION", "0") or 0)
    would_sync = (latest_tag != cur_tag) or force

    if args.check:
        print(json.dumps({
            "upstream_repo": meta["upstream_repo"],
            "latest_stable_tag": latest_tag,
            "recent_stable_tags": stable[:5],
            "current_tag": cur_tag,
            "would_sync": would_sync,
        }, ensure_ascii=False, indent=2))
        return 0

    release_base = latest_tag[1:] if latest_tag.startswith("v") else latest_tag
    release_tag = f"v{release_base}-tinyasr"
    version_name = f"{release_base}-tinyasr"

    if not would_sync:
        summary = {"action": "noop", "upstream_tag": latest_tag, "current_tag": cur_tag}
        write_outputs({"changed": "false", "conflict": "false", "upstream_tag": latest_tag}, summary)
        return 0

    remote_url = f"https://github.com/{meta['upstream_repo']}.git"
    env = dict(os.environ, GIT_TERMINAL_PROMPT="0")
    subprocess.run(["git", "fetch", "--no-tags", remote_url, f"refs/tags/{latest_tag}"], check=True, env=env)
    upstream_commit = git(["rev-parse", "FETCH_HEAD"], capture=True).stdout.strip()

    merge = subprocess.run(["git", *GIT_AUTHOR, "merge", "--no-ff", "FETCH_HEAD", "-m", f"Merge upstream {latest_tag}"])
    if merge.returncode != 0:
        conflict_files = git(["diff", "--name-only", "--diff-filter=U"], capture=True).stdout.split()
        git(["merge", "--abort"], check=False)
        out_dir = root / "build"
        out_dir.mkdir(parents=True, exist_ok=True)
        summary_file = out_dir / "merge-conflict-summary.md"
        file_lines = "\n".join(f"- `{f}`" for f in conflict_files) or "- （未列出冲突文件，请查看 Action 日志）"
        summary_file.write_text(
            f"## TinyASR 自动合并上游失败\n\n"
            f"- 目标上游 tag：`{latest_tag}`（commit `{upstream_commit}`）\n"
            f"- 分支当前上游基线：`{cur_tag}`\n"
            f"- 本地合并已执行 `git merge --abort` 回滚，**现有稳定分支和 Release 未受影响**。\n\n"
            f"### 冲突文件\n{file_lines}\n\n"
            f"### 处理建议\n"
            f"在本仓库分支上手动 `git fetch https://github.com/{meta['upstream_repo']}.git tag {latest_tag}` 后合并解冲突，"
            f"或在会话里让 AI 助手处理合并并重新触发工作流。\n",
            encoding="utf-8",
        )
        summary = {"action": "conflict", "upstream_tag": latest_tag, "conflict_files": conflict_files}
        write_outputs({"changed": "false", "conflict": "true", "upstream_tag": latest_tag}, summary)
        return 0

    meta["upstream_tag"] = latest_tag
    meta["upstream_commit"] = upstream_commit
    meta_path.write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    git(["add", "tinyasr-upstream.json"])
    staged = git(["diff", "--cached", "--quiet"], check=False).returncode != 0
    if staged:
        git([*GIT_AUTHOR, "commit", "-m", f"chore(tinyasr): track upstream {latest_tag}"])

    gradle_text = (root / "app/build.gradle.kts").read_text(encoding="utf-8")
    m = re.search(r"versionCode\s*=\s*(\d+)", gradle_text)
    if not m:
        raise SystemExit("cannot read upstream versionCode from app/build.gradle.kts")
    version_code = int(m.group(1)) + int(meta["version_code_offset"]) + rev
    floor = int(meta.get("min_version_code_floor", 0))
    if version_code <= floor:
        raise SystemExit(f"computed versionCode {version_code} <= floor {floor}")
    target_sha = git(["rev-parse", "HEAD"], capture=True).stdout.strip()

    summary = {
        "action": "merge", "upstream_tag": latest_tag, "upstream_commit": upstream_commit,
        "release_tag": release_tag, "version_name": version_name, "version_code": version_code, "target_sha": target_sha,
    }
    write_outputs({
        "changed": "true",
        "conflict": "false",
        "upstream_tag": latest_tag,
        "release_tag": release_tag,
        "version_name": version_name,
        "version_code": str(version_code),
        "target_sha": target_sha,
    }, summary)
    return 0


if __name__ == "__main__":
    sys.exit(main())
