"""`loop.py final` (T15, computer side): fakes only, no Gradle/GPU/evaluate.py/Tavily/judge. Real git for the worktrees."""
import json

import pytest

import loop
from conftest import git
from test_loop import promoted_run, stub_loop


FAKE_ENV = b"TAVILY_API_KEY=tvly-FAKE_TEST_KEY_123\n"


def heldout(env, web: int, news: int = 0, srcn: int = 0):
    """A held-out tasks.jsonl of source metadata only (Tavily-capable turns: web, news, and the web turns of SOURCE_N)."""
    lines = [{"id": f"w{i}", "source": "WEB", "turns": [{"source": "WEB", "user": "q"}]} for i in range(web)]
    lines += [{"id": f"n{i}", "source": "NEWS", "turns": [{"source": "NEWS", "user": "q"}]} for i in range(news)]
    lines += [{"id": f"s{i}", "source": "SOURCE_N", "turns": [{"source": "WEB", "user": "q"}, {"source": "WEB", "user": "source 1"}]} for i in range(srcn)]
    lines += [{"id": "m0", "source": "MEMORY", "turns": [{"source": "NONE", "user": "q"}]}, {"id": "k0", "source": "WIKIPEDIA", "turns": [{"source": "WIKIPEDIA", "user": "q"}]}]
    (env["data"] / "heldout/tasks.jsonl").write_text("\n".join(json.dumps(l) for l in lines) + "\n")
    (env["repo"] / ".env").write_bytes(FAKE_ENV)  # fake; the real file is never touched by tests
    (env["repo"] / ".git/info/exclude").write_text(".env\napp/build/\n")  # like the real .gitignore


def backend_cls(calls, credits=3, rc=None, fail=None, crash=None, events=None, dev=None):
    """A StubBackend whose held-out evaluations are recorded, pay `credits` into the run's ledger, and can fail or crash.
    Host calls go to `calls`; device calls and the in-memory emulator's events go to `events` (a list of tuples).
    `dev` hooks: state, build(wt) -> may raise, install(wt), tests(cls) -> (rc, out), eval(call) -> rc, installed(apk sha) -> sha override."""
    events = events if events is not None else []
    dev = dev or {}

    class B(loop.StubBackend):
        def evaluate(self, worktree, out, live, timeout, split="dev", model=None, backend=None, judge_cache=None, device=None):
            if split != "heldout":
                return super().evaluate(worktree, out, live, timeout)
            call = {"model": model, "backend": backend, "live": live, "wt": worktree.name, "cache": judge_cache, "out": out.name, "device": device}
            if device:
                events.append(("eval", worktree.name, device, live, (worktree / ".env").exists()))
                super().evaluate(worktree, out, live, timeout, split, model, backend, judge_cache, device)
                self.installed = loop.sha((worktree / loop.eval_device.APK).read_bytes()) if (worktree / loop.eval_device.APK).exists() else "x"
                return dev.get("eval", lambda c: 0)(call)
            calls.append(call)
            super().evaluate(worktree, out, live, timeout, split, model, backend, judge_cache)
            (out / "ledger.jsonl").write_text(json.dumps({"credits": credits}) + "\n")
            if crash and crash(call):
                raise KeyboardInterrupt
            return (rc or (lambda c: 0))(call)

        def device_state(self):
            events.append(("state",))
            return dev.get("state", lambda: "device")()

        def device_build(self, worktree):
            events.append(("build", worktree.name, (worktree / ".env").read_bytes() if (worktree / ".env").exists() else None))
            dev.get("build", lambda wt: None)(worktree)
            super().device_build(worktree)

        def device_install(self, worktree):
            events.append(("install", worktree.name))
            dev.get("install", lambda wt: None)(worktree)
            super().device_install(worktree)

        def instrument(self, test_class, args, timeout):
            events.append(("test", test_class.rsplit(".", 1)[1], dict(args)))
            return dev.get("tests", lambda c: (0, "OK (1 test)\n"))(test_class)

        def run_as_ls(self, rel):
            return dev.get("ls", lambda r: [])(rel)

        def run_as_cat(self, rel):
            return dev.get("cat", lambda r: None)(rel)

        def installed_apk_sha256(self):
            return dev.get("installed", lambda sha: sha)(super().installed_apk_sha256())

    return B


def at_main_complete(env):
    lp = promoted_run(env)
    lp.state["status"] = "main_complete"
    lp.save()
    return lp


def final_loop(env, cls, hook=None):
    return loop.Loop("r1", env["data"], cls, hook=hook, repo=env["repo"])


ORDER = [(m, k) for m in loop.FINAL_MODELS for k in ("base", "frontier")]


def test_start_status_guard_and_other_commands_refuse_during_final(env):
    heldout(env, 3)
    lp = promoted_run(env)  # awaiting_review
    for status in ("awaiting_review", "stopped", "initialized", "running"):
        lp.state["status"] = status
        lp.save()
        with pytest.raises(SystemExit):
            final_loop(env, backend_cls([])).final()
    lp.state["status"] = "main_complete"
    lp.save()
    assert final_loop(env, backend_cls([])).final() == 0
    st = final_loop(env, loop.StubBackend).state
    assert st["status"] == "final_complete"
    with pytest.raises(SystemExit, match="already complete"):
        final_loop(env, backend_cls([])).final()
    for status in loop.FINAL_STATUSES:
        lp = stub_loop(env)
        lp.state["status"] = status
        lp.save()
        with pytest.raises(SystemExit, match="in `final`"):
            stub_loop(env).run("main")
        with pytest.raises(SystemExit, match="in `final`"):
            stub_loop(env).resume()
        with pytest.raises(SystemExit, match="in `final`"):
            loop.cmd_rebase(type("A", (), {"run": "r1", "data_root": env["data"], "repo": env["repo"], "base": env["base"], "note": "x"}))
        assert stub_loop(env).status()["status"] == status  # status still works


def test_precheck_stops_without_the_note_and_raises_the_cap_with_it_leaving_config_alone(env, capsys):
    heldout(env, 45)  # 45 turns x 2 x 5 = 450 > 400 credits
    at_main_complete(env)
    cfg_bytes = (env["data"] / "runs/r1/config.json").read_bytes()
    calls = []
    assert final_loop(env, backend_cls(calls)).final() == 2
    out = next(json.loads(l) for l in capsys.readouterr().out.splitlines() if l.startswith('{"precheck"'))
    assert out["precheck"] == "insufficient credits" and out["estimate"] == 450 and out["remaining"] == 400 and out["used"] == 0
    st = final_loop(env, loop.StubBackend).state
    assert st["status"] == "main_complete" and "final" not in st and not calls
    assert not final_loop(env, loop.StubBackend).final_worktree("base").exists()  # nothing was set up before the check

    assert final_loop(env, backend_cls(calls)).final("user approved 2026-12-14") == 0
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert fin["budget"] == {**fin["budget"], "cap": 450, "old_cap": 400, "raised": True, "note": "user approved 2026-12-14", "estimate": 450, "used": 0}
    assert (env["data"] / "runs/r1/config.json").read_bytes() == cfg_bytes  # config.json is never edited
    assert calls[0]["live"] == 450


def test_precheck_counts_news_and_source_n_web_turns_and_passes_when_credits_suffice(env):
    heldout(env, web=4, news=3, srcn=2)  # 4 + 3 + 2 first turns (the "source N" follow-ups never search) = 9 turns
    assert loop.tavily_estimate(env["data"] / "heldout/tasks.jsonl") == {"tasks": 9, "turns": 9, "estimate": 90}
    at_main_complete(env)
    calls = []
    assert final_loop(env, backend_cls(calls)).final() == 0  # 110 <= 400: no note needed
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert fin["budget"]["cap"] == 400 and fin["budget"]["raised"] is False and fin["budget"]["note"] is None


def test_runs_in_order_with_live_budget_from_cap_and_counted_ledgers_including_carries(env):
    heldout(env, 10)
    lp = at_main_complete(env)
    cand = lp.run_dir / "candidates/01-stub-1"
    (cand / "eval").mkdir(parents=True, exist_ok=True)
    (cand / "eval/ledger.jsonl").write_text(json.dumps({"credits": 20}) + "\n")
    (cand / "ledger-carry.jsonl").write_text(json.dumps({"credits": 5}) + "\n")  # candidate accounting is unchanged
    assert loop.ledger_used(lp.run_dir) == 25
    calls = []
    assert final_loop(env, backend_cls(calls, credits=3)).final() == 0
    assert [(c["model"], c["backend"]) for c in calls] == [(m, "gpu") for m, _ in ORDER]
    assert [c["live"] for c in calls] == [400 - 25 - 3 * i for i in range(6)]  # recomputed before each run from the counted ledgers
    assert all(c["cache"] == env["data"] / "heldout/judge-cache" for c in calls)
    assert [c["out"] for c in calls] == [f"host-{m}-{k}" for m, k in ORDER]
    assert loop.ledger_used(lp.run_dir) == 25 + 18
    assert final_loop(env, loop.StubBackend).state["final"]["steps"]["host-qwen3-frontier"]["credits"] == 3


def test_worktrees_are_fresh_detached_siblings_at_base_and_base_plus_patch(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    calls = []
    assert final_loop(env, backend_cls(calls)).final() == 0
    base_wt, front_wt = lp.final_worktree("base"), lp.final_worktree("frontier")
    assert base_wt.parent == env["repo"].parent and base_wt != lp.worktree and base_wt != env["repo"]
    patch = lp.run_dir / lp.incumbent()["patch"]
    for wt in (base_wt, front_wt):
        assert git(wt, "rev-parse", "HEAD").strip() == env["base"]
    assert git(base_wt, "status", "--porcelain", "--", ".", ":!app/build") == ""
    assert "stub mechanism" in (front_wt / loop.ALLOWLIST[0]).read_text() and (front_wt / lp_test_file(front_wt)).is_file()
    assert git(front_wt, "apply", "--check", "-R", str(patch)) == ""  # the patch is exactly what is applied
    assert {c["wt"] for c in calls if c["out"].endswith("-base")} == {base_wt.name} and {c["wt"] for c in calls if c["out"].endswith("-frontier")} == {front_wt.name}
    assert git(env["repo"], "status", "--porcelain", "--", ".", ":!app/build") == ""
    assert git(env["repo"], "rev-parse", "HEAD").strip() == env["base"]  # the main checkout was never touched
    assert not (lp.worktree / "app/build").exists()


def lp_test_file(wt):
    return next(p.relative_to(wt) for p in (wt / loop.StubBackend.TESTDIR).glob("StubMechanism*Test.kt"))


def test_a_worktree_that_does_not_match_the_patch_stops_the_run_and_resume_reuses_a_matching_one(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    calls = []
    with pytest.raises(KeyboardInterrupt):
        final_loop(env, backend_cls(calls, crash=lambda c: len(calls) == 2)).final()
    front = lp.final_worktree("frontier")
    stray = front / "stray.kt"
    stray.write_text("x\n")  # a leftover change: the tree is no longer base + patch
    assert final_loop(env, backend_cls(calls)).final() == 2
    st = final_loop(env, loop.StubBackend).state
    assert st["status"] == "final_running" and "content differs" in st["final"]["stop_reason"] and len(calls) == 2
    stray.unlink()
    assert final_loop(env, backend_cls(calls)).final() == 0  # the same worktree is reused once it matches again
    assert [c["out"] for c in calls[2:]] == [f"host-{m}-{k}" for m, k in ORDER[1:]]  # the crashed run reruns whole


def test_a_changed_base_worktree_or_head_stops_the_run(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    calls = []
    with pytest.raises(KeyboardInterrupt):
        final_loop(env, backend_cls(calls, crash=lambda c: len(calls) == 1)).final()
    base = lp.final_worktree("base")
    (base / "app/src/main/java/other.kt").write_text("changed\n")
    assert final_loop(env, backend_cls(calls)).final() == 2
    git(base, "checkout", "--", ".")
    git(base, "commit", "-q", "--allow-empty", "-m", "moved")  # HEAD is no longer the base
    assert final_loop(env, backend_cls(calls)).final() == 2
    assert "HEAD is not the run's base" in final_loop(env, loop.StubBackend).state["final"]["stop_reason"] and len(calls) == 1


def test_a_gpu_failure_reruns_that_models_pair_on_cpu_and_records_the_backend(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    calls = []
    cls = backend_cls(calls, rc=lambda c: 3 if (c["model"] == "gemma4-e2b" and c["backend"] == "gpu") else 0)
    assert final_loop(env, cls).final() == 0
    assert [(c["model"], c["out"][len("host-" + c["model"] + "-"):], c["backend"]) for c in calls] == [
        ("gemma4-e4b", "base", "gpu"), ("gemma4-e4b", "frontier", "gpu"),
        ("gemma4-e2b", "base", "gpu"), ("gemma4-e2b", "base", "cpu"), ("gemma4-e2b", "frontier", "cpu"),
        ("qwen3", "base", "gpu"), ("qwen3", "frontier", "gpu"),
    ]
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert {n: s["backend"] for n, s in fin["steps"].items() if n.startswith("host-")} == {
        "host-gemma4-e4b-base": "gpu", "host-gemma4-e4b-frontier": "gpu", "host-gemma4-e2b-base": "cpu", "host-gemma4-e2b-frontier": "cpu",
        "host-qwen3-base": "gpu", "host-qwen3-frontier": "gpu"}
    assert fin["gpu_failures"][0]["model"] == "gemma4-e2b" and fin["backend"] == {"gemma4-e2b": "cpu"}
    assert (lp.run_dir / "final/host-gemma4-e2b-base-gpu-failed.log").is_file()
    assert "| backend | cpu | cpu | |" in (env["repo"] / "app/build/reports/harness-loop/r1/summary.md").read_text()


def test_a_gpu_failure_on_the_second_run_of_a_model_reruns_the_first_too(env):
    heldout(env, 2)
    at_main_complete(env)
    calls = []
    cls = backend_cls(calls, rc=lambda c: 3 if (c["model"] == "qwen3" and c["out"].endswith("frontier") and c["backend"] == "gpu") else 0)
    assert final_loop(env, cls).final() == 0
    q = [(c["out"], c["backend"]) for c in calls if c["model"] == "qwen3"]
    assert q == [("host-qwen3-base", "gpu"), ("host-qwen3-frontier", "gpu"), ("host-qwen3-base", "cpu"), ("host-qwen3-frontier", "cpu")]


def test_an_invalid_run_is_recorded_and_reported_not_a_stop(env):
    heldout(env, 2)
    at_main_complete(env)
    calls = []
    assert final_loop(env, backend_cls(calls, rc=lambda c: 1 if c["model"] == "qwen3" else 0)).final() == 0  # exit 1 = invalid, not a runner failure
    assert len(calls) == 6 and all(c["backend"] == "gpu" for c in calls)
    assert final_loop(env, loop.StubBackend).state["status"] == "final_complete"


def test_runner_failure_classification():
    ok = {"valid": True, "invalid_reasons": [], "rows": [{"id": "a", "infra": None}]}
    assert loop.runner_failure(0, ok) is None
    assert loop.runner_failure(1, {**ok, "valid": False, "invalid_reasons": ["3 replay misses"], "rows": [{"id": "a", "infra": "replay miss: tavily k"}]}) is None
    assert loop.runner_failure(1, {**ok, "rows": [{"id": "a", "infra": "judge: failed"}]}) is None
    assert loop.runner_failure(-9, None) and loop.runner_failure(2, ok) and loop.runner_failure(1, None)
    assert "runner exit" in loop.runner_failure(1, {**ok, "invalid_reasons": ["runner exit 1"]})
    assert "missing trace" in loop.runner_failure(1, {**ok, "rows": [{"id": "b", "infra": "missing trace"}]})


def test_resume_after_a_crash_mid_run_skips_finished_runs_and_still_counts_the_crashed_ledger(env):
    heldout(env, 10)
    lp = at_main_complete(env)
    calls = []
    with pytest.raises(KeyboardInterrupt):
        final_loop(env, backend_cls(calls, credits=7, crash=lambda c: len(calls) == 3)).final()
    st = final_loop(env, loop.StubBackend).state
    assert st["status"] == "final_running" and sorted(st["final"]["steps"]) == ["host-gemma4-e4b-base", "host-gemma4-e4b-frontier"]
    assert loop.ledger_used(lp.run_dir) == 3 * 7  # the crashed run's ledger still counts
    assert (lp.run_dir / "final/host-gemma4-e2b-base/ledger.jsonl").is_file()
    assert stub_loop(env).status()["status"] == "final_running"

    assert final_loop(env, backend_cls(calls, credits=7)).final() == 0  # the same command resumes
    assert [c["out"] for c in calls[3:]] == [f"host-{m}-{k}" for m, k in ORDER[2:]]  # finished runs were not rerun; the crashed one reruns whole
    assert calls[3]["live"] == 400 - 3 * 7  # budget after the crashed run's credits
    assert loop.ledger_used(lp.run_dir) == 7 * 7  # 6 runs + the crashed attempt
    assert len(list((lp.run_dir / "final").glob("ledger-carry-host-gemma4-e2b-base-*.jsonl"))) == 1
    assert final_loop(env, loop.StubBackend).state["final"]["steps"]["host-gemma4-e2b-base"]["credits"] == 14  # carry + rerun


def test_summary_and_frontier_patch_contents_including_a_candidate_without_metrics(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    lp.state["iterations"].append({
        "n": 8, "phase": "main", "dir": "candidates/08-no-metrics", "name": "no-metrics", "hypothesis": "gate 3 died", "gates": {"1": [], "3": ["x"]},
        "reject": {"gate": "3", "problems": ["testDebugUnitTest/lintDebug failed (see gate3.log)"]}, "incumbent": 1, "incumbent_score": 1.0,
        "score": None, "delta": None, "promoted": False, "tavily_credits": 0, "judge_calls": 0, "wall_seconds": 1.0, "eval_dir": None})
    lp.save()
    cand = lp.run_dir / "candidates/01-stub-1"
    (cand / "report.md").write_text("# Candidate 1: stub-1\n\n- hypothesis: the stub mechanism | with a pipe\n")
    assert final_loop(env, backend_cls([], credits=2)).final("approved") == 0
    rep = env["repo"] / "app/build/reports/harness-loop/r1"
    assert (rep / "frontier.patch").read_bytes() == (cand / "patch.diff").read_bytes()
    s = (rep / "summary.md").read_text()
    for needle in (
        "## Dev frontier curve", "| 1 | stub-1 |", "| 8 | no-metrics | gate 3 died | rejected at gate 3: testDebugUnitTest/lintDebug failed", "| n/a | n/a | no |",
        "the stub mechanism / with a pipe", "## Promoted mechanisms", "- candidate 1 `stub-1`: dev delta",
        "### gemma4-e4b (held-out)", "### gemma4-e2b (transfer)", "### qwen3 (transfer)", "objective score", "pooled", "all-pass", "mean weighted tokens",
        "mean model calls", "max model calls", "Tavily live calls", "| valid | True | True | |", "| backend | gpu | gpu | |",
        "## Device (emulator-5590) held-out runs", "## Regression suites", "## Base reinstall", "| harness failures | 0 | 0 | 0 |",
        "- used before `final`: 0", "- total after `final`: 12", "- cap for `final`: 400", "- budget note: approved", "- host-gemma4-e4b-base: 2",
        "- total:",
    ):
        assert needle in s, needle


def test_frontier_is_the_base_refuses(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    fr = lp.frontier()
    fr["entries"] = fr["entries"][:1]
    loop.write_json(lp.run_dir / "frontier.json", fr)
    with pytest.raises(SystemExit, match="nothing to compare"):
        final_loop(env, backend_cls([])).final()


def test_real_backend_builds_the_dev_command_unchanged_and_the_heldout_command(env, monkeypatch):
    seen = []
    monkeypatch.setattr(loop, "run_group", lambda cmd, cwd, e, timeout, out, err=None: (seen.append(cmd), (0, False))[1])
    cfg = {"models": {"search": "gemma4-e4b"}, "backend": "gpu"}
    b = loop.Backend(cfg, env["data"], env["data"] / "runs/r1")
    out = env["tmp"] / "out"
    b.evaluate(env["repo"], out, 0, 60)
    b.evaluate(env["repo"], out, 7, 60, split="heldout", model="qwen3", backend="cpu", judge_cache=env["data"] / "heldout/judge-cache")

    def opts(cmd):
        return {cmd[i]: cmd[i + 1] for i in range(2, len(cmd) - 1) if cmd[i].startswith("--")}

    dev, held = opts(seen[0]), opts(seen[1])
    assert dev == {"--worktree": str(env["repo"]), "--split": "dev", "--model": "gemma4-e4b", "--out": str(out), "--judge-cache": str(env["data"] / "dev/judge-cache"),
                   "--data-root": str(env["data"]), "--replay-overlay": str(env["data"] / "runs/r1/overlay"), "--backend": "gpu"}
    assert "--live-budget" not in seen[0]
    assert held["--split"] == "heldout" and held["--model"] == "qwen3" and held["--backend"] == "cpu" and held["--live-budget"] == "7"
    assert held["--judge-cache"] == str(env["data"] / "heldout/judge-cache") and held["--replay-overlay"] == str(env["data"] / "runs/r1/overlay")


# ---- D9a2: D9a1 fixes and the emulator-5590 steps ----


def test_estimate_skips_the_source_n_follow_up_turn_and_runner_failure_counts_harness_failures():
    ok = {"valid": True, "invalid_reasons": [], "rows": [{"id": f"r{i}", "infra": None} for i in range(4)]}
    assert loop.runner_failure(0, ok) is None
    one = {**ok, "rows": [{**r, "harness_failure": i < 1} for i, r in enumerate(ok["rows"])]}
    assert loop.runner_failure(0, one) is None  # 1 of 4
    half = {**ok, "rows": [{**r, "harness_failure": i < 2} for i, r in enumerate(ok["rows"])]}
    assert loop.runner_failure(0, half) == "2/4 rows are harness failures"  # at least half
    assert loop.runner_failure(1, {**ok, "rows": [{"id": "z", "infra": None, "harness_failure": True}]})


def test_a_model_whose_engine_fails_on_half_the_rows_reruns_on_cpu(env):
    heldout(env, 2)
    at_main_complete(env)
    calls = []
    cls = backend_cls(calls)
    orig = cls.evaluate

    def evaluate(self, worktree, out, live, timeout, split="dev", model=None, backend=None, judge_cache=None, device=None):
        rc = orig(self, worktree, out, live, timeout, split, model, backend, judge_cache, device)
        if model == "qwen3" and backend == "gpu":
            m = loop.read_json(out / "metrics.json")
            m["rows"] = [{**r, "harness_failure": True} for r in m["rows"]]
            loop.write_json(out / "metrics.json", m)
        return rc

    cls.evaluate = evaluate
    assert final_loop(env, cls).final() == 0
    assert [(c["out"], c["backend"]) for c in calls if c["model"] == "qwen3"] == [("host-qwen3-base", "gpu"), ("host-qwen3-base", "cpu"), ("host-qwen3-frontier", "cpu")]
    assert "harness failures" in final_loop(env, loop.StubBackend).state["final"]["gpu_failures"][0]["reason"]


def test_real_estimate_on_the_heldout_shape_is_69_turns_690(env):
    heldout(env, web=49, news=12, srcn=8)  # the held-out mix: 49 WEB, 12 NEWS, 8 web SOURCE_N tasks (first turn only)
    assert loop.tavily_estimate(env["data"] / "heldout/tasks.jsonl") == {"tasks": 69, "turns": 69, "estimate": 690}


DEVICE_ORDER = ["device-precheck", "device-e4b-base", "device-e4b-frontier", "device-frontier-tests", "device-base-reinstall"]


def run_final(env, **kw):
    calls, events = [], []
    cls = backend_cls(calls, events=events, **kw)
    return final_loop(env, cls).final(), calls, events


def kinds(events, *names):
    return [e for e in events if e[0] in names]


def test_device_steps_run_in_order_between_the_host_runs_and_the_summary_and_are_skipped_on_resume(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    seen = []
    cls = backend_cls([], events=(events := []))
    assert final_loop(env, cls, hook=seen.append).final() == 0
    assert seen == [f"host-{m}-{k}" for m, k in ORDER] + DEVICE_ORDER + ["summary"]
    wt = {k: lp.final_worktree(k).name for k in ("base", "frontier")}
    # device evals: replay-only, E4B, no .env; then the frontier test build (keyed) + install; then the base build (keyed) + install
    assert [e[:3] for e in kinds(events, "eval")] == [("eval", wt["base"], "emulator-5590"), ("eval", wt["frontier"], "emulator-5590")]
    assert all(e[3] == 0 and e[4] is False for e in kinds(events, "eval"))
    assert [(e[0], e[1]) for e in events if e[0] in ("build", "install")] == [("build", wt["frontier"]), ("install", wt["frontier"]), ("build", wt["base"]), ("install", wt["base"])]
    assert [e[1:] for e in kinds(events, "test")] == [
        ("ModelMatrixTest", {"modelMatrix": "true", "models": "Gemma4E4B"}), ("AttachmentModelSmokeTest", {"attachmentModelSmoke": "true"}), ("MemoryQualityTest", {"memoryQuality": "true"})]
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert fin["steps"]["device-e4b-base"]["out"] == "final/device-e4b-base" and fin["steps"]["device-e4b-base"]["device"] == "emulator-5590"
    assert fin["steps"]["device-e4b-base"]["live_budget"] == 0 and fin["device_dirty"] is False
    # a crash in the middle of the device steps: resume skips what was saved
    lp2 = stub_loop(env)
    st = lp2.state
    for n in ("device-frontier-tests", "device-base-reinstall", "summary"):
        del st["final"]["steps"][n]
    st["final"]["device_dirty"] = True
    st["status"] = "final_running"
    lp2.save()
    seen.clear()
    events.clear()
    assert final_loop(env, backend_cls([], events=events), hook=seen.append).final() == 0
    assert seen == ["device-precheck", "device-frontier-tests", "device-base-reinstall", "summary"] and not kinds(events, "eval")
    assert events[0] == ("state",)


def test_device_precheck_stops_with_a_clear_reason_keeps_host_results_and_resumes(env):
    heldout(env, 2)
    at_main_complete(env)
    state = {"v": "offline"}
    rc, calls, events = run_final(env, dev={"state": lambda: state["v"]})
    assert rc == 2 and len(calls) == 6
    st = final_loop(env, loop.StubBackend).state
    assert st["status"] == "final_running" and "emulator-5590 is not available" in st["final"]["stop_reason"] and "offline" in st["final"]["stop_reason"]
    assert sorted(st["final"]["steps"]) == sorted(f"host-{m}-{k}" for m, k in ORDER)  # host results kept
    assert not kinds(events, "build", "install", "eval", "test")  # nothing touched the emulator
    state["v"] = "device"
    rc, calls2, events = run_final(env, dev={"state": lambda: state["v"]})
    assert rc == 0 and not calls2  # no host rerun
    assert final_loop(env, loop.StubBackend).state["status"] == "final_complete"


def env_files(lp):
    return [(lp.final_worktree(k) / ".env").exists() for k in ("base", "frontier")]


def test_env_is_in_a_worktree_only_during_the_two_keyed_builds_as_the_same_bytes(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    rc, calls, events = run_final(env)
    assert rc == 0
    builds = kinds(events, "build")
    assert [b[1] for b in builds] == [lp.final_worktree("frontier").name, lp.final_worktree("base").name]
    assert all(b[2] == FAKE_ENV for b in builds)  # present during the build, byte-identical
    assert env_files(lp) == [False, False]
    assert all(e[4] is False for e in kinds(events, "eval"))  # the held-out device builds are keyless
    assert "FAKE_TEST_KEY" not in "".join((lp.run_dir / "state.json").read_text() + (env["repo"] / "app/build/reports/harness-loop/r1/summary.md").read_text())


def test_env_is_deleted_after_a_failed_keyed_build_and_leftovers_are_removed_at_start(env):
    heldout(env, 2)
    lp = at_main_complete(env)

    def boom(wt):
        raise RuntimeError("gradle failed")

    rc, calls, events = run_final(env, dev={"build": boom})
    assert rc == 2 and env_files(lp) == [False, False]
    assert "frontier build with the keyed .env failed" in final_loop(env, loop.StubBackend).state["final"]["stop_reason"]
    # a crash left .env files behind: the next `final` removes them before anything else
    for k in ("base", "frontier"):
        (lp.final_worktree(k) / ".env").write_bytes(b"left over")
    seen = []

    def check(step):
        seen.append(env_files(lp))

    rc = final_loop(env, backend_cls([], events=[], dev={"state": lambda: "offline"}), hook=check).final()
    assert rc == 2 and env_files(lp) == [False, False]


def test_a_missing_main_env_stops_the_keyed_build_without_creating_one(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    (env["repo"] / ".env").unlink()
    rc, calls, events = run_final(env)
    assert rc == 2 and "has no .env" in final_loop(env, loop.StubBackend).state["final"]["stop_reason"] and env_files(lp) == [False, False]
    assert not kinds(events, "build")


def test_base_reinstall_still_runs_after_a_frontier_test_build_failure_and_a_device_eval_failure(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    # the frontier test build fails after the device evals installed their builds
    def build(wt):
        if wt.name == lp.final_worktree("frontier").name:
            raise RuntimeError("gradle failed")

    rc, calls, events = run_final(env, dev={"build": build})
    assert rc == 2
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert fin["steps"]["device-base-reinstall"]["match"] is True and fin["device_dirty"] is False
    assert [(e[0], e[1]) for e in events if e[0] in ("build", "install")][-2:] == [("build", lp.final_worktree("base").name), ("install", lp.final_worktree("base").name)]
    assert env_files(lp) == [False, False]
    # a plain re-run (build fixed) ends with the base reinstall done, in the right place
    seen = []
    rc = final_loop(env, backend_cls([], events=(ev := [])), hook=seen.append).final()
    assert rc == 0 and seen == ["device-precheck", "device-frontier-tests", "device-base-reinstall", "summary"]
    assert kinds(ev, "install")[-1][1] == lp.final_worktree("base").name


def test_base_reinstall_after_a_crash_in_a_device_eval_and_a_frontier_test(env):
    heldout(env, 2)
    lp = at_main_complete(env)

    class Boom(Exception):
        pass

    def bad_eval(call):
        if call["wt"].endswith("frontier"):
            raise Boom("evaluate crashed")
        return 0

    rc = None
    with pytest.raises(Boom):
        run_final(env, dev={"eval": bad_eval})
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert fin["steps"]["device-base-reinstall"]["match"] and fin["device_dirty"] is False  # the base came back before the exception left `final`
    assert sorted(n for n in fin["steps"] if n.startswith("device-")) == ["device-base-reinstall", "device-e4b-base", "device-precheck"]

    def cat_boom(rel):
        raise Boom("adb broke")

    seq = {"n": 0}

    def ls(rel):  # model-matrix: empty before the first test, one new run dir after it
        if rel == "files/model-matrix":
            seq["n"] += 1
            return [] if seq["n"] == 1 else ["1"]
        return ["x.json"] if rel == "files/model-matrix/1" else []

    with pytest.raises(Boom):
        run_final(env, dev={"ls": ls, "cat": cat_boom})  # a failing report pull in the frontier tests
    fin = final_loop(env, loop.StubBackend).state["final"]
    assert fin["steps"]["device-base-reinstall"]["match"] and fin["device_dirty"] is False


def test_a_failing_test_is_recorded_not_a_stop_and_reports_are_pulled(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    files = {"files/model-matrix": ["100", "200"], "files/model-matrix/200": ["Gemma4E4B.json", "../evil"], "files/memory-quality": ["300"], "files/memory-quality/300": ["report.json", "report.md"]}

    def tests(cls):
        return (1, "FAILURES!!!\nTests run: 1,  Failures: 1\n") if cls.endswith("AttachmentModelSmokeTest") else (0, "INSTRUMENTATION_STATUS: x\nOK (1 test)\n")

    # the model-matrix dir already had run 100 before the test; run 200 is new
    rc, calls, events = run_final(env, dev={"tests": tests, "ls": lambda r: files.get(r, []), "cat": lambda r: f"data of {r}".encode()})
    assert rc == 0
    t = final_loop(env, loop.StubBackend).state["final"]["steps"]["device-frontier-tests"]["tests"]
    assert (t["ModelMatrixTest"]["passed"], t["AttachmentModelSmokeTest"]["passed"], t["MemoryQualityTest"]["passed"]) == (True, False, True)
    assert t["AttachmentModelSmokeTest"]["key_line"] == "FAILURES!!!"
    dest = lp.run_dir / "final/device-tests"
    assert (dest / "AttachmentModelSmokeTest.txt").read_text().startswith("FAILURES!!!")
    # `before` listing includes 100 and 200 here (same fake listing), so nothing is new: only an unsafe-name-free set is pulled
    assert t["ModelMatrixTest"]["reports"] == [] and t["MemoryQualityTest"]["reports"] == []


def test_new_report_dirs_are_pulled_with_validated_names(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    calls = {"n": 0}

    def ls(rel):
        if rel == "files/model-matrix":
            calls["n"] += 1
            return ["100"] if calls["n"] == 1 else ["100", "200", "..x/y"]
        return {"files/model-matrix/200": ["Gemma4E4B.json"], "files/memory-quality": [], }.get(rel, [])

    rc, _, _ = run_final(env, dev={"ls": ls, "cat": lambda r: b"{}"})
    assert rc == 0
    t = final_loop(env, loop.StubBackend).state["final"]["steps"]["device-frontier-tests"]["tests"]
    assert t["ModelMatrixTest"]["reports"] == ["final/device-tests/model-matrix/200/Gemma4E4B.json"]
    assert (lp.run_dir / "final/device-tests/model-matrix/200/Gemma4E4B.json").read_bytes() == b"{}"
    assert not (lp.run_dir / "final/device-tests/model-matrix/..x").exists()


def test_base_reinstall_hash_match_and_mismatch(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    rc, _, events = run_final(env)
    res = final_loop(env, loop.StubBackend).state["final"]["steps"]["device-base-reinstall"]
    built = loop.file_sha(lp.final_worktree("base") / loop.eval_device.APK)
    assert rc == 0 and res["match"] and res["built_sha256"] == res["installed_sha256"] == built


def test_a_hash_mismatch_is_a_stop_and_rerun_retries_the_reinstall(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    rc, _, events = run_final(env, dev={"installed": lambda s: "f" * 64})
    assert rc == 2
    st = final_loop(env, loop.StubBackend).state
    assert st["status"] == "final_running" and "hash mismatch" in st["final"]["stop_reason"] and "device-base-reinstall" not in st["final"]["steps"]
    assert st["final"]["base_reinstall_mismatch"]["installed_sha256"] == "f" * 64 and st["final"]["base_reinstall_mismatch"]["built_sha256"]
    assert [e[1] for e in kinds(events, "install")] == [lp.final_worktree("frontier").name, lp.final_worktree("base").name]  # one base attempt: recovery does not repeat it
    rc, _, _ = run_final(env)
    assert rc == 0 and final_loop(env, loop.StubBackend).state["final"]["steps"]["device-base-reinstall"]["match"]


def test_summary_has_the_device_comparison_regression_suites_and_reinstall_check(env):
    heldout(env, 2)
    lp = at_main_complete(env)

    def ev(call):
        return 0

    n = {"mm": 0}

    def ls(r):
        if r == "files/model-matrix":
            n["mm"] += 1
            return [] if n["mm"] == 1 else ["9"]  # the test created run 9
        return ["Gemma4E4B.json"] if r == "files/model-matrix/9" else []

    rc, _, _ = run_final(env, dev={"tests": lambda c: (1, "FAILURES!!!\n") if c.endswith("MemoryQualityTest") else (0, "OK (1 test)\n"), "ls": ls, "cat": lambda r: b"x"})
    assert rc == 0
    s = (env["repo"] / "app/build/reports/harness-loop/r1/summary.md").read_text()
    dev = s[s.index("## Device (emulator-5590) held-out runs"):s.index("## Tavily credits")]
    for needle in ("| objective score |", "| pooled |", "| all-pass |", "| mean weighted tokens |", "| mean model calls |", "| max model calls |", "| harness failures | 0 | 0 | 0 |",
                   "| valid | True | True | |", "| invalid reasons |", "| backend | emulator-5590 | emulator-5590 | |",
                   "- ModelMatrixTest: PASS", "- AttachmentModelSmokeTest: PASS", "- MemoryQualityTest: FAIL", "`OK (1 test)`", "`FAILURES!!!`", "final/device-tests/model-matrix/9/Gemma4E4B.json",
                   "outside the run ledger", "## Base reinstall", "- built `app-debug.apk` SHA-256", "- installed `base.apk` SHA-256", "- match: True"):
        assert needle in dev, needle
    assert "device steps add to it" in s and "- device-frontier-tests:" in s


def test_final_table_has_harness_failures_for_host_runs(env):
    heldout(env, 2)
    lp = at_main_complete(env)
    assert final_loop(env, backend_cls([])).final() == 0
    st = final_loop(env, loop.StubBackend)
    out = lp.run_dir / "final/host-gemma4-e4b-frontier/metrics.json"
    m = loop.read_json(out)
    m["rows"][0]["harness_failure"] = True
    loop.write_json(out, m)
    assert st.final_metrics(st.state["final"]["steps"]["host-gemma4-e4b-frontier"])["harness_failures"] == 1
    assert st.final_metrics(st.state["final"]["steps"]["host-gemma4-e4b-base"])["harness_failures"] == 0


def test_real_backend_device_evaluate_command_has_device_and_no_backend_flag(env, monkeypatch):
    seen = []
    monkeypatch.setattr(loop, "run_group", lambda cmd, cwd, e, timeout, out, err=None: (seen.append(cmd), (0, False))[1])
    b = loop.Backend({"models": {"search": "gemma4-e4b"}, "backend": "gpu"}, env["data"], env["data"] / "runs/r1")
    b.evaluate(env["repo"], env["tmp"] / "o", 0, 60, split="heldout", model="gemma4-e4b", judge_cache=env["data"] / "heldout/judge-cache", device="emulator-5590")
    c = seen[0]
    assert c[c.index("--device") + 1] == "emulator-5590" and "--backend" not in c and "--live-budget" not in c and c[c.index("--model") + 1] == "gemma4-e4b"
