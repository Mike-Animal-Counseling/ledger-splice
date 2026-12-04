"""Regenerate publication figures from committed measurements. Requires Matplotlib and JFR 25."""
import json
import os
import statistics
import subprocess
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.ticker import ScalarFormatter

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "benchmarks/results/release"
FIG = ROOT / "docs/figures"
rows = [json.loads(line) for line in (DATA / "io.jsonl").read_text().splitlines()]
fig, axes = plt.subplots(1, 2, figsize=(10, 4.4), sharey=True)
delays = [10, 50, 200, 2000]
colors = ["#5E6A78", "#007873", "#A04F0B"]
for ax, jdk in zip(axes, ["21", "25"]):
    for strategy, marker, style, color in zip(["SEQUENTIAL", "FIXED", "VIRTUAL"], ["s", "o", "x"], [":", "-", "--"], colors):
        groups = [[r["batchesPerSecond"] for r in rows if r["jdk"].startswith(jdk + ".")
                   and r["delayMs"] == d and r["strategy"] == strategy] for d in delays]
        ax.plot(delays, [statistics.median(g) for g in groups], marker=marker, linestyle=style, linewidth=1.7,
                markersize=7, color=color, label=strategy.title())
        ax.fill_between(delays, [min(g) for g in groups], [max(g) for g in groups], color=color, alpha=.09)
    ax.set(xscale="log", yscale="log", xticks=delays, xlabel="Injected HTTP delay (ms)", title=f"Java {jdk}")
    ax.xaxis.set_major_formatter(ScalarFormatter())
    ax.grid(alpha=.2, axis="y")
    ax.legend(frameon=False, fontsize=9)
axes[0].set_ylabel("Completed batches / second")
fig.suptitle("Throughput under downstream latency", fontsize=16, fontweight="bold")
fig.text(.5, .015, "8 batches × 12 keys per round  |  1 warm-up + 3 measured rounds  |  2-CPU quota, 256 MiB heap  |  sequential 1, parallel 4 in flight",
         ha="center", fontsize=8)
fig.tight_layout(rect=(0, .055, 1, .97))
fig.savefig(FIG / "io-latency.png", dpi=160)
plt.close(fig)

text = subprocess.check_output([os.getenv("JFR", "jfr"), "print", "--events", "jdk.VirtualThreadPinned",
                               "--stack-depth", "7", DATA / "profiles/pin21.jfr"], text=True)
event = text.split("\n}\n", 1)[0] + "\n}"
fig = plt.figure(figsize=(10, 4.2), facecolor="#122435")
fig.text(.035, .91, "JFR   /   jdk.VirtualThreadPinned", color="white", fontsize=15, fontweight="bold")
fig.text(.035, .82, event, family="monospace", fontsize=9.5, color="#FAFBFD", va="top")
fig.text(.035, .04, "Java 21  |  1 carrier, separate monitors  |  first of 32 events across 1 warm-up and 3 measured rounds",
         color="#BCD8DA", fontsize=9)
fig.savefig(FIG / "jfr-pinned.png", dpi=150, facecolor=fig.get_facecolor())
plt.close(fig)
