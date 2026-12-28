"""Generate readable release notes from the exact Git commit range being released."""

import argparse
import re
import subprocess


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], text=True).rstrip("\n")


def notes(version: str, repository: str, target: str, previous: str = "", *,
          minecraft_targets: tuple[str, ...] = ("26.2",)) -> str:
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("Expected a numeric release version")
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repository):
        raise ValueError("Expected an owner/repository name")
    target = git("rev-parse", "--verify", f"{target}^{{commit}}")
    if previous:
        base = git("rev-parse", "--verify", f"{previous}^{{commit}}")
        subprocess.run(["git", "merge-base", "--is-ancestor", base, target], check=True)
        revision_range = f"{base}..{target}"
    else:
        revision_range = target

    log = git("log", "--no-merges", "--reverse", "--format=%H%x09%s", revision_range, "--")
    url = f"https://github.com/{repository}"
    if len(minecraft_targets) > 2:
        minecraft_versions = ", ".join(minecraft_targets[:-1]) + ", and " + minecraft_targets[-1]
    else:
        minecraft_versions = " and ".join(minecraft_targets)
    lines = [f"# What's new in {version}", "", f"Minecraft {minecraft_versions} · Fabric · Java 25", ""]
    for entry in log.splitlines():
        commit, subject = entry.split("\t", 1)
        subject = subject or "Untitled commit"
        subject = re.sub(r"([\\`*_{}\[\]<>])", r"\\\1", subject).replace("@", "&#64;")
        lines.append(f"- {subject} ([{commit[:7]}]({url}/commit/{commit}))")
    if not log:
        lines.append("- No new non-merge commits in this release.")
    lines += ["", f"**Built from:** [{target[:7]}]({url}/commit/{target})"]
    if previous:
        lines += ["", f"[Full changelog]({url}/compare/{previous}...v{version})"]
    else:
        lines += ["", "Initial release."]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("repository", metavar="OWNER/REPO")
    parser.add_argument("target")
    parser.add_argument("previous_tag", nargs="?", default="")
    parser.add_argument("--minecraft-target", action="append", dest="minecraft_targets")
    args = parser.parse_args()
    print(notes(args.version, args.repository, args.target, args.previous_tag,
                minecraft_targets=tuple(args.minecraft_targets or ["26.2"])), end="")
