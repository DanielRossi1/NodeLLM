"""Host test for tools/phone-mem-sampler.sh with a fake adb and dumpsys on PATH and a fake /proc. No real adb or device."""
import os, pathlib, shutil, stat, subprocess, sys, tempfile, time

ROOT = pathlib.Path(__file__).resolve().parents[1]
SAMPLER = ROOT / "tools" / "phone-mem-sampler.sh"
SERIAL = "fake-serial-7"
MEM_KEYS = ["MemFree", "MemAvailable", "Cached", "Shmem", "AnonPages", "Mapped", "SReclaimable", "SUnreclaim",
            "KernelStack", "PageTables", "SwapFree", "Unevictable", "Dirty", "Writeback"]
VM = {"pswpout": 42, "pgscan_direct": 7, "pgsteal_direct": 5, "allocstall_normal": 3, "allocstall_movable": 1,
      "pgmajfault": 9, "workingset_refault_anon": 2, "workingset_refault_file": 4, "pgfault": 9999}  # pgfault: not requested

# Fake adb: logs arguments; logcat and `dmesg -w` record their pid and exec sleep, so that pid is what must be killed.
FAKE_ADB = """#!{python}
import os, sys
args = sys.argv[1:]
open(os.environ["FAKE_ADB_LOG"], "a").write(" ".join(args) + "\\n")
if args[:1] == ["devices"]:
    print("List of devices attached")
    for serial in filter(None, os.environ["FAKE_DEVICES"].split(",")):
        print(serial + "\\tdevice")
    sys.exit(0)
verb, rest, pid_dir = args[2], args[3:], os.environ["FAKE_PID_DIR"]
if verb == "logcat" or rest[:1] == ["dmesg -w"]:
    name = "logcat" if verb == "logcat" else "kernel"
    open(os.path.join(pid_dir, name + ".pid"), "w").write(str(os.getpid()))
    print("fake " + name + " line", flush=True)
    os.execvp("sleep", ["sleep", "300"])
if "DMESG_READABLE" in rest[0]:
    print("DMESG_READABLE" if os.environ["FAKE_DMESG"] == "1" else "DMESG_UNREADABLE")
    sys.exit(0)
os.execvp("sh", ["sh", "-c", rest[0]])
"""


def write_proc(root: pathlib.Path) -> None:
    root.mkdir()
    (root / "meminfo").write_text("".join(f"{k}:{1000 + i * 10:>12} kB\n" for i, k in enumerate(MEM_KEYS)))
    (root / "vmstat").write_text("".join(f"{k} {v}\n" for k, v in VM.items()))
    # pid: (name, VmRSS, RssAnon, RssFile, RssShmem) in kB; pids 500..512 are filler with VmRSS 1000*i kB
    procs = {100: ("system_server", 900000, 500000, 300000, 100000), 200: ("big_app", 1800000, 1700000, 50000, 50000)}
    procs.update({499 + i: (f"p{i}", 1000 * i, 1000 * i, 0, 0) for i in range(1, 14)})
    for pid, (name, rss, anon, file, shmem) in procs.items():
        (root / str(pid)).mkdir()
        (root / str(pid) / "status").write_text(f"Name:\t{name}\nVmHWM:\t 1 kB\nVmRSS:\t{rss} kB\nRssAnon:\t{anon} kB\n"
                                                f"RssFile:\t{file} kB\nRssShmem:\t{shmem} kB\n")
    (root / "300").mkdir(); (root / "300" / "status").write_text("Name:\tkworker/0:1\nState:\tI\n")  # kernel thread: no VmRSS
    (root / "400").mkdir()  # no status file: unreadable, must be skipped


def wait_dead(pid: int) -> bool:
    for _ in range(40):
        try:
            os.kill(pid, 0)
        except ProcessLookupError:
            return True
        time.sleep(0.1)
    return False


def run_sampler(env: dict, out: pathlib.Path) -> subprocess.CompletedProcess:
    return subprocess.run(["bash", str(SAMPLER), "watch", str(out)], env=env, capture_output=True, text=True, timeout=120)
def main() -> int:
    work = pathlib.Path(tempfile.mkdtemp(prefix="phone-mem-check-"))
    failures: list[str] = []
    def check(cond: bool, message: str) -> None:
        if not cond:
            failures.append(message)

    try:
        bindir, pid_dir, proc = work / "bin", work / "pids", work / "proc"
        bindir.mkdir()
        pid_dir.mkdir()
        (bindir / "adb").write_text(FAKE_ADB.format(python=sys.executable))
        (bindir / "dumpsys").write_text("#!/bin/sh\necho 'M DUMPSYS_NOISE 999'\n")
        for name in ("adb", "dumpsys"):
            os.chmod(bindir / name, stat.S_IRWXU)
        write_proc(proc)
        sentinel = subprocess.Popen(["sleep", "300"])  # not started by the sampler: must survive the run
        def env_for(log: pathlib.Path, dmesg: str, devices: str, **extra: str) -> dict:
            return {**os.environ, "ADB": str(bindir / "adb"), "PATH": f"{bindir}:{os.environ['PATH']}",
                    "FAKE_ADB_LOG": str(log), "FAKE_PID_DIR": str(pid_dir), "FAKE_DMESG": dmesg,
                    "FAKE_DEVICES": devices, "PROC_ROOT": str(proc), "SAMPLE_INTERVAL": "0", **extra}

        # Run A: readable dmesg, 3 samples, opt-in dumpsys on sample 2.
        log_a, out_a = work / "adb-a.log", work / "run-a"
        res = run_sampler(env_for(log_a, "1", SERIAL, SAMPLE_COUNT="3", DUMPSYS_EVERY="2"), out_a)
        check(res.returncode == 0, f"run A exit {res.returncode}: {res.stderr}")
        vm_names = list(VM)[:-1]  # pgfault is not requested
        samples = [line.split("\t") for line in (out_a / "samples.tsv").read_text().splitlines()]
        mem_want = [str(1000 + i * 10) for i in range(len(MEM_KEYS))]
        check(samples[0] == ["device_epoch_s"] + [k + "_kB" for k in MEM_KEYS] + vm_names and len(samples) == 4,
              f"samples header or row count: {samples[0]}, {len(samples) - 1} rows")
        for row in samples[1:]:
            check(row[1:1 + len(MEM_KEYS)] == mem_want, f"meminfo: {row}")
            check(row[1 + len(MEM_KEYS):] == [str(VM[k]) for k in vm_names], f"vmstat: {row}")
            check(abs(int(row[0]) - time.time()) < 120, f"epoch not current: {row[0]}")
        procs = [line.split("\t") for line in (out_a / "procs.tsv").read_text().splitlines()]
        check(procs[0] == ["device_epoch_s", "rank", "pid", "name", "VmRSS_kB", "RssAnon_kB", "RssFile_kB",
                           "RssShmem_kB"], f"procs header: {procs[0]}")
        rows, top12 = procs[1:], ["200", "100"] + [str(p) for p in range(512, 502, -1)]
        check(len(rows) == 36, f"expected 12 processes x 3 samples, got {len(rows)}")
        for s in range(3):
            block = rows[s * 12:(s + 1) * 12]
            check([r[1] for r in block] == [str(i) for i in range(1, 13)], "ranks not 1..12")
            check([r[2] for r in block] == top12, f"top-12 pids: {[r[2] for r in block]}")
        check(rows[0][3:] == ["big_app", "1800000", "1700000", "50000", "50000"]
              and rows[1][3:] == ["system_server", "900000", "500000", "300000", "100000"], f"big rows: {rows[:2]}")
        check(not any(r[2] in ("300", "400", "500", "502") for r in rows), "kernel thread, unreadable or small pid kept")
        check((out_a / "device-stream.txt").read_text().count("D-BEGIN") == 1, "expected one dumpsys block")
        text = (out_a / "samples.tsv").read_text() + (out_a / "procs.tsv").read_text()
        check("pgfault" not in text and "DUMPSYS" not in text, "unrequested counter or dumpsys in TSVs")
        check("fake logcat line" in (out_a / "logcat.log").read_text(), "logcat not written")
        check("fake kernel line" in (out_a / "kernel.log").read_text(), "kernel log not written")
        calls = log_a.read_text().splitlines()
        check(all(c.startswith(f"-s {SERIAL} ") or c == "devices" for c in calls), f"another serial used: {calls}")
        check(sum(" shell " in c for c in calls) == 3, f"expected probe, dmesg and one sampling shell: {calls}")
        check(not any(" -c" in c for c in calls if "logcat" in c), "logcat -c would clear the buffer")
        for name in ("logcat", "kernel"):
            check((pid_dir / f"{name}.pid").exists() and wait_dead(int((pid_dir / f"{name}.pid").read_text())),
                  f"{name} child not started or still alive")
        check(sentinel.poll() is None, "sampler killed a process it did not start")

        # Run B: unreadable dmesg, 2 samples, no dumpsys: no kernel.log, one shell call less.
        log_b, out_b = work / "adb-b.log", work / "run-b"
        res = run_sampler(env_for(log_b, "0", SERIAL, SAMPLE_COUNT="2"), out_b)
        check(res.returncode == 0 and not (out_b / "kernel.log").exists(), f"run B: {res.stderr} / kernel.log present")
        check(len((out_b / "samples.tsv").read_text().splitlines()) == 3, "run B should have 2 sample rows")
        check("D-BEGIN" not in (out_b / "device-stream.txt").read_text(), "dumpsys ran without DUMPSYS_EVERY")
        check(sum(" shell " in c for c in log_b.read_text().splitlines()) == 2, "run B shell count")

        # Run C: exactly one device; two devices, zero devices, an existing output and a bad interval must all fail.
        cases = [("two devices", f"{SERIAL},other", work / "c1", {}), ("no device", "", work / "c2", {}),
                 ("existing output", SERIAL, out_b, {}), ("bad interval", SERIAL, work / "c3", {"SAMPLE_INTERVAL": "1.5"})]
        for label, devices, target, extra in cases:
            existed = target.exists()
            res = run_sampler(env_for(work / "adb-c.log", "0", devices, **extra), target)
            check(res.returncode != 0 and target.exists() == existed, f"{label}: must fail without touching {target}")
        sentinel.kill()
    finally:
        shutil.rmtree(work, ignore_errors=True)

    if failures:
        print("phone-mem-sampler checks FAILED:\n" + "\n".join(f"  - {f}" for f in failures))
        return 1
    print("phone-mem-sampler checks passed: columns, parsing, top-12 selection, opt-in dumpsys, kernel log gating, cleanup")
    return 0


if __name__ == "__main__":
    sys.exit(main())
