"""DevPilot benchmarks: retrieval accuracy (vector vs hybrid) and full vs incremental indexing time.

Run while the backend is running and you are signed in.
  python3 eval/run_benchmark.py --repo owner/name                  # retrieval benchmark
  python3 eval/run_benchmark.py --repo owner/name --indexing       # + indexing benchmark
It asks for the DEVPILOT_SESSION cookie (hidden). Standard library only.
"""
from __future__ import annotations

import argparse
import getpass
import json
import pathlib
import sys
import time
import urllib.request

HERE = pathlib.Path(__file__).parent


def call(base, cookie, method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Cookie", f"DEVPILOT_SESSION={cookie}")
    req.add_header("Accept", "application/json")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=600) as r:
        raw = r.read()
        return json.loads(raw) if raw else None


def index(base, cookie, rid, full):
    t0 = time.perf_counter()
    call(base, cookie, "POST", f"/api/repos/{rid}/index" + ("?full=true" if full else ""))
    while True:
        time.sleep(1)
        s = call(base, cookie, "GET", f"/api/repos/{rid}/status")
        print(f"\r  {'full' if full else 'incremental'}: {s['filesProcessed']}/{s['filesTotal']} files   ", end="")
        if s["indexStatus"] in ("READY", "FAILED"):
            print()
            if s["indexStatus"] == "FAILED":
                sys.exit(f"Indexing failed: {s.get('errorMessage')}")
            return s, time.perf_counter() - t0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", required=True)
    ap.add_argument("--base", default="http://localhost:8080")
    ap.add_argument("--questions", default=str(HERE / "devpilot-questions.json"))
    ap.add_argument("--indexing", action="store_true", help="also benchmark full vs incremental indexing")
    a = ap.parse_args()

    cookie = getpass.getpass("DEVPILOT_SESSION cookie (hidden): ").strip()
    repos = call(a.base, cookie, "GET", "/api/repos?refresh=false") or call(a.base, cookie, "GET", "/api/repos")
    repo = next((r for r in repos if r["fullName"].lower() == a.repo.lower()), None)
    if not repo:
        sys.exit(f"{a.repo} not found")
    rid = repo["id"]

    lines = []
    if a.indexing or repo["indexStatus"] != "READY":
        full, full_s = index(a.base, cookie, rid, full=True)
        inc, inc_s = index(a.base, cookie, rid, full=False)
        lines += [
            "INDEXING",
            f"  files: {full['filesTotal']}, chunks: {full['chunkCount']}",
            f"  full index:        {full['lastIndexDurationMs'] / 1000:.1f} s (server), {full_s:.1f} s (wall)",
            f"  incremental (no changes): {inc['lastIndexDurationMs'] / 1000:.1f} s, "
            f"{inc['filesUnchanged']} unchanged files skipped",
            f"  speed-up: {full['lastIndexDurationMs'] / max(1, inc['lastIndexDurationMs']):.1f}x",
        ]

    body = json.loads(pathlib.Path(a.questions).read_text())
    res = call(a.base, cookie, "POST", f"/api/repos/{rid}/retrieval-eval", body)
    lines += [f"RETRIEVAL  ({res['questions']} questions, k = {res['k']})",
              f"  {'mode':<8}{'Hit@1':>8}{'Hit@k':>8}{'MRR':>8}{'median ms':>11}"]
    for m in res["results"]:
        lines.append(f"  {m['mode']:<8}{m['hitAt1']:>8.1%}{m['hitAtK']:>8.1%}{m['mrr']:>8.3f}{m['medianLatencyMs']:>11}")
    misses = [q for m in res["results"] if m["mode"] == "HYBRID" for q in m["perQuestion"] if q["rank"] == 0]
    if misses:
        lines.append("  hybrid misses: " + "; ".join(q["question"][:50] for q in misses))

    print("\n== RESULTS (paste this back) ==")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
