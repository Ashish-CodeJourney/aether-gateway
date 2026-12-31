"""Turns the raw result files of a run into summary.md."""
import json
import os
import sys

import analysis

DIRECT = "direct"
KINDS = ("calls", "streams")


def collect(out):
    """{variant: {kind: {load: {rep: result}}}} from <out>/results."""
    data = {}
    root = os.path.join(out, "results")
    for folder, _, files in os.walk(root):
        for name in files:
            if not name.endswith(".json"):
                continue
            variant, kind, load = os.path.relpath(folder, root).split(os.sep)
            with open(os.path.join(folder, name)) as handle:
                data.setdefault(variant, {}).setdefault(kind, {}).setdefault(load, {})[int(name[:-5])] = json.load(handle)
    return data


def load_order(label):
    mode, _, value = label.partition("-")
    return ("closed", "open", "max").index(mode), int(value or 0)


def loads_of(data, kind):
    return sorted({load for variant in data.values() for load in variant.get(kind, {})}, key=load_order)


def percentile_of(runs, field, percentile):
    return {rep: run[field][percentile] for rep, run in runs.items()}


def cell(values, digits=1):
    if not values:
        return "-"
    middle, low, high = analysis.spread(list(values))
    if len(values) == 1:
        return "%.*f" % (digits, middle)
    return "%.*f (%.*f-%.*f)" % (digits, middle, digits, low, digits, high)


def table(header, rows):
    lines = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    return lines + ["| " + " | ".join(str(value) for value in row) + " |" for row in rows] + [""]


def load_title(load):
    mode, _, value = load.partition("-")
    return "closed loop, %s in flight" % value if mode == "closed" else "open loop, %s requests/s offered" % value


def usage_of(runs, role, field):
    return [run["usage"][role][field] for run in runs.values() if role in run.get("usage", {})]


def fixed_table(data, names, kind, load):
    direct = data.get(DIRECT, {}).get(kind, {}).get(load, {})
    stream = kind == "streams"
    header = ["variant", "requests/s", "p50 ms", "p95 ms", "p99 ms", "added p50", "added p95", "added p99"]
    if stream:
        header += ["first chunk p50", "first chunk p99", "added first chunk p99"]
    header += ["errors", "dropped", "proxy CPU cores", "proxy peak RSS MB"]
    rows = []
    for name in names:
        runs = data[name].get(kind, {}).get(load)
        if not runs:
            continue
        row = [name, cell([run["achieved_rps"] for run in runs.values()], 0)]
        row += [cell(percentile_of(runs, "latency_ms", p).values(), 2) for p in ("p50", "p95", "p99")]
        row += [cell(analysis.added(percentile_of(runs, "latency_ms", p), percentile_of(direct, "latency_ms", p)), 2)
                if name != DIRECT else "" for p in ("p50", "p95", "p99")]
        if stream:
            row += [cell(percentile_of(runs, "first_chunk_ms", p).values(), 2) for p in ("p50", "p99")]
            row.append(cell(analysis.added(percentile_of(runs, "first_chunk_ms", "p99"),
                                           percentile_of(direct, "first_chunk_ms", "p99")), 2)
                       if name != DIRECT else "")
        errors = {}
        for run in runs.values():
            for error, count in run.get("error_kinds", {}).items():
                errors[error] = errors.get(error, 0) + count
        row.append(", ".join("%s %d" % pair for pair in sorted(errors.items())) or "0")
        row.append(sum(run["dropped"] for run in runs.values()))
        row.append(cell(usage_of(runs, "proxy", "cpu_cores"), 2))
        row.append(cell(usage_of(runs, "proxy", "peak_rss_mb"), 0))
        rows.append(row)
    return table(header, rows)


def comparisons(data, head, base):
    rows = []
    direct = data.get(DIRECT, {})
    for kind in KINDS:
        for load in loads_of({head: data[head], base: data[base]}, kind):
            before = data[base].get(kind, {}).get(load)
            after = data[head].get(kind, {}).get(load)
            if not before or not after:
                continue

            def add(metric, old, new, higher_is_better, gated):
                if not old or not new:
                    return
                row = analysis.compare(old, new, higher_is_better)
                row.update(kind=kind, load=load, metric=metric, base=cell(old, 2), head=cell(new, 2),
                           gate=analysis.gate(old, new, higher_is_better) if gated else None)
                rows.append(row)

            if load == "max":
                add("max sustained requests/s", [run["rate"] for run in before.values()],
                    [run["rate"] for run in after.values()], True, True)
                continue
            if load.startswith("closed"):
                add("requests/s", [run["achieved_rps"] for run in before.values()],
                    [run["achieved_rps"] for run in after.values()], True, True)
            for p in ("p50", "p99"):
                add("%s ms" % p, list(percentile_of(before, "latency_ms", p).values()),
                    list(percentile_of(after, "latency_ms", p).values()), False, False)
            direct_runs = direct.get(kind, {}).get(load, {})
            add("p99 added ms",
                analysis.added(percentile_of(before, "latency_ms", "p99"), percentile_of(direct_runs, "latency_ms", "p99")),
                analysis.added(percentile_of(after, "latency_ms", "p99"), percentile_of(direct_runs, "latency_ms", "p99")),
                False, True)
    return rows


def comparison_section(data):
    lines = []
    for base in sorted(name for name in data if name.startswith("base-")):
        head = "head-" + base.rsplit("-", 1)[1]
        if head not in data:
            continue
        rows = comparisons(data, head, base)
        verdicts = [row["gate"] for row in rows if row["gate"]]
        lines += ["## %s against %s" % (head, base), "",
                  "Release gate (10%% on requests/s and on p99 added latency): %d fail, %d inconclusive (more than 10%% "
                  "worse but inside the run-to-run spread), %d pass." % (
                      verdicts.count("fail"), verdicts.count("inconclusive"), verdicts.count("pass")), ""]
        lines += table(["kind", "load", "metric", "before", "after", "change %", "verdict", "gate"],
                       [[row["kind"], row["load"], row["metric"], row["base"], row["head"],
                         "%+.1f" % row["delta_pct"], row["verdict"], row["gate"] or ""] for row in rows])
    return lines


def variability(data):
    """Run-to-run spread of requests/s in the closed loop: (max - min) / median."""
    spreads = []
    for variant in data.values():
        for kind in variant.values():
            for load, runs in kind.items():
                if load.startswith("closed") and len(runs) > 1:
                    middle, low, high = analysis.spread([run["achieved_rps"] for run in runs.values()])
                    if middle:
                        spreads.append((high - low) / middle * 100)
    if not spreads:
        return "not measured (one repetition)"
    spreads.sort()
    return "median %.1f%%, worst %.1f%% across %d cells" % (spreads[len(spreads) // 2], spreads[-1], len(spreads))


def read_json(path, default):
    if not os.path.exists(path):
        return default
    with open(path) as handle:
        return json.load(handle)


def render(out):
    data = collect(out)
    environment = read_json(os.path.join(out, "environment.json"), {})
    closing = read_json(os.path.join(out, "closing.json"), {})
    names = list(environment.get("variants", {})) or sorted(data)
    names = [name for name in names if name in data]
    lines = ["# Benchmark summary", "", "Cells are the median of the repetitions, with the range in brackets.", "",
             "```json", json.dumps(environment, indent=2), "```", "",
             "Run-to-run spread of closed-loop requests/s: %s." % variability(data), ""]
    for kind in KINDS:
        for load in loads_of(data, kind):
            if load == "max":
                continue
            lines += ["## %s: %s" % (kind, load_title(load)), ""] + fixed_table(data, names, kind, load)
        rows = []
        for name in names:
            runs = data[name].get(kind, {}).get("max")
            if runs:
                rows.append([name, cell([run["rate"] for run in runs.values()], 0)])
        if rows:
            lines += ["## %s: highest sustained rate (no errors, p99 within bound)" % kind, ""]
            lines += table(["variant", "requests/s"], rows)
    lines += comparison_section(data)
    lines += ["## Memory, request log and process health", ""]
    idle = environment.get("idle_rss_mb", {})
    lines += table(["variant", "idle RSS MB", "RSS after load MB", "OOM killed", "restarts", "requests sent",
                    "request log rows", "dropped-row counter",
                    "'queue full' log lines"],
                   [[name, "%.0f" % idle[name] if name in idle else "-",
                     "%.0f" % closing[name]["rss_after_load_mb"] if "rss_after_load_mb" in closing.get(name, {}) else "-",
                     closing.get(name, {}).get("oom_killed", "-"), closing.get(name, {}).get("restarts", "-"),
                     closing.get(name, {}).get("sent_in_this_process", "-"),
                     closing.get(name, {}).get("request_log_rows", "-"),
                     closing.get(name, {}).get("dropped_counter", "-"),
                     closing.get(name, {}).get("log_queue_full_lines", "-")] for name in names])
    everything = [run for variant in data.values() for kind in variant.values()
                  for load, runs in kind.items() if load != "max" for run in runs.values()]
    lines += ["## Is the harness itself the limit?", ""]
    for role, label in (("load", "load generator"), ("stub", "mock upstream"), ("postgres", "Postgres"),
                        ("redis", "Redis")):
        cores = [run["usage"][role]["cpu_cores"] for run in everything if role in run.get("usage", {})]
        if cores:
            lines.append("- %s CPU cores: highest window %.2f" % (label, max(cores)))
    lags = [run["send_lag_ms"]["p99"] for run in everything if run.get("mode") == "open"]
    if lags:
        lines.append("- open-loop send lag p99: median %.2f ms, worst %.2f ms" % (analysis.median(lags), max(lags)))
    clocks = [run["usage"]["clock_mhz"] for run in everything if run.get("usage")]
    if clocks:
        lines.append("- CPU clock (core 0, window mean): %.0f-%.0f MHz" % (min(clocks), max(clocks)))
    loads = [run.get("load_average_before", 0) for run in everything]
    if loads:
        lines.append("- host 1-minute load average before a window: median %.1f, highest %.1f" % (
            analysis.median(loads), max(loads)))
    foreign = [run["usage"]["foreign_cores"] for run in everything if "foreign_cores" in run.get("usage", {})]
    if foreign:
        lines.append("- CPU cores used by other work during a window: median %.2f, highest %.2f" % (
            analysis.median(foreign), max(foreign)))
        lines.append("- windows discarded and taken again for other work: %d" % sum(
            len(run.get("discarded", [])) for run in everything))
    others = sorted({line.split()[0] for run in everything
                     for line in run.get("readings", {}).get("other_containers", [])})
    lines.append("- other containers running: %s" % (", ".join(others) or "none"))
    return "\n".join(lines) + "\n"


def write(out):
    with open(os.path.join(out, "summary.md"), "w") as handle:
        handle.write(render(out))


if __name__ == "__main__":
    write(sys.argv[1])
