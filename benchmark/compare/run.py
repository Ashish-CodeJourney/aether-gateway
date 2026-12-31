#!/usr/bin/env python3
"""Runs the throughput benchmark. Settings and method: docs/design/throughput-benchmark.md."""
import json
import os
import platform
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time

import analysis
import report

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
CONFIG = os.path.join(HERE, "config")

LITELLM_IMAGE = os.environ.get(
    "LITELLM_IMAGE",
    "ghcr.io/berriai/litellm:v1.116.0@sha256:3da50b8ad7c69c7188b1da1bde3c42f0b60d87abdf4d931a374e916dfc041c31")
POSTGRES_IMAGE = os.environ.get("BENCH_POSTGRES_IMAGE", "pgvector/pgvector:pg17")
REDIS_IMAGE = os.environ.get("BENCH_REDIS_IMAGE", "redis:8")
TOOL_IMAGE = "aether-bench-tool"

QUICK = os.environ.get("BENCH_QUICK") == "1"


def setting(name, default, quick):
    return os.environ.get(name, quick if QUICK else default)


def numbers(text):
    return [int(part) for part in text.split(",") if part]


WINDOW = int(setting("BENCH_WINDOW", "60", "5"))
WARMUP = int(setting("BENCH_WARMUP", "10", "3"))
REPS = int(setting("BENCH_REPS", "3", "1"))
JIT_WARMUP = int(setting("BENCH_JIT_WARMUP", "30", "5"))
LEVELS = numbers(setting("BENCH_LEVELS", "1,8,32,128,512", "1,32"))
RATES = numbers(setting("BENCH_RATES", "100,500", "100"))
SEARCH = setting("BENCH_SEARCH", "1", "1") == "1"
SEARCH_VARIANTS = [name for name in setting("BENCH_SEARCH_VARIANTS", "", "aether-lite,head-lite").split(",") if name]
SEARCH_START = int(setting("BENCH_SEARCH_START", "200", "200"))
SEARCH_BISECTIONS = int(setting("BENCH_SEARCH_BISECTIONS", "4", "1"))
PROBE = int(setting("BENCH_PROBE", "15", "3"))
P99_BOUND_MS = float(os.environ.get("BENCH_P99_BOUND_MS", "250"))
CPUS = int(os.environ.get("BENCH_CPUS", "2"))
MEMORY = os.environ.get("BENCH_MEMORY", "4g")
BULKHEAD = os.environ.get("BENCH_BULKHEAD")
BASE_REFS = os.environ.get("BENCH_BASE_REF", "")
SUITE = "refs" if BASE_REFS else "compare"
DELAY = os.environ.get("BENCH_DELAY", "0ms" if SUITE == "refs" else "10ms")
CHUNKS = os.environ.get("BENCH_CHUNKS", "20")
GAP = os.environ.get("BENCH_GAP", "0ms" if SUITE == "refs" else "2ms")
ONLY = [name for name in os.environ.get("BENCH_VARIANTS", "").split(",") if name]
MODEL_VOLUME = os.environ.get("BENCH_MODEL_VOLUME")
SUBNET = os.environ.get("BENCH_SUBNET", "198.18.178.0/24")
QUIET_CORES = float(os.environ.get("BENCH_QUIET_CORES", "1.0"))
FOREIGN_CORES = float(os.environ.get("BENCH_FOREIGN_CORES", "1.5"))
RETRIES = int(os.environ.get("BENCH_RETRIES", "5"))
QUIET_WAIT = int(setting("BENCH_QUIET_WAIT", "3600", "0"))
OUT = os.path.abspath(os.environ.get("BENCH_OUT", os.path.join(HERE, "out", time.strftime("%Y%m%d-%H%M%S"))))

PREFIX = "bench-%d" % os.getpid()
NETWORK = PREFIX + "-net"

CPUSETS = {
    "proxy": os.environ.get("BENCH_PROXY_CPUSET", "0,1" if CPUS == 2 else "0-%d" % (CPUS - 1)),
    "stores": os.environ.get("BENCH_STORES_CPUSET", "2,8" if CPUS == 2 else "4,10"),
    "stub": os.environ.get("BENCH_STUB_CPUSET", "3,9" if CPUS == 2 else "4,10"),
    "load": os.environ.get("BENCH_LOAD_CPUSET", "4,5,10,11" if CPUS == 2 else "5,11"),
}

created_containers = []


def log(message):
    line = "%s %s" % (time.strftime("%H:%M:%S"), message)
    print(line, flush=True)
    with open(os.path.join(OUT, "run.log"), "a") as handle:
        handle.write(line + "\n")


def sh(*command, check=True, timeout=None):
    done = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          universal_newlines=True, timeout=timeout)
    if check and done.returncode != 0:
        raise RuntimeError("%s\n%s" % (" ".join(command), done.stderr[-3000:]))
    return done.stdout.strip()


def git(*args):
    return sh("git", "-C", REPO, *args)


# ---- images ----

def build(context, tag, dockerfile, target=None):
    log("building %s" % tag)
    command = ["docker", "build", "-t", tag, "-f", os.path.join(context, dockerfile)]
    if target:
        command += ["--target", target]
    with open(os.path.join(OUT, "build-%s.log" % tag.replace("/", "_").replace(":", "_")), "w") as handle:
        if subprocess.run(command + [context], stdout=handle, stderr=handle).returncode != 0:
            raise RuntimeError("build of %s failed, see %s" % (tag, handle.name))


def image_exists(tag):
    return subprocess.run(["docker", "image", "inspect", tag], stdout=subprocess.DEVNULL,
                          stderr=subprocess.DEVNULL).returncode == 0


def drop_cache_mounts(path):
    """Older Dockerfiles use a build cache mount, which needs buildx; the image is the same without it."""
    with open(path) as handle:
        text = handle.read()
    with open(path, "w") as handle:
        handle.write(re.sub(r" --mount=type=cache,\S+", "", text))


def aether_image(ref, stack):
    """The gateway image of a git ref, built in a temporary worktree; with no ref, of this checkout."""
    dockerfile = "aether-gateway/gateway-proxy/Dockerfile"
    if ref is None:
        override = os.environ.get("AETHER_IMAGE_%s" % stack.upper())
        if override:
            return override, override
        sha = git("rev-parse", "--short=10", "HEAD")
        tag = "aether-bench:checkout-%s-%s" % (sha, stack)
        build(REPO, tag, dockerfile, stack)
        return tag, "checkout at " + sha
    sha = git("rev-parse", "--short=10", ref + "^{commit}")
    tag = "aether-bench:%s-%s" % (sha, stack)
    if not image_exists(tag):
        holder = tempfile.mkdtemp(prefix="aether-bench-src-")
        worktree = os.path.join(holder, sha)
        git("worktree", "add", "--detach", worktree, sha)
        try:
            drop_cache_mounts(os.path.join(worktree, dockerfile))
            build(worktree, tag, dockerfile, stack)
        finally:
            git("worktree", "remove", "--force", worktree)
            shutil.rmtree(holder)
    return tag, sha


# ---- containers ----

def run_container(name, image, cpuset, args=(), env=None, volumes=(), alias=None, entrypoint=None,
                  memory=None):
    full = "%s-%s" % (PREFIX, name)
    command = ["docker", "run", "-d", "--name", full, "--network", NETWORK, "--cpuset-cpus", cpuset,
               "--log-opt", "max-size=200m", "--log-opt", "max-file=1"]
    if alias:
        command += ["--network-alias", alias]
    if memory:
        command += ["--memory", memory, "--memory-swap", memory, "--cpus", str(CPUS)]
    for key, value in (env or {}).items():
        command += ["-e", "%s=%s" % (key, value)]
    for source, destination in volumes:
        command += ["-v", "%s:%s:ro" % (source, destination)]
    if entrypoint:
        command += ["--entrypoint", entrypoint]
    created_containers.append(full)
    sh(*(command + [image] + list(args)))
    return full


def generator(*command, check=True):
    return sh("docker", "exec", PREFIX + "-load", *command, check=check)


def http(url, headers=(), data=None):
    command = ["wget", "-q", "-O", "-", "-T", "10"]
    for header in headers:
        command += ["--header", header]
    if data is not None:
        command += ["--header", "Content-Type: application/json", "--post-data", json.dumps(data)]
    return generator(*(command + [url]))


def exited(container):
    return container and sh("docker", "inspect", "-f", "{{.State.Running}}", container) != "true"


def wait_for(description, probe, seconds=240, container=None):
    deadline = time.time() + seconds
    while time.time() < deadline:
        try:
            probe()
            return
        except RuntimeError:
            if exited(container):
                tail = sh("docker", "logs", "--tail", "30", container, check=False)
                raise RuntimeError("%s exited while starting\n%s" % (description, tail))
            time.sleep(1)
    raise RuntimeError("%s did not become ready in %ss" % (description, seconds))


def cleanup():
    for name in created_containers:
        subprocess.run(["docker", "rm", "-f", "-v", name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    subprocess.run(["docker", "network", "rm", NETWORK], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


# ---- resource sampling (cgroup v1 and v2) ----

def cgroup(container_id):
    v1 = "/sys/fs/cgroup/memory/docker/" + container_id
    if os.path.isdir(v1):
        return {"memory": v1 + "/memory.stat", "memory_key": "total_rss",
                "cpu": "/sys/fs/cgroup/cpuacct/docker/%s/cpuacct.usage" % container_id}
    base = "/sys/fs/cgroup/system.slice/docker-%s.scope" % container_id
    return {"memory": base + "/memory.stat", "memory_key": "anon", "cpu": base + "/cpu.stat"}


def rss_bytes(paths):
    with open(paths["memory"]) as handle:
        for line in handle:
            key, value = line.split()
            if key == paths["memory_key"]:
                return int(value)
    return 0


def cpu_seconds(paths):
    with open(paths["cpu"]) as handle:
        text = handle.read()
    if paths["cpu"].endswith("cpuacct.usage"):
        return int(text) / 1e9
    return int(dict(line.split() for line in text.splitlines())["usage_usec"]) / 1e6


def host_busy_seconds():
    """CPU seconds the whole machine has spent doing anything."""
    with open("/proc/stat") as handle:
        user, nice, system, _, _, irq, softirq, steal = [int(v) for v in handle.readline().split()[1:9]]
    return (user + nice + system + irq + softirq + steal) / os.sysconf("SC_CLK_TCK")


def clock_mhz():
    try:
        with open("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq") as handle:
            return int(handle.read()) / 1000.0
    except OSError:
        return 0.0


class Sampler(threading.Thread):
    def __init__(self, containers):
        super().__init__(daemon=True)
        self.paths = {role: cgroup(sh("docker", "inspect", "-f", "{{.Id}}", name))
                      for role, name in containers.items()}
        self.samples = []
        self.stopped = threading.Event()

    def take(self):
        row = {"time": time.time(), "mhz": clock_mhz(), "host": host_busy_seconds()}
        for role, paths in self.paths.items():
            row[role] = (rss_bytes(paths), cpu_seconds(paths))
        self.samples.append(row)

    def run(self):
        while not self.stopped.is_set():
            self.take()
            self.stopped.wait(0.5)

    def finish(self):
        self.stopped.set()
        self.join()

    def usage(self, start, seconds):
        inside = [row for row in self.samples if start <= row["time"] <= start + seconds]
        if len(inside) < 2:
            return {}
        span = inside[-1]["time"] - inside[0]["time"]
        result = {"clock_mhz": sum(row["mhz"] for row in inside) / len(inside),
                  "host_cores": (inside[-1]["host"] - inside[0]["host"]) / span}
        for role in self.paths:
            result[role] = {"peak_rss_mb": max(row[role][0] for row in inside) / 1048576.0,
                            "mean_rss_mb": sum(row[role][0] for row in inside) / len(inside) / 1048576.0,
                            "cpu_cores": (inside[-1][role][1] - inside[0][role][1]) / span}
        result["foreign_cores"] = analysis.foreign_cores(
            result["host_cores"], [result[role]["cpu_cores"] for role in self.paths])
        return result


# ---- variants ----

class Variant:
    def __init__(self, name, kind, note, url="http://mock:9000", key="", containers=(), database=None):
        self.name = name
        self.kind = kind
        self.note = note
        self.url = url + "/v1/chat/completions"
        self.base = url
        self.key = key
        self.containers = list(containers)
        self.database = database
        self.sent = 0

    def pause(self):
        for name in self.containers:
            sh("docker", "pause", name)

    def resume(self):
        for name in self.containers:
            sh("docker", "unpause", name, check=False)


def psql(database, statement):
    return sh("docker", "exec", PREFIX + "-postgres", "psql", "-U", "postgres", "-d", database, "-tAc", statement)


stores_started = []


def start_stores():
    if stores_started:
        return
    run_container("postgres", POSTGRES_IMAGE, CPUSETS["stores"], alias="postgres",
                  env={"POSTGRES_PASSWORD": "postgres"}, args=["-c", "max_connections=200"])
    run_container("redis", REDIS_IMAGE, CPUSETS["stores"], alias="redis")
    wait_for("postgres", lambda: sh("docker", "exec", PREFIX + "-postgres", "pg_isready", "-h", "127.0.0.1",
                                    "-U", "postgres"))
    stores_started.append(True)


def new_database(name):
    start_stores()
    psql("postgres", "CREATE DATABASE " + name)


def start_aether(name, image, stack, note, bulkhead):
    alias = name.replace("_", "-")
    env = {
        "MOCK_API_KEY": "sk-dummy-upstream",
        "AETHER_ADMIN_API_KEY": "admin-bench",
        "AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS": "mock",
        "ROUTING_CONFIG_PATH": "/bench/routing.yaml",
        "COST_MODEL_CONFIG_PATH": "/bench/cost-model.yaml",
    }
    if bulkhead:
        env["AETHER_ROUTING_BULKHEAD_MAX_CONCURRENT_CALLS"] = bulkhead
    database = None
    if stack == "lite":
        env["AETHER_LITE_BOOTSTRAP_API_KEY"] = "aeth_bench"
    else:
        database = "db_" + name.replace("-", "_")
        new_database(database)
        env.update({"GATEWAY_DB_URL": "jdbc:postgresql://postgres:5432/" + database,
                    "GATEWAY_DB_USER": "postgres", "GATEWAY_DB_PASSWORD": "postgres",
                    "SPRING_DATA_REDIS_HOST": "redis", "AETHER_CACHE_SEMANTIC_ENABLED": "false"})
    volumes = [(os.path.join(CONFIG, "aether-routing.yaml"), "/bench/routing.yaml"),
               (os.path.join(CONFIG, "aether-cost-model.yaml"), "/bench/cost-model.yaml")]
    if stack == "full" and MODEL_VOLUME:
        env["AETHER_CACHE_ONNX_RESOURCE_CACHE_DIR"] = "/onnx-cache"
        env["DJL_CACHE_DIR"] = "/onnx-cache/djl"
        volumes.append((MODEL_VOLUME, "/onnx-cache"))
    container = run_container(name, image, CPUSETS["proxy"], env=env, alias=alias, memory=MEMORY, volumes=volumes)
    url = "http://%s:8080" % alias
    wait_for(name, lambda: http(url + "/healthz"), container=container)
    key = "aeth_bench"
    if stack == "full":
        created = http(url + "/admin/api-keys", headers=["X-Aether-Admin-Key: admin-bench"], data={"name": "bench"})
        key = json.loads(created)["raw_key"]
    return Variant(name, "aether", note, url, key, [container], database)


def start_litellm(name, config, workers, note, with_database=False, production=False):
    master = "sk-bench-master"
    env = {"LITELLM_MASTER_KEY": master, "LITELLM_SALT_KEY": "sk-bench-salt",
           "LITELLM_LOCAL_MODEL_COST_MAP": "True"}
    if production:
        env.update({"LITELLM_MODE": "PRODUCTION", "LITELLM_LOG": "ERROR"})
    database = None
    if with_database:
        database = "db_" + name.replace("-", "_")
        new_database(database)
        env["DATABASE_URL"] = "postgresql://postgres:postgres@postgres:5432/" + database
    args = ["--config", "/bench/config.yaml", "--port", "4000"]
    if workers:
        args += ["--num_workers", str(workers)]
    container = run_container(name, LITELLM_IMAGE, CPUSETS["proxy"], args=args, env=env, alias=name,
                              memory=MEMORY, volumes=[(os.path.join(CONFIG, config), "/bench/config.yaml")])
    url = "http://%s:4000" % name
    wait_for(name, lambda: http(url + "/health/liveliness"), 420, container)
    key = master
    if with_database:
        created = http(url + "/key/generate", headers=["Authorization: Bearer " + master], data={})
        key = json.loads(created)["key"]
    return Variant(name, "litellm", note, url, key, [container], database)


def compare_variants():
    workers = CPUS
    lite, lite_ref = aether_image(os.environ.get("AETHER_REF"), "lite")
    full, full_ref = aether_image(os.environ.get("AETHER_REF"), "full")
    bulkhead = BULKHEAD or "10000"
    yield "aether-lite", lambda: start_aether(
        "aether-lite", lite, "lite",
        "Aether %s, lite mode, no database, bulkhead %s" % (lite_ref, bulkhead), bulkhead)
    yield "aether-full", lambda: start_aether(
        "aether-full", full, "full",
        "Aether %s, full mode, Postgres and Redis, bulkhead %s" % (full_ref, bulkhead), bulkhead)
    yield "litellm-default", lambda: start_litellm(
        "litellm-default", "litellm-default.yaml", None, "LiteLLM default: 1 worker, no database")
    yield "litellm-production", lambda: start_litellm(
        "litellm-production", "litellm-production.yaml", workers,
        "LiteLLM production settings: %d workers, no database" % workers, production=True)
    yield "litellm-db", lambda: start_litellm(
        "litellm-db", "litellm-db.yaml", workers,
        "LiteLLM production settings: %d workers, Postgres, virtual key and spend logs" % workers,
        with_database=True, production=True)


def refs_variants():
    head_ref = os.environ.get("AETHER_REF")
    wanted = {}
    for entry in BASE_REFS.split(","):
        ref, _, stacks = entry.partition(":")
        wanted[ref] = (stacks or os.environ.get("BENCH_STACKS", "lite,full")).replace("+", ",").split(",")
    stacks_needed = sorted({stack for stacks in wanted.values() for stack in stacks}, reverse=True)
    plan = [("head", head_ref, stack) for stack in stacks_needed]
    plan += [("base", ref, stack) for ref, stacks in wanted.items() for stack in stacks]
    for role, ref, stack in plan:
        image, label = aether_image(ref, stack)
        name = "%s-%s" % ("head" if role == "head" else "base-" + label, stack)
        note = "Aether %s, %s mode, bulkhead %s" % (label, stack, BULKHEAD or "default")
        yield name, (lambda n=name, i=image, s=stack, t=note: start_aether(n, i, s, t, BULKHEAD))


# ---- measuring ----

def load(variant, stream, mode, value, warmup, window):
    command = ["bench", "load", "-url", variant.url, "-key", variant.key, "-mode", mode,
               "-warmup", "%ds" % warmup, "-duration", "%ds" % window]
    command += ["-c", str(value)] if mode == "closed" else ["-rate", str(value)]
    if stream:
        command.append("-stream")
    result = json.loads(generator(*command))
    variant.sent += result["sent"]
    return result


def busy_cores(seconds):
    start, began = host_busy_seconds(), time.time()
    time.sleep(seconds)
    return (host_busy_seconds() - start) / (time.time() - began)


def wait_until_quiet():
    """Before a window the proxies are paused or idle, so whatever the machine does then is not the benchmark's."""
    deadline = time.time() + QUIET_WAIT
    while True:
        cores = busy_cores(2)
        if cores <= QUIET_CORES or time.time() >= deadline:
            return cores
        log("waiting: %.1f cores busy with other work" % cores)
        time.sleep(30)


def readings():
    others = [name for name in sh("docker", "ps", "--format", "{{.Names}}").split() if not name.startswith(PREFIX)]
    stats = sh("docker", "stats", "--no-stream", "--format", "{{.Name}} {{.CPUPerc}} {{.MemUsage}}", *others) \
        if others else ""
    return {"uptime": sh("uptime"), "other_containers": stats.splitlines()}


def measure(variant, stream, mode, value, warmup, window):
    """One window, taken again when other work ran on the machine during it."""
    discarded = []
    while True:
        quiet = wait_until_quiet()
        seen = readings()
        result = measure_once(variant, stream, mode, value, warmup, window)
        foreign = result["usage"].get("foreign_cores", 0.0)
        if foreign <= FOREIGN_CORES or len(discarded) >= RETRIES or QUICK:
            result["readings"] = dict(seen, busy_cores_before=quiet)
            result["discarded"] = discarded
            return result
        log("discarding a window: %.1f cores of other work (%s)" % (foreign, seen["uptime"]))
        discarded.append(foreign)


def measure_once(variant, stream, mode, value, warmup, window):
    variant.resume()
    containers = {"load": PREFIX + "-load", "stub": PREFIX + "-mock"}
    if variant.containers:
        containers["proxy"] = variant.containers[0]
    if variant.database:
        containers["postgres"] = PREFIX + "-postgres"
        containers["redis"] = PREFIX + "-redis"
    load_average = os.getloadavg()[0]
    sampler = Sampler(containers)
    sampler.start()
    try:
        result = load(variant, stream, mode, value, warmup, window)
    finally:
        sampler.finish()
    result["usage"] = sampler.usage(result["window_start_unix"], window)
    result["load_average_before"] = load_average
    drain(variant)
    variant.pause()
    return result


def drain(variant, limit=60):
    """Waits for the proxy to finish its backlog, so it is not paused with work that would slow its next window."""
    if not variant.containers:
        return
    paths = cgroup(sh("docker", "inspect", "-f", "{{.Id}}", variant.containers[0]))
    deadline = time.time() + limit
    before = cpu_seconds(paths)
    while time.time() < deadline:
        time.sleep(1)
        now = cpu_seconds(paths)
        if now - before < 0.1:
            return
        before = now
    log("%s was still busy %ds after its window" % (variant.name, limit))


def preflight():
    others = [name for name in sh("docker", "ps", "--format", "{{.Names}}").split() if not name.startswith(PREFIX)]
    load_average = os.getloadavg()[0]
    log("load average %.1f, other running containers: %s" % (load_average, ", ".join(others) or "none"))
    if load_average > 2 and not QUICK:
        log("WARNING: this machine is not quiet; the figures of this run are not fit to publish")


def saved(path, produce):
    target = os.path.join(OUT, "results", path + ".json")
    if os.path.exists(target):
        with open(target) as handle:
            return json.load(handle)
    value = produce()
    os.makedirs(os.path.dirname(target), exist_ok=True)
    with open(target + ".part", "w") as handle:
        json.dump(value, handle)
    os.rename(target + ".part", target)
    return value


def rotated(variants, rep):
    shift = (rep - 1) % len(variants)
    return variants[shift:] + variants[:shift]


def kind_of(stream):
    return "streams" if stream else "calls"


def fixed_load(variants):
    plan = [("closed", level) for level in LEVELS] + [("open", rate) for rate in RATES]
    for mode, value in plan:
        for stream in (False, True):
            for rep in range(1, REPS + 1):
                for variant in rotated(variants, rep):
                    path = "%s/%s/%s-%d/%d" % (variant.name, kind_of(stream), mode, value, rep)
                    result = saved(path, lambda: measure(variant, stream, mode, value, WARMUP, WINDOW))
                    log("%s rps=%.0f p99=%.1fms errors=%d dropped=%d" % (
                        path, result["achieved_rps"], result["latency_ms"]["p99"], result["errors"],
                        result["dropped"]))


def max_sustained(variant, stream, start):
    probes = []

    def probe(rate, window=PROBE):
        result = measure(variant, stream, "open", rate, min(WARMUP, 5), window)
        passed = analysis.sustained(result, P99_BOUND_MS)
        probes.append({"rate": rate, "window": window, "passed": passed, "result": result})
        log("  probe %s %s rate=%d window=%ds achieved=%.0f p99=%.1f errors=%d dropped=%d %s" % (
            variant.name, kind_of(stream), rate, window, result["achieved_rps"], result["latency_ms"]["p99"],
            result["errors"], result["dropped"], "ok" if passed else "no"))
        return passed

    rate = analysis.search_max_rate(probe, start, SEARCH_BISECTIONS)
    for _ in range(6):
        if rate <= 0 or probe(rate, WINDOW):
            break
        rate = int(rate * 0.92)
    else:
        rate = 0
    return {"rate": rate, "probes": probes}


def searches(variants):
    for stream in (False, True):
        for rep in range(1, REPS + 1):
            for variant in rotated(variants, rep):
                if SEARCH_VARIANTS and variant.name not in SEARCH_VARIANTS:
                    continue
                base = "%s/%s/max" % (variant.name, kind_of(stream))
                first = os.path.join(OUT, "results", base, "1.json")
                start = SEARCH_START
                if rep > 1 and os.path.exists(first):
                    with open(first) as handle:
                        start = max(int(json.load(handle)["rate"] * 0.9), 10)
                found = saved("%s/%d" % (base, rep), lambda: max_sustained(variant, stream, start))
                log("%s/%d max sustained %d/s" % (base, rep, found["rate"]))


def logged_rows(variant):
    """Request-log rows written, against requests answered: a shortfall means rows were dropped."""
    table = 'request_log' if variant.kind == "aether" else '"LiteLLM_SpendLogs"'
    variant.resume()
    count, previous, stable_since = 0, -1, time.time()
    quiet = 5 if QUICK and variant.kind == "aether" else 90
    while time.time() - stable_since < quiet:
        count = int(psql(variant.database, "SELECT count(*) FROM " + table))
        if count != previous:
            previous, stable_since = count, time.time()
        time.sleep(3)
    variant.pause()
    return count


def dropped_counter(variant):
    """The gateway's own count of request-log rows it could not write; builds without it report "none"."""
    try:
        metrics = http(variant.base + "/actuator/prometheus")
    except RuntimeError:
        return "unreadable"
    counts = [float(line.rsplit(" ", 1)[1]) for line in metrics.splitlines()
              if line.startswith("aether_gateway_request_log_dropped_total")]
    return sum(counts) if counts else "none"


def closing_facts(variants):
    facts = {}
    for variant in variants:
        entry = {"sent_in_this_process": variant.sent}
        if variant.containers:
            variant.resume()
            entry["rss_after_load_mb"] = rss_bytes(cgroup(sh(
                "docker", "inspect", "-f", "{{.Id}}", variant.containers[0]))) / 1048576.0
            entry["oom_killed"] = sh("docker", "inspect", "-f", "{{.State.OOMKilled}}", variant.containers[0])
            entry["restarts"] = sh("docker", "inspect", "-f", "{{.RestartCount}}", variant.containers[0])
            logs = subprocess.run(["docker", "logs", variant.containers[0]], stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, universal_newlines=True, errors="replace").stdout
            entry["log_queue_full_lines"] = logs.count("Request log queue full")
            if variant.kind == "aether":
                entry["dropped_counter"] = dropped_counter(variant)
            with open(os.path.join(OUT, "%s.log" % variant.name), "w") as handle:
                handle.write(logs[-2000000:])
            variant.pause()
        if variant.database:
            entry["request_log_rows"] = logged_rows(variant)
        facts[variant.name] = entry
    with open(os.path.join(OUT, "closing.json"), "w") as handle:
        json.dump(facts, handle, indent=2)


def environment(variants):
    with open("/proc/cpuinfo") as handle:
        model = next(line.split(":", 1)[1].strip() for line in handle if line.startswith("model name"))
    with open("/proc/meminfo") as handle:
        memory_kb = int(handle.readline().split()[1])
    return {
        "date": time.strftime("%Y-%m-%d %H:%M %z"),
        "cpu": model, "logical_cpus": os.cpu_count(), "ram_gb": round(memory_kb / 1048576.0, 1),
        "kernel": platform.release(), "docker": sh("docker", "version", "-f", "{{.Server.Version}}"),
        "litellm_image": LITELLM_IMAGE, "postgres_image": POSTGRES_IMAGE, "redis_image": REDIS_IMAGE,
        "suite": SUITE, "cpus": CPUS, "memory_limit": MEMORY, "cpusets": CPUSETS,
        "search_variants": SEARCH_VARIANTS or "all", "window_s": WINDOW, "warmup_s": WARMUP, "reps": REPS, "levels": LEVELS, "rates": RATES,
        "p99_bound_ms": P99_BOUND_MS, "probe_s": PROBE, "stub": {"delay": DELAY, "chunks": CHUNKS, "gap": GAP},
        "variants": {variant.name: variant.note for variant in variants},
    }


def main():
    os.makedirs(OUT, exist_ok=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    log("results in %s" % OUT)
    preflight()
    try:
        build(os.path.join(HERE, "loadgen"), TOOL_IMAGE, "Dockerfile")
        builders = [(name, start) for name, start in
                    (refs_variants() if SUITE == "refs" else compare_variants())
                    if not ONLY or name in ONLY]
        # Gateways before the provider host allow-list refuse private addresses;
        # 198.18.0.0/15 is reserved for benchmarking and not among those.
        sh("docker", "network", "create", "--internal", "--subnet", SUBNET, NETWORK)
        run_container("mock", TOOL_IMAGE, CPUSETS["stub"], alias="mock",
                      args=["stub", "-delay", DELAY, "-chunks", CHUNKS, "-gap", GAP])
        run_container("load", TOOL_IMAGE, CPUSETS["load"], entrypoint="sleep", args=["infinity"])
        wait_for("mock upstream", lambda: http("http://mock:9000/health"))
        direct = Variant("direct", "direct", "load generator to the mock upstream, no proxy")
        variants = [direct]
        idle = {}
        for name, start in builders:
            log("starting %s" % name)
            variant = start()
            time.sleep(3 if QUICK else 30)
            idle[name] = rss_bytes(cgroup(sh("docker", "inspect", "-f", "{{.Id}}",
                                             variant.containers[0]))) / 1048576.0
            variants.append(variant)
            variant.pause()
        with open(os.path.join(OUT, "environment.json"), "w") as handle:
            json.dump(dict(environment(variants), idle_rss_mb=idle), handle, indent=2)
        for variant in variants:
            variant.resume()
            for stream in (False, True):
                load(variant, stream, "closed", 32, 1, JIT_WARMUP)
            variant.pause()
        fixed_load(variants)
        if SEARCH:
            searches(variants)
        closing_facts(variants)
    finally:
        cleanup()
    report.write(OUT)
    log("summary: %s" % os.path.join(OUT, "summary.md"))


if __name__ == "__main__":
    main()
