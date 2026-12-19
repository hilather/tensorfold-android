#!/usr/bin/env python3
"""
Generate a pinned schema-2 model manifest (app/src/main/assets/qwen4.manifest.json)
from Hugging Face Hub API metadata.

For LFS files, uses lfs.sha256 and size directly from the HF API (no multi-GB download).
For non-LFS (git blob) files, fetches the small file at the pinned revision to compute
its true SHA-256 (since HF API only exposes the git SHA-1 blobId for non-LFS files).

Supports per-file repo/revision overrides for mixed-repo manifests (schema 2), e.g.:
  --override model-00001-of-00011.safetensors=owner/shrink-repo@<commit-sha>
"""
import argparse
import hashlib
import json
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

HF_BASE = "https://huggingface.co"
USER_AGENT = "tritspeed-ManifestGen/1.0"

DEFAULT_QWEN4_FILES = [
    "config.json",
    "configuration.json",
    "generation_config.json",
    "hf_quant_config.json",
    "model-00001-of-00011.safetensors",
    "model-00002-of-00011.safetensors",
    "model-00003-of-00011.safetensors",
    "model-00004-of-00011.safetensors",
    "model-00005-of-00011.safetensors",
    "model-00006-of-00011.safetensors",
    "model-00007-of-00011.safetensors",
    "model-00008-of-00011.safetensors",
    "model-00009-of-00011.safetensors",
    "model-00010-of-00011.safetensors",
    "model-00011-of-00011.safetensors",
    "model.safetensors.index.json",
    "preprocessor_config.json",
    "processor_config.json",
    "tiktoken.model",
    "tokenizer-compat/chat_template.jinja",
    "tokenizer-compat/merges.txt",
    "tokenizer-compat/tokenizer.json",
    "tokenizer-compat/tokenizer_config.json",
    "tokenizer-compat/vocab.json",
    "tokenizer_config.json",
    "video_preprocessor_config.json",
]

REPO_RE = re.compile(r"^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
REV_RE = re.compile(r"^[A-Za-z0-9._-]+$")
FOLDER_RE = re.compile(r"^[A-Za-z0-9._-]+$")


def validate_repo(repo: str) -> None:
    if not REPO_RE.match(repo) or ".." in repo:
        raise ValueError(f"Unsafe repo id: {repo!r}")


def validate_rev(rev: str) -> None:
    if not REV_RE.match(rev) or ".." in rev:
        raise ValueError(f"Unsafe revision: {rev!r}")


def validate_path(path: str) -> None:
    if not path or path.startswith("/") or ".." in path or "\\" in path:
        raise ValueError(f"Unsafe relative path: {path!r}")


def http_get_bytes(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.read()


def fetch_repo_info(repo: str, revision: str) -> dict:
    validate_repo(repo)
    validate_rev(revision)
    url = f"{HF_BASE}/api/models/{repo}/revision/{urllib.parse.quote(revision, safe='')}?blobs=true"
    data = json.loads(http_get_bytes(url).decode("utf-8"))
    siblings = {s["rfilename"]: s for s in data.get("siblings", []) if "rfilename" in s}
    return {
        "sha": data.get("sha") or revision,
        "siblings": siblings,
    }


def resolve_file_entry(path: str, repo: str, rev: str, sibling: dict, is_override: bool) -> tuple[dict, bool]:
    validate_path(path)
    size = sibling.get("size")
    lfs = sibling.get("lfs")
    used_lfs = False
    if isinstance(lfs, dict) and lfs.get("sha256"):
        sha256 = lfs["sha256"].lower()
        if size is None:
            size = lfs.get("size")
        used_lfs = True
    else:
        raw_url = f"{HF_BASE}/{repo}/resolve/{rev}/{urllib.parse.quote(path, safe='/')}"
        raw = http_get_bytes(raw_url)
        sha256 = hashlib.sha256(raw).hexdigest()
        if size is not None and size != len(raw):
            raise RuntimeError(f"Size mismatch for {path}: API={size}, fetched={len(raw)}")
        size = len(raw)
    if size is None or not re.fullmatch(r"[0-9a-f]{64}", sha256):
        raise RuntimeError(f"Invalid metadata for {path}: size={size}, sha256={sha256}")
    entry = {"path": path, "size": int(size), "sha256": sha256}
    if is_override:
        entry["repo"] = repo
        entry["revision"] = rev
    return entry, used_lfs


def parse_overrides(items: list[str]) -> dict[str, tuple[str, str]]:
    out = {}
    for item in items:
        if "=" not in item or "@" not in item.split("=", 1)[1]:
            raise ValueError(f"Override must be PATH=OWNER/REPO@REVISION, got {item!r}")
        path, target = item.split("=", 1)
        repo, rev = target.rsplit("@", 1)
        validate_path(path)
        validate_repo(repo)
        validate_rev(rev)
        out[path] = (repo, rev)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description="Generate a pinned schema-2 model manifest from HF Hub")
    ap.add_argument("--repo", default="yanauto/Qwen4-35B-A3B-Heretic-NVFP4", help="Primary Hugging Face repo")
    ap.add_argument("--revision", default="839340506dfd6c3dbfe0c9fdee2cc3704e011528", help="Pinned commit SHA")
    ap.add_argument("--name", default="Qwen4-35B-A3B Heretic (NVFP4)", help="Display name in manifest")
    ap.add_argument("--folder", default="Qwen4-35B-A3B-Heretic-NVFP4", help="Model subfolder name")
    ap.add_argument("--family", default="qwen4", help="Model family")
    ap.add_argument("--schema", type=int, default=2, choices=[1, 2], help="Manifest schema version")
    ap.add_argument("--files-list", help="Optional text file with one relative path per line")
    ap.add_argument("--override", action="append", default=[], help="Per-file override: PATH=OWNER/REPO@REV")
    ap.add_argument("--attribution", action="append", default=[], help="Attribution line (repeatable)")
    ap.add_argument("--out", default="app/src/main/assets/qwen4.manifest.json", help="Output manifest path")
    args = ap.parse_args()

    if not FOLDER_RE.match(args.folder) or ".." in args.folder:
        raise ValueError(f"Unsafe folder name: {args.folder!r}")

    if args.files_list:
        files = [ln.strip() for ln in Path(args.files_list).read_text().splitlines() if ln.strip() and not ln.strip().startswith("#")]
    else:
        files = list(DEFAULT_QWEN4_FILES)

    overrides = parse_overrides(args.override)
    if overrides and args.schema < 2:
        raise ValueError("Per-file overrides require --schema 2")

    repo_cache: dict[tuple[str, str], dict] = {}

    def get_repo(repo: str, rev: str) -> dict:
        key = (repo, rev)
        if key not in repo_cache:
            repo_cache[key] = fetch_repo_info(repo, rev)
        return repo_cache[key]

    primary_info = get_repo(args.repo, args.revision)
    pinned_rev = primary_info["sha"]

    entries = []
    lfs_count = 0
    blob_count = 0
    total_bytes = 0
    for path in files:
        if path in overrides:
            o_repo, o_rev = overrides[path]
            info = get_repo(o_repo, o_rev)
            sib = info["siblings"].get(path)
            if sib is None:
                raise RuntimeError(f"File {path!r} not found in override repo {o_repo}@{o_rev}")
            entry, used_lfs = resolve_file_entry(path, o_repo, info["sha"], sib, is_override=True)
        else:
            sib = primary_info["siblings"].get(path)
            if sib is None:
                raise RuntimeError(f"File {path!r} not found in {args.repo}@{pinned_rev}")
            entry, used_lfs = resolve_file_entry(path, args.repo, pinned_rev, sib, is_override=False)
        if used_lfs:
            lfs_count += 1
        else:
            blob_count += 1
        total_bytes += entry["size"]
        entries.append(entry)

    attributions = args.attribution or [
        "Qwen4-35B-A3B is a model by Qwen (huggingface.co/Qwen/Qwen4-35B-A3B).",
        "NVFP4 quantization originally by RadixArk with NVIDIA Model Optimizer (huggingface.co/RadixArk/Qwen4-35B-A3B-NVFP4).",
        "Heretic abliteration (layers 8-33) by yanauto (huggingface.co/yanauto/Qwen4-35B-A3B-Heretic-NVFP4).",
    ]

    manifest = {
        "schema": args.schema,
        "family": args.family,
        "name": args.name,
        "folder": args.folder,
        "repo": args.repo,
        "revision": pinned_rev,
        "revisionSource": "Hugging Face Hub API (?blobs=true) + direct SHA-256 of non-LFS blobs",
        "license": {
            "id": "apache-2.0",
            "name": "Apache License 2.0",
            "url": "https://www.apache.org/licenses/LICENSE-2.0",
        },
        "attribution": attributions,
        "totalBytes": total_bytes,
        "hashCheck": {
            "lfsSha256": lfs_count,
            "fetchedBlobSha256": blob_count,
        },
        "files": entries,
        "copies": [
            {
                "path": "tokenizer.json",
                "from": "tokenizer-compat/tokenizer.json",
            }
        ],
        "notes": [
            "The engine opens config.json, generation_config.json, tokenizer_config.json, tokenizer.json, a chat_template.jinja (here under tokenizer-compat) and the shards named by model.safetensors.index.json. The other small files are included because they cost nothing.",
            "The repo has no tokenizer.json at its top level. The engine needs one there, so it is listed under copies and made on the phone from tokenizer-compat/tokenizer.json.",
            "Schema 2 supports optional per-file repo and revision overrides for mixed-repo downloads (such as a shrunk 4-bit n-gram table upload).",
        ],
    }

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {out_path}: {len(entries)} files ({lfs_count} LFS, {blob_count} blobs), totalBytes={total_bytes}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
