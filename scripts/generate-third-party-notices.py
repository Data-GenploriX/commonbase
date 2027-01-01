#!/usr/bin/env python3
"""Generate THIRD-PARTY-NOTICES.md for commonbase.

Inputs:
  * the built Spring Boot fat jar (actual nested BOOT-INF/lib jars determine
    component versions and the embedded LICENSE/NOTICE files);
  * the SCA licenses.csv (group,artifact,version,jar,pom_licenses,
    license_files,notice_files) for declarations that are inherited from parent
    POMs rather than present in a jar's own pom.xml;
  * web/package-lock.json for the production npm dependency tree.

Usage (from the repository root, after building the jar):
  python scripts/generate-third-party-notices.py \
      --jar commonbase-app/target/commonbase-app-<version>.jar \
      --licenses-csv /path/to/commonbase-v1-sca/licenses.csv \
      --package-lock web/package-lock.json \
      --output THIRD-PARTY-NOTICES.md

The script fails closed if the jar contains a library not covered by the
license inventory, or if an inventory row no longer matches a library.
"""

from __future__ import annotations

import argparse
import csv
import io
import json
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

LICENSE_FILE_RE = re.compile(r"(^|/)(LICENSE|LICENCE|COPYING|COPYRIGHT)(\.[A-Za-z0-9]+)?$", re.I)
NOTICE_FILE_RE = re.compile(r"(^|/)(NOTICE)(\.[A-Za-z0-9]+)?$", re.I)
# First-party jars built from this repository are not third-party components:
# they are covered by the project's own Apache-2.0 license and their version
# follows the release tag. Keep them out of the third-party table.
PROJECT_GROUP = "io.github.datagenplorix"

LICENSE_LINKS = {
    "apache": ("Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0"),
    "eclipse public": ("EPL-2.0", "https://www.eclipse.org/legal/epl-2.0/"),
    "epl": ("EPL-2.0", "https://www.eclipse.org/legal/epl-2.0/"),
    "edl": ("EDL-1.0", "https://www.eclipse.org/org/documents/edl-v10.php"),
    "eclipse distribution": ("EDL-1.0", "https://www.eclipse.org/org/documents/edl-v10.php"),
    "mit": ("MIT", "https://opensource.org/license/mit"),
    "bsd-3": ("BSD-3-Clause", "https://opensource.org/license/bsd-3-clause"),
    "bsd 3": ("BSD-3-Clause", "https://opensource.org/license/bsd-3-clause"),
    "bsd-2": ("BSD-2-Clause", "https://opensource.org/license/bsd-2-clause"),
    "bsd 2": ("BSD-2-Clause", "https://opensource.org/license/bsd-2-clause"),
    "cddl": ("CDDL", "https://opensource.org/license/cddl-1-0"),
    "isc": ("ISC", "https://opensource.org/license/isc-license-txt"),
    "0bsd": ("0BSD", "https://opensource.org/license/0bsd"),
    "cc0": ("CC0-1.0", "https://creativecommons.org/publicdomain/zero/1.0/"),
    "public domain": ("Public Domain", "https://creativecommons.org/publicdomain/zero/1.0/"),
}

UPSTREAM_SOURCE = {
    "ch.qos.logback:logback-classic": "https://github.com/qos-ch/logback",
    "ch.qos.logback:logback-core": "https://github.com/qos-ch/logback",
    "com.mysql:mysql-connector-j": "https://github.com/mysql/mysql-connector-j",
    "jakarta.annotation:jakarta.annotation-api": "https://github.com/jakartaee/common-annotations-api",
    "jakarta.transaction:jakarta.transaction-api": "https://github.com/jakartaee/transactions",
    "jakarta.persistence:jakarta.persistence-api": "https://github.com/jakartaee/persistence",
    "org.aspectj:aspectjweaver": "https://github.com/eclipse-aspectj/aspectj",
}


def parse_pom_licenses(data: bytes) -> list[str]:
    """Extract <licenses><license><name> values from an embedded POM, if any."""
    try:
        root = ET.fromstring(data)
    except ET.ParseError:
        return []
    names: list[str] = []
    for elem in root.iter():
        tag = elem.tag.rsplit("}", 1)[-1]
        if tag != "license":
            continue
        name = None
        for child in elem:
            if child.tag.rsplit("}", 1)[-1] == "name" and child.text:
                name = " ".join(child.text.split())
                break
        if name and name not in names:
            names.append(name)
    return names


def split_declared(value: str) -> list[str]:
    return [part.strip() for part in re.split(r"\s*;\s*", value or "") if part.strip()]


def license_links(declared: list[str]) -> list[tuple[str, str]]:
    links: list[tuple[str, str]] = []
    seen: set[str] = set()

    def add(label: str, url: str) -> None:
        if url not in seen:
            links.append((label, url))
            seen.add(url)

    for raw in declared:
        lower = raw.lower()
        found = False
        if "epl" in lower or "eclipse public" in lower:
            add("EPL-2.0", "https://www.eclipse.org/legal/epl-2.0/")
            found = True
        if "lgpl" in lower:
            add("LGPL-2.1", "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html")
            found = True
        # Match GPL only when it is not just the "GPL" suffix inside "LGPL".
        if "gpl" in lower.replace("lgpl", "") or "gnu general public" in lower:
            add("GPL-2.0", "https://www.gnu.org/licenses/old-licenses/gpl-2.0.html")
            found = True
        for key, (label, url) in LICENSE_LINKS.items():
            if key in lower:
                add(label, url)
                found = True
        if "foss exception" in lower:
            add("MySQL Universal FOSS Exception", "https://oss.oracle.com/licenses/universal-foss-exception/")
            found = True
        if "classpath" in lower or "cpe" in lower:
            add("GPL-2.0 with Classpath Exception", "https://openjdk.org/legal/gplv2+ce.html")
            found = True
        if not found:
            add(raw, "https://spdx.org/licenses/")
    return links


def fmt_links(declared: list[str]) -> str:
    links = license_links(declared)
    return "; ".join(f"[{label}]({url})" for label, url in links)


def license_flags(declared: list[str]) -> set[str]:
    text = " ".join(declared).lower()
    flags: set[str] = set()
    if "epl" in text or "eclipse public" in text:
        flags.add("EPL")
    if "lgpl" in text:
        flags.add("LGPL")
    if "gpl" in text.replace("lgpl", "") or "gnu general public" in text:
        flags.add("GPL")
    if "edl" in text or "eclipse distribution" in text:
        flags.add("EDL")
    if "foss exception" in text:
        flags.add("FOSS")
    if "classpath" in text or "cpe" in text:
        flags.add("CPE")
    return flags


def is_copyleft(declared: list[str]) -> bool:
    flags = license_flags(declared)
    return bool(flags & {"EPL", "LGPL", "GPL"})


def copyleft_obligations(row: dict) -> str:
    key = f"{row['group']}:{row['artifact']}"
    flags = license_flags(row["declared"])
    source = UPSTREAM_SOURCE.get(key, "")
    source_text = f" 上游源码：{source}。" if source else ""
    if key in ("ch.qos.logback:logback-classic", "ch.qos.logback:logback-core"):
        return (
            "Logback 采用 **EPL-2.0 或 LGPL-2.1-only 双许可**（可按其一使用）。"
            "以未修改的 jar 形式随应用分发：保留许可证与声明，随附 EPL-2.0/LGPL-2.1 文本或链接；"
            "若分发修改后的 Logback 源码，须按所选许可提供修改后的源码；LGPL-2.1 还要求允许用户替换/重新链接该库。"
            f"{source_text}"
        )
    if key == "com.mysql:mysql-connector-j":
        return (
            "MySQL Connector/J 采用 **GPL-2.0 + Universal FOSS Exception v1.0**。"
            "jar 内已附带完整 `LICENSE`；本项目以未修改的库形式随 Apache-2.0 应用分发，并按 FOSS Exception 使用。"
            "如修改 Connector/J 或在例外范围之外再分发，应重新评估 GPL-2.0 义务（提供对应源码/许可文本）。"
            f"{source_text}"
        )
    if "CPE" in flags:
        return (
            "Jakarta API 采用 **EPL-2.0 或 GPL-2.0 with Classpath Exception 双许可**；"
            "jar 内附 `META-INF/LICENSE.md` 与 `META-INF/NOTICE.md`。保留许可与 NOTICE；"
            "若分发修改后的源码，按所选许可履行源码提供义务。"
            f"{source_text}"
        )
    if "EDL" in flags and "EPL" in flags:
        return (
            "采用 **EDL-1.0 或 EPL-2.0 双许可**；jar 内附 `META-INF/LICENSE.md` 与 `META-INF/NOTICE.md`。"
            "保留许可/NOTICE；如选择 EPL-2.0 并分发修改后的源码，须履行 EPL 的源码提供义务。"
            f"{source_text}"
        )
    if "EPL" in flags:
        return (
            "采用 **EPL-2.0**。保留许可证与声明；如分发修改后的源码，须按 EPL-2.0 提供修改后的源码。"
            f"{source_text}"
        )
    return (
        "包含 copyleft 条款的组件：保留许可证/NOTICE 与可获取的源码；修改或再分发前请按对应许可证评估义务。"
        f"{source_text}"
    )


def match_csv_to_jar(rows: list[dict], jars: list[str]) -> list[dict]:
    """Match inventory rows to actual jars, allowing versions to move."""
    remaining = set(jars)
    matched: list[dict] = []
    for row in rows:
        artifact = row["artifact"]
        exact = row["jar"]
        if exact in remaining:
            actual = exact
        else:
            candidates = [
                j for j in remaining
                if j.lower().startswith((artifact + "-").lower()) and j.lower().endswith(".jar")
            ]
            if len(candidates) != 1:
                raise SystemExit(
                    f"cannot uniquely match inventory row {row['group']}:{artifact}:{row['version']} "
                    f"(jar {exact}) to actual jars {candidates or sorted(remaining)}"
                )
            actual = candidates[0]
        version = actual[:-4][len(artifact) + 1:] if actual.lower().startswith((artifact + "-").lower()) else row["version"]
        if not version:
            version = row["version"]
        remaining.remove(actual)
        out = dict(row)
        out["actual_jar"] = actual
        out["version"] = version
        matched.append(out)
    if remaining:
        raise SystemExit(f"jar libraries missing from license inventory: {sorted(remaining)}")
    return matched


def build_java_rows(jar_path: Path, licenses_csv: Path) -> tuple[list[dict], dict[str, bytes]]:
    with licenses_csv.open(encoding="utf-8-sig", newline="") as handle:
        inventory = list(csv.DictReader(handle))
    with zipfile.ZipFile(jar_path) as fat:
        jars = sorted(
            name.rsplit("/", 1)[-1]
            for name in fat.namelist()
            if name.startswith("BOOT-INF/lib/") and name.endswith(".jar")
        )
        matched = match_csv_to_jar(inventory, jars)
        rows: list[dict] = []
        notices: dict[str, bytes] = {}
        for item in matched:
            data = fat.read("BOOT-INF/lib/" + item["actual_jar"])
            with zipfile.ZipFile(io.BytesIO(data)) as nested:
                names = nested.namelist()
                license_files = sorted({n for n in names if LICENSE_FILE_RE.search(n)})
                notice_files = sorted({n for n in names if NOTICE_FILE_RE.search(n) and not n.endswith(".class")})
                pom_names: list[str] = []
                for p in names:
                    if p.startswith("META-INF/maven/") and p.endswith("/pom.xml"):
                        for name in parse_pom_licenses(nested.read(p)):
                            if name not in pom_names:
                                pom_names.append(name)
                notice_bytes = {n: nested.read(n) for n in notice_files}
            declared = pom_names or split_declared(item.get("pom_licenses", ""))
            if not declared:
                raise SystemExit(f"no declared license for {item['group']}:{item['artifact']}:{item['version']}")
            item2 = {
                "group": item["group"],
                "artifact": item["artifact"],
                "version": item["version"],
                "jar": item["actual_jar"],
                "declared": declared,
                "license_files": license_files,
                "notice_files": notice_files,
            }
            rows.append(item2)
            for n in notice_files:
                notices.setdefault(
                    f"{item2['group']}:{item2['artifact']}:{item2['version']} :: {n}", notice_bytes[n]
                )
    rows.sort(key=lambda r: (r["group"].lower(), r["artifact"].lower()))
    return rows, notices


def build_npm_rows(package_lock: Path) -> list[dict]:
    lock = json.loads(package_lock.read_text(encoding="utf-8"))
    rows: list[dict] = []
    for path, meta in (lock.get("packages") or {}).items():
        if not path or meta.get("dev") is True or meta.get("link") or "node_modules/" not in path:
            continue
        name = path.split("node_modules/")[-1]
        declared = meta.get("license") or ""
        if isinstance(declared, list):
            declared = " OR ".join(str(x) for x in declared)
        if not declared:
            raise SystemExit(f"npm package {name}@{meta.get('version')} has no license in package-lock.json")
        rows.append({
            "name": name,
            "version": str(meta.get("version", "")),
            "declared": [str(declared)],
        })
    rows.sort(key=lambda r: r["name"].lower())
    return rows


def md_escape(text: str) -> str:
    return text.replace("|", "\\|").replace("\n", " ")


def main() -> int:
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jar", type=Path, default=None, help="built Spring Boot fat jar")
    parser.add_argument("--licenses-csv", type=Path, default=None, help="SCA licenses.csv (project/artifact/version/pom_licenses)")
    parser.add_argument("--package-lock", type=Path, default=root / "web" / "package-lock.json")
    parser.add_argument("--output", type=Path, default=root / "THIRD-PARTY-NOTICES.md")
    args = parser.parse_args()

    jar = args.jar
    if jar is None:
        candidates = sorted((root / "commonbase-app" / "target").glob("commonbase-app-*.jar"))
        if not candidates:
            parser.error("--jar not given and no commonbase-app/target/commonbase-app-*.jar found")
        jar = max(candidates, key=lambda p: p.stat().st_mtime)
    if args.licenses_csv is None:
        parser.error("--licenses-csv is required (SCA licenses.csv for the dependency inventory)")
    if not jar.exists():
        parser.error(f"jar not found: {jar}")
    if not args.licenses_csv.exists():
        parser.error(f"licenses.csv not found: {args.licenses_csv}")

    java_rows, notices = build_java_rows(jar, args.licenses_csv)
    project_rows = [r for r in java_rows if r["group"] == PROJECT_GROUP]
    third_party_rows = [r for r in java_rows if r["group"] != PROJECT_GROUP]
    npm_rows = build_npm_rows(args.package_lock)

    lines: list[str] = []
    add = lines.append
    add("# Third-Party Notices")
    add("")
    add("commonbase 以 **Apache License 2.0** 发布（见根目录 `LICENSE`）。本文件汇总随发行物分发的第三方组件、")
    add("声明的许可证及许可证/NOTICE 位置，并列出 copyleft 组件的义务提示。本文件是工程合规信息汇总，不构成法律意见；")
    add("正式发布前应由法务复核。")
    add("")
    add("生成方式：`python scripts/generate-third-party-notices.py --jar <fat jar> --licenses-csv <SCA licenses.csv>`。")
    add("组件版本与 jar 内嵌 LICENSE/NOTICE 文件来自实际构建的 fat jar；声明许可证优先取自 jar 内嵌 POM，")
    add("缺失时取自 SCA 清单（`licenses.csv`）。依赖升级后应重新生成本文件。")
    add("")
    add(f"- 后端：当前构建的 Spring Boot fat jar（`commonbase-app`），包含 **{len(java_rows)}** 个 jar："
        f"**{len(project_rows)}** 个自有 commonbase 模块（`{PROJECT_GROUP}:*`，按项目 Apache-2.0 授权，版本随发布 tag）"
        f"+ **{len(third_party_rows)}** 个第三方组件（下表列出）；")
    add(f"- 前端生产依赖：`web/package-lock.json` 中 **{len(npm_rows)}** 个非 dev 包（仅用于构建 `web/dist` 的运行时依赖树）；")
    add("- 发行物中的 `LICENSE` 与本文件：后端镜像 `/app/licenses/`、前端镜像 `/usr/share/nginx/html/licenses/`，")
    add("  并打入 fat jar 的 `META-INF/`；嵌套的第三方 jar 保留其原始 `LICENSE`/`NOTICE` 文件。")
    add("")
    add("## 1. 项目许可证")
    add("")
    add("commonbase 自身代码按 Apache License, Version 2.0 授权，完整文本见根目录 `LICENSE`。")
    add("根 POM 与 `web/package.json` 均声明 `Apache-2.0`；镜像 OCI label 同样标注 Apache-2.0。")
    add("")
    add("## 2. 后端 Maven 依赖")
    add("")
    add("下表按实际 fat jar 的 `BOOT-INF/lib/` 列出第三方依赖（项目自有 `io.github.datagenplorix:*` 模块不列入，均按项目 Apache-2.0 授权）。")
    add("许可证文件与 NOTICE 文件路径均相对于各自 jar；未内嵌许可证文件的组件给出许可证链接。")
    add("第三方 jar 保留在 fat jar 的 `BOOT-INF/lib/` 内，其原始 LICENSE/NOTICE 未被修改。")
    add("")
    add("| 组件（group:artifact:version） | 声明许可证 | 许可证文件 / 链接 | NOTICE 文件 |")
    add("|---|---|---|---|")
    for row in third_party_rows:
        component = f"`{row['group']}:{row['artifact']}:{row['version']}`"
        declared = "; ".join(row["declared"])
        lic_files = ", ".join(f"`{p}`" for p in row["license_files"]) or "（未内嵌）"
        links = fmt_links(row["declared"])
        lic_cell = f"{lic_files}; {links}"
        notice_cell = ", ".join(f"`{p}`" for p in row["notice_files"]) or "—"
        add(f"| {component} | {md_escape(declared)} | {md_escape(lic_cell)} | {md_escape(notice_cell)} |")
    add("")
    copyleft = [r for r in third_party_rows if is_copyleft(r["declared"])]
    add("## 3. Copyleft 组件与义务说明")
    add("")
    if copyleft:
        add("以下组件声明的许可证包含 EPL/LGPL/GPL（或 GPL + Classpath/FOSS 例外）条款。所有组件均以未修改的上游 jar 形式分发。")
        add("")
        for row in copyleft:
            key = f"{row['group']}:{row['artifact']}:{row['version']}"
            lic_files = ", ".join(f"`{p}`" for p in row["license_files"]) or "（jar 内未内嵌许可证文件，见链接）"
            add(f"### {key}")
            add("")
            add(f"- 声明许可证：{'; '.join(row['declared'])}")
            add(f"- 许可证链接：{fmt_links(row['declared'])}")
            add(f"- jar 内许可证/NOTICE：{lic_files}; {', '.join(f'`{p}`' for p in row['notice_files']) or '—'}")
            add(f"- 义务说明：{copyleft_obligations(row)}")
            add("")
    else:
        add("未发现 EPL/LGPL/GPL 类 copyleft 组件。")
        add("")
    add("### 通用说明")
    add("")
    add("- **EPL-2.0**：允许商业/开源使用与再分发；若分发修改后的 EPL 源码，须按 EPL-2.0 提供修改后的源码；保留版权、许可与 NOTICE。")
    add("- **LGPL-2.1-only**（Logback 双许可之一）：分发未修改库时保留许可与声明；分发修改后的库须提供修改后的源码；"
        "结合作品须允许用户替换/重新链接该库。Logback 同时可按 EPL-2.0 使用，发行方可在二者中择一。")
    add("- **GPL-2.0 + Universal FOSS Exception v1.0**（MySQL Connector/J）：例外允许符合条件的自由/开源项目在例外范围内使用；"
        "本项目按 Apache-2.0 发布，jar 内附完整 `LICENSE`。如修改 Connector/J 或在例外之外再分发，需按 GPL-2.0 履行相应义务。")
    add("- **GPL-2.0 with Classpath Exception**（Jakarta API 双许可之一）：可与独立模块链接并按其自身许可分发；"
        "若修改受 GPL+CPE 约束的源码并分发，需遵守 GPL+CPE 的源码提供等义务；也可选择 EPL-2.0。")
    add("- **EDL-1.0** 是 BSD 风格宽松许可（不是 copyleft），仅需保留版权与许可声明；与 EPL 双许可的组件可择一使用。")
    add("- 本项目的 Apache-2.0 许可不改变第三方组件各自许可证的适用；本文件提供的链接/路径仅便于获取对应文本。")
    add("")
    add("## 4. 前端生产 npm 依赖")
    add("")
    add("来自 `web/package-lock.json` 中非 dev 的运行时包（含传递依赖）；devDependencies（Vite、TypeScript、测试/E2E 工具等）不进入生产 `web/dist`，未列入。")
    add("")
    add("| 包 | 版本 | 声明许可证 | 许可证链接 |")
    add("|---|---|---|---|")
    for row in npm_rows:
        add(f"| `{row['name']}` | {row['version']} | {md_escape('; '.join(row['declared']))} | {fmt_links(row['declared'])} |")
    add("")
    add("## 5. 容器基础镜像与操作系统包")
    add("")
    add("- **web**：`nginxinc/nginx-unprivileged:1.31.7-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e`")
    add("  （nginx 1.31.7，Alpine 3.24；构建时执行 `apk upgrade --no-cache` 应用当前 Alpine 3.24 安全修复）。"
        "nginx 与 Alpine 基础系统包按各自上游许可证分发；`apk info` 可查看已安装包及其声明许可证。")
    add("- **backend**：`eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f`"
        "（Ubuntu 22.04 + Temurin JRE 21；系统包按各自上游许可证分发，许可证文本位于 `/usr/share/doc/`）。")
    add("- 基础镜像/OS 包不在上面的 Maven/npm 清单中；如发布政策要求完整 OS SBOM/许可证清单，应另行生成镜像 SBOM 并随发布归档。")
    add("")
    add("## 6. NOTICE 与保留")
    add("")
    add("- 根 `LICENSE` 与本文件随两个发行镜像一同提供；fat jar 根目录 `META-INF/` 中也有副本。")
    add("- 各第三方 jar 的原始 `LICENSE`/`NOTICE`/`COPYING` 文件保留在 fat jar 的 `BOOT-INF/lib/<jar>` 内；")
    add("  含 NOTICE 的组件已在上表列出 NOTICE 路径。修改或重新打包嵌套 jar 时不得删除这些文件。")
    add("- 本文件不含任何组件的完整许可证正文；EPL-2.0/LGPL-2.1/GPL-2.0 等许可证文本可通过上表链接获取；")
    add("  MySQL Connector/J、Jakarta API 等已在其 jar 内附带完整许可证文本。")
    add("- 本文件应在依赖或基础镜像变化后重新生成并复核；它不是法律意见，也不替代针对发布地区的法律审查。")
    add("")

    args.output.write_text("\n".join(lines), encoding="utf-8", newline="\n")
    print(
        f"wrote {args.output} ({len(lines)} lines): {len(java_rows)} maven jars "
        f"({len(third_party_rows)} third-party + {len(project_rows)} project modules), "
        f"{len(npm_rows)} npm prod packages, {len(copyleft)} copyleft components, "
        f"{len(notices)} embedded NOTICE files"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
