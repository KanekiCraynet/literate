#!/usr/bin/env python3
"""Print repeatable architecture metrics for the incremental rewrite.

The goal is trend visibility, not a vanity score. `--check` currently guards
only the boundary established by phase 1: data code must not depend on UI.
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/com/literate/novel"
TEST = ROOT / "app/src/test"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="ignore")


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

    metrics = {
        "kotlin_files": len(files),
        "kotlin_lines": sum(line_counts.values()),
        "singleton_objects": sum(
            len(re.findall(r"(?m)^object ", text)) for text in texts.values()
        ),
        "provider_api_files": len(list((MAIN / "data").glob("*Api.kt"))),
        "data_to_ui_refs": sum(
            len(re.findall(r"com\.literate\.novel\.ui\.", texts[path]))
            for path in data_files
        ),
        "data_to_ui_network_refs": sum(
            texts[path].count("ui.components.ImageCache") for path in data_files
        ),
        "ui_direct_singleton_refs": sum(
            len(
                re.findall(
                    r"(ComicRepository|NovelRepository|GuestStorage|SupabaseSync)\.",
                    texts[path],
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
    # Four theme calls remain in NovelRepository; phase 2 removes them.
    if args.check and metrics["data_to_ui_refs"] > 4:
        print("architecture check failed: data-to-UI references regressed")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
