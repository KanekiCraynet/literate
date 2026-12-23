#!/usr/bin/env python3
"""Print repeatable architecture metrics for the incremental rewrite.

The goal is trend visibility, not a vanity score. `--check` guards
the boundary established by phase 1 (data code must not depend on
UI), the comic source registry floor, and the singleton budget
below.
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/com/literate/novel"
TEST = ROOT / "app/src/test"

# Singleton budget (ratchet, 23 Dec 2026): 54 top-level `object`
# declarations (the count below covers plain, `internal`,
# `public`, and `private object`, so no variant bypasses it;
# ten stateless utils became plain classes owned by their
# callers in the ComicRepository/MainActivity split).
# Remaining categories, honestly: provider APIs
# (BacaKomikApi, KiryuuApi, RueNovelApi, ...; stateless HTTP
# facades), the legacy repositories/storage the ViewModels still
# reach through default seams (ComicRepository, NovelRepository,
# GuestStorage, SupabaseSync, DownloadManager), and infra/util
# singletons (ResilientHttp, LiterateCache, AgeGate, AppLog,
# ...). New code must be a plain class owned by its caller (see
# ComicDownloadStore, GuestShelfProgressStore,
# ReaderSettingsController). The check is exact, not a ceiling:
# converting a remaining object must lower this budget in the
# same PR, so a freed slot cannot be reused later.
SINGLETON_BUDGET = 54



def read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="ignore")


def code_only(text: str) -> str:
    """Blank comments and literals so mentions do not count as dependencies."""
    out: list[str] = []
    i = 0
    while i < len(text):
        if text.startswith("//", i):
            end = text.find("\n", i)
            end = len(text) if end == -1 else end
            out.append(" " * (end - i))
            i = end
        elif text.startswith("/*", i):
            depth = 1
            end = i + 2
            while end < len(text) and depth:
                if text.startswith("/*", end):
                    depth += 1
                    end += 2
                elif text.startswith("*/", end):
                    depth -= 1
                    end += 2
                else:
                    end += 1
            out.append("".join("\n" if ch == "\n" else " " for ch in text[i:end]))
            i = end
        elif text.startswith('"""', i):
            end = text.find('"""', i + 3)
            end = len(text) if end == -1 else end + 3
            out.append("".join("\n" if ch == "\n" else " " for ch in text[i:end]))
            i = end
        elif text[i] in {'"', "'"}:
            quote = text[i]
            end = i + 1
            while end < len(text):
                if text[end] == "\\":
                    end += 2
                elif text[end] == quote or text[end] == "\n":
                    end += 1 if text[end] == quote else 0
                    break
                else:
                    end += 1
            out.append(" " * (end - i))
            i = end
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--json", action="store_true", help="emit JSON")
    parser.add_argument(
        "--check",
        action="store_true",
        help="fail when an enforced architecture boundary regresses",
    )
    args = parser.parse_args()

    files = sorted(MAIN.rglob("*.kt"))
    texts = {path: read(path) for path in files}
    code = {path: code_only(text) for path, text in texts.items()}
    line_counts = {
        str(path.relative_to(ROOT)): text.count("\n") + 1
        for path, text in texts.items()
    }
    data_files = [
        path for path in files if path.relative_to(MAIN).parts[0] == "data"
    ]
    ui_files = [
        path
        for path in files
        if path.relative_to(MAIN).parts[:2]
        in {("ui", "screens"), ("ui", "dialogs"), ("ui", "components")}
    ]

    registry = MAIN / "data" / "source" / "ComicSourceRegistry.kt"
    comic_sources = (
        len(re.findall(r"idPrefix\s*=", code_only(registry.read_text())))
        if registry.exists() else 0
    )
    metrics = {
        "kotlin_files": len(files),
        "kotlin_lines": sum(line_counts.values()),
        "singleton_objects": sum(
            len(re.findall(r"(?m)^(?:public |internal |private )?object ", text)) for text in code.values()
        ),
        "provider_api_files": len(list((MAIN / "data").glob("*Api.kt"))),
        "comic_sources_registered": comic_sources,
        "data_to_ui_refs": sum(
            len(re.findall(r"com\.literate\.novel\.ui\.", code[path]))
            for path in data_files
        ),
        "data_to_ui_network_refs": sum(
            code[path].count("ui.components.ImageCache")
            + len(re.findall(r"import\s+com\.literate\.novel\.ui\.components\.\*", code[path]))
            + len(re.findall(r"\bImageCache\.", code[path]))
            for path in data_files
        ),
        "ui_direct_singleton_refs": sum(
            len(
                re.findall(
                    r"(ComicRepository|NovelRepository|GuestStorage|SupabaseSync)\.",
                    code[path],
                )
            )
            for path in ui_files
        ),
        "test_files": len(list(TEST.rglob("*.kt"))),
        "largest_files": [
            {"path": path, "lines": lines}
            for path, lines in sorted(
                line_counts.items(), key=lambda item: item[1], reverse=True
            )[:10]
        ],
    }

    if args.json:
        print(json.dumps(metrics, indent=2))
    else:
        for key, value in metrics.items():
            if key == "largest_files":
                print("largest_files:")
                for item in value:
                    print(f"  {item['lines']:>5}  {item['path']}")
            else:
                print(f"{key}: {value}")

    if args.check and metrics["data_to_ui_network_refs"] != 0:
        print("architecture check failed: data layer depends on UI network code")
        return 1
    if args.check and metrics["comic_sources_registered"] < 11:
        print("architecture check failed: comic source registry shrank")
        return 1
    if args.check and metrics["ui_direct_singleton_refs"] != 0:
        print(
            "architecture check failed: UI screens/dialogs/components "
            "read ComicRepository/NovelRepository/GuestStorage/"
            "SupabaseSync directly; go through a ViewModel seam"
        )
        return 1
    if args.check and metrics["singleton_objects"] != SINGLETON_BUDGET:
        print(
            "architecture check failed: singleton_objects "
            f"{metrics['singleton_objects']} != budget "
            f"{SINGLETON_BUDGET}; new collaborators must be plain "
            "classes, not objects, and converting an object must "
            "lower SINGLETON_BUDGET in the same PR"
        )
        return 1
    if args.check and metrics["data_to_ui_refs"] != 0:
        print("architecture check failed: data layer depends on UI")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
