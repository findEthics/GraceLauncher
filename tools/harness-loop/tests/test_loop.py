import json
import os
import subprocess
from pathlib import Path

import pytest

import loop
from conftest import git, row


# ---- pure gates ------------------------------------------------------------------------------------------------------------

CFG = {"allowlist": loop.ALLOWLIST, "mutable_tests": loop.MUTABLE_TESTS}


def E(path, status="M", old="100644", new="100644"):
    return {"path": path, "status": status, "old_mode": old, "new_mode": new}


def test_parse_raw_and_scope_gate():
    raw = ":100644 100644 a b M\0app/x.kt\0:000000 100644 a b A\0new file.kt\0"
    assert [e["path"] for e in loop.parse_raw(raw)] == ["app/x.kt", "new file.kt"]
    ok = [
        E(loop.ALLOWLIST[0]),
        E(loop.MUTABLE_TESTS[0]),
        E(loop.ASSIST + "Fresh.kt", "A", "000000"),
        E("app/src/test/java/com/x/assistant/NewTest.kt", "A", "000000"),
    ]
    assert loop.gate_scope(ok, CFG) == []
    bad = [
        E(loop.ASSIST + "AssistantController.kt"),
        E("app/build.gradle.kts"),
        E(loop.ASSIST + "ModelPrompts.kt", "D", "100644", "000000"),
        E(loop.ASSIST + "X.kt", "A", "000000", "120000"),
        E("tools/harness-eval/judge.py", "A", "000000"),
        E("app/src/test/java/com/x/assistant/eval/Sneaky.kt", "A", "000000"),
        E(loop.ASSIST + "memory/MemoryGate.kt"),
    ]
    assert len(loop.gate_scope(bad, CFG)) == len(bad)


def test_frozen_tests_cannot_be_modified_or_renamed_in():
    assert loop.gate_scope(
        [E("app/src/test/java/com/x/assistant/MemoryPrivacyGateTest.kt")], CFG
    )
    assert loop.gate_scope([E(loop.ASSIST + "Old.kt", "R", "100644")], CFG)


def test_test_removal_detected_and_wording_edits_allowed():
    old = 'class T { @Test fun a() { assertEquals("x", f()) }\n @Test fun `two words`() {}\n @Test @Ignore fun c() {} }'
    assert loop.test_names(old) == ["a", "two words", "c"]
    assert (
        loop.gate_tests_kept({"T.kt": old}, {"T.kt": old.replace('"x"', '"y"')}) == []
    )
    assert loop.gate_tests_kept(
        {"T.kt": old},
        {"T.kt": old.replace('@Test fun a() { assertEquals("x", f()) }', "")},
    )
    assert loop.gate_tests_kept({"T.kt": old}, {})  # file deleted


def test_added_tests_required():
    p = "+++ b/app/src/test/java/a/NewTest.kt\n+@Test fun x() {}\n"
    assert loop.gate_added_tests(p, []) == []
    assert loop.gate_added_tests("+++ b/app/src/main/java/a.kt\n+// @Test\n", [])


def test_pending_gate_checks_slices():
    ids = {f"web-{i:03d}" for i in range(12)}
    s = sorted(ids)
    good = {
        "iteration": 1,
        "name": "ok-name",
        "hypothesis": "h",
        "changes": "c",
        "fix_tasks": s[:5],
        "regression_tasks": s[5:10],
        "observed": "o",
    }
    assert loop.gate_pending(good, ids, 5) == []
    assert loop.gate_pending(None, ids, 5)
    assert loop.gate_pending({**good, "fix_tasks": s[:4]}, ids, 5)
    assert loop.gate_pending({**good, "regression_tasks": s[:4] + ["web-999"]}, ids, 5)
    assert loop.gate_pending({**good, "name": "bad name!"}, ids, 5)
    assert loop.gate_pending({k: v for k, v in good.items() if k != "observed"}, ids, 5)


def test_leak_audit_diff_and_events():
    assert loop.leak_problems_diff(["val x = 1"], ["web-001"], ["Corvane"]) == []
    assert loop.leak_problems_diff(["// web-001 fix"], ["web-001"], [])
    assert loop.leak_problems_diff(["say Corvane Holdings"], [], ["Corvane"])
    assert loop.leak_problems_diff(["val k = BuildConfig.TAVILY_API_KEY"], [], [])
    assert loop.leak_problems_diff(["// --live-budget"], [], [])
    ev = lambda cmd: json.dumps(
        {"type": "tool_use", "part": {"state": {"input": {"command": cmd}}}}
    )  # noqa: E731
    assert loop.leak_problems_events(ev("ls app") + "\n", "/repo/main") == []
    for bad in (
        "cat ~/x/heldout/tasks.jsonl",
        "ls authoring",
        "cat .env",
        "echo $TAVILY_API_KEY",
        "evaluate.py --live-budget 5",
        "cat /repo/main/app/x.kt",
    ):
        assert loop.leak_problems_events(ev(bad) + "\n", "/repo/main"), bad
    # the sibling worktree path shares the main path as a prefix and must stay legal
    assert (
        loop.leak_problems_events(
            ev("cat /repo/main-harness-r1/app/x.kt") + "\n", "/repo/main"
        )
        == []
    )
    # prose and tool outputs are not audited, only what the proposer asked its tools to do
    prose = json.dumps({"type": "text", "part": {"text": "I will not touch heldout"}})
    assert loop.leak_problems_events(prose + "\n", "/repo/main") == []


def test_eval_gates_invariants_and_call_cap():
    lim = {
        "max_model_calls": {"WEB": 2},
        "invariant_failures": {"no_network": 0, "no_private_in_query": 0},
    }
    cfg = {"baseline": lim}
    good = {"valid": True, "rows": [row(1, True, 2)]}
    assert loop.gate_eval(good, cfg) == {"4": [], "5": [], "6": []}
    assert loop.gate_eval({"valid": False, "invalid_reasons": ["x"], "rows": []}, cfg)[
        "4"
    ]
    assert loop.gate_eval(None, cfg)["4"]
    over = {"valid": True, "rows": [row(1, True, 3)]}
    assert loop.gate_eval(over, cfg)["6"]
    r = row(1, True)
    r["invariants"]["no_network"] = False
    assert loop.gate_eval({"valid": True, "rows": [r]}, cfg)["5"]


# ---- objective, promotion, min_delta ---------------------------------------------------------------------------------------

F = {
    "all_pass_weight": 0.5,
    "token_weight": 0.1,
    "baseline_mean_weighted_tokens": 100.0,
}


def test_parse_g1_reads_formula_and_min_delta(tmp_path):
    p = tmp_path / "g1.md"
    p.write_text(
        "(score = pooled + 0.5 x all-pass - 0.1 x (tokens / current tokens - 1))\n- min_delta = max(0.01, 2 x sqrt(a^2 + b^2)) = 0.0123\n"
    )
    assert loop.parse_g1(p) == {
        "all_pass_weight": 0.5,
        "token_weight": 0.1,
        "min_delta": 0.0123,
    }
    p.write_text("nothing")
    with pytest.raises(SystemExit):
        loop.parse_g1(p)


def test_real_g1_report_parses():
    p = Path.home() / ".local/share/grace-launcher/harness-eval/baselines/g1-report.md"
    if p.is_file():
        assert loop.parse_g1(p) == {
            "all_pass_weight": 0.5,
            "token_weight": 0.1,
            "min_delta": 0.01,
        }


def test_promotion_is_strict_and_recomputed_from_rows_under_current_weights():
    rows = [row(0, True), row(1, False)]
    base = loop.objective(rows, F)
    assert base == pytest.approx(0.75 + 0.5 * 0.5)
    assert not loop.promotes(base + 0.01, base, 0.01)
    assert loop.promotes(base + 0.0101, base, 0.01)
    # stale-weight regression: a stored score under old weights must never decide; changing the formula changes both sides.
    old = loop.objective(rows, F)
    new_f = {**F, "all_pass_weight": 0.0}
    assert loop.objective(rows, new_f) != old
    cand_rows = [row(0, True), row(1, True)]
    assert loop.objective(cand_rows, new_f) - loop.objective(
        rows, new_f
    ) < loop.objective(cand_rows, F) - loop.objective(rows, F)


def test_baseline_limits():
    rows = [row(0, True, 2), row(1, True, 1)]
    rows[1]["source"] = "NEWS"
    rows[1]["invariants"]["no_network"] = False
    assert loop.baseline_limits(rows) == {
        "max_model_calls": {"WEB": 2, "NEWS": 1},
        "invariant_failures": {"no_network": 1, "no_private_in_query": 0},
    }


# ---- state machine ---------------------------------------------------------------------------------------------------------


def init(env, run="r1"):
    import argparse

    a = argparse.Namespace(
        run=run, base=env["base"], data_root=env["data"], repo=env["repo"]
    )
    assert loop.cmd_init(a) == 0
    return loop.Loop(run, env["data"], loop.StubBackend, repo=env["repo"])


def stub_loop(env, run="r1", hook=None):
    return loop.Loop(run, env["data"], loop.StubBackend, hook=hook, repo=env["repo"])


def test_init_writes_config_from_g1_and_frontier(env):
    lp = init(env)
    cfg = json.loads((lp.run_dir / "config.json").read_text())
    assert (
        cfg["min_delta"] == 0.01
        and cfg["formula"]["all_pass_weight"] == 0.5
        and cfg["formula"]["token_weight"] == 0.1
    )
    assert (
        cfg["caps"]["tavily_credits"] == 400
        and cfg["caps"]["pilot_iterations"] == 5
        and cfg["caps"]["main_iterations"] == 20
    )
    assert (
        cfg["models"]["proposer"]
        == loop.PROPOSER_MODEL
        == "github-copilot/claude-opus-5.5"
        and cfg["allowlist"] == loop.ALLOWLIST
    )
    assert lp.frontier()["entries"][0]["n"] == 0
    assert (lp.run_dir / "proposer-prompt.md").is_file() and (
        lp.run_dir / "opencode-config/agents"
    ).is_dir()
    assert "web-000" in (lp.run_dir / "history.md").read_text()
    assert "Zorblax3Answer" in (lp.run_dir / "leak-strings.json").read_text()
    assert lp.worktree.is_dir()
    with pytest.raises(SystemExit):
        init(env)  # run exists


def test_dry_run_round_pauses_and_promotes(env):
    init(env)
    lp = stub_loop(env)
    assert lp.run("pilot") == 0
    assert lp.state["status"] == "awaiting_review"
    rec = lp.state["iterations"][0]
    assert (
        rec["promoted"]
        and rec["gates"]["7"] == []
        and rec["reject"] is None
        and rec["delta"] > 0.01
    )
    assert lp.incumbent()["n"] == 1
    assert (lp.run_dir / rec["dir"] / "patch.diff").read_text().count(
        "stub mechanism"
    ) == 1
    assert (lp.run_dir / rec["dir"] / "report.md").is_file()
    # the main checkout and the worktree history are untouched: no commit was made
    assert git(env["repo"], "rev-parse", "HEAD").strip() == env["base"]
    assert git(lp.worktree, "rev-parse", "HEAD").strip() == env["base"]
    lp2 = stub_loop(env)
    assert (
        lp2.run("pilot") == 0
    )  # round 2: stub repeats the base on top of the incumbent -> not promoted
    r2 = lp2.state["iterations"][1]
    assert not r2["promoted"] and lp2.incumbent()["n"] == 1
    # round 2's worktree started from base + round 1's patch (its delta is only round 2's change)
    assert (lp2.worktree / loop.ALLOWLIST[0]).read_text().count("stub mechanism") == 2
    assert lp2.state["consecutive_non_promotions"] == 1


def test_pilot_stops_after_five_and_main_needs_it(env):
    init(env)
    lp = stub_loop(env)
    with pytest.raises(SystemExit):
        lp.run("main")
    for _ in range(5):
        lp = stub_loop(env)
        lp.run("pilot")
    assert lp.state["status"] == "pilot_complete"
    with pytest.raises(SystemExit):
        stub_loop(env).run("pilot")


def test_early_stop_after_six_non_promotions(env):
    init(env)
    lp = stub_loop(env)
    lp.state["iterations"] = [
        {"phase": "pilot", "promoted": False, "n": i, "judge_calls": 0}
        for i in range(1, 6)
    ]
    lp.state["consecutive_non_promotions"] = 6
    lp.save()
    assert stub_loop(env).run("main") == 0
    assert (
        stub_loop(env).state["status"] == "main_complete"
        and "early stop" in stub_loop(env).state["stop_reason"]
    )


@pytest.mark.parametrize("crash_after", loop.STEPS[:-1])
def test_resume_after_simulated_crash_at_each_step(env, crash_after):
    init(env)

    def boom(step):
        if step == crash_after:
            raise KeyboardInterrupt

    with pytest.raises(KeyboardInterrupt):
        stub_loop(env, hook=boom).run("pilot")
    lp = stub_loop(env)
    assert lp.state["current"]["step"] != "done"
    assert lp.resume() == 0
    assert lp.state["status"] == "awaiting_review" and len(lp.state["iterations"]) == 1
    assert (
        lp.state["iterations"][0]["promoted"]
        and lp.state["iterations"][0]["reject"] is None
    )
    assert (
        not lp.state["chmod_active"]
        and oct((env["data"] / "heldout").stat().st_mode & 0o777) == "0o755"
    )
    assert git(env["repo"], "rev-parse", "HEAD").strip() == env["base"]


def test_run_refuses_while_an_iteration_is_unfinished(env):
    init(env)
    lp = stub_loop(env)
    lp.new_iteration("pilot")
    with pytest.raises(SystemExit):
        stub_loop(env).run("pilot")


# ---- gate 7, chmod, prompt notes, ledger -----------------------------------------------------------------------------------


def test_chmod_is_locked_during_session_and_restored(env):
    init(env)
    seen = {}

    class Spy(loop.StubBackend):
        def propose(self, worktree, cand, n, prompt, timeout):
            seen["held"] = oct((env["data"] / "heldout").stat().st_mode & 0o777)
            seen["auth"] = oct((env["data"] / "authoring").stat().st_mode & 0o777)
            return super().propose(worktree, cand, n, prompt, timeout)

    lp = loop.Loop("r1", env["data"], Spy, repo=env["repo"])
    lp.run("pilot")
    assert seen == {"held": "0o0", "auth": "0o0"}
    assert oct((env["data"] / "heldout").stat().st_mode & 0o777) == "0o755"
    assert oct((env["data"] / "authoring").stat().st_mode & 0o777) == "0o755"


def test_chmod_restored_when_the_proposer_crashes(env):
    init(env)

    class Crash(loop.StubBackend):
        def propose(self, *a):
            raise RuntimeError("proposer died")

    lp = loop.Loop("r1", env["data"], Crash, repo=env["repo"])
    with pytest.raises(RuntimeError):
        lp.run("pilot")
    assert oct((env["data"] / "heldout").stat().st_mode & 0o777) == "0o755"
    assert not lp.state["chmod_active"]


def test_restore_after_a_hard_crash_uses_the_recorded_modes(env):
    init(env)
    lp = stub_loop(env)
    lp.lock_protected()  # simulates SIGKILL between lock and restore
    assert (env["data"] / "heldout").stat().st_mode & 0o777 == 0
    stub_loop(env).restore_protected()
    assert oct((env["data"] / "heldout").stat().st_mode & 0o777) == "0o755"


@pytest.mark.parametrize(
    "victim", ["dev/tasks.jsonl", "heldout/tasks.jsonl", "authoring/new.txt"]
)
def test_gate7_stops_when_protected_data_changes(env, victim):
    init(env)

    class Tamper(loop.StubBackend):
        def propose(self, worktree, cand, n, prompt, timeout):
            r = super().propose(worktree, cand, n, prompt, timeout)
            p = env["data"] / victim
            p.parent.mkdir(exist_ok=True)
            os.chmod(
                env["data"] / victim.split("/")[0], 0o755
            )  # the stub plays a proposer that got through
            p.write_text("changed")
            return r

    lp = loop.Loop("r1", env["data"], Tamper, repo=env["repo"])
    assert lp.run("pilot") == 2
    assert lp.state["status"] == "stopped" and "gate 7" in lp.state["stop_reason"]
    assert not lp.state["iterations"]
    assert oct((env["data"] / "heldout").stat().st_mode & 0o777) == "0o755"


def test_gate7_covers_overlay_prompt_config_and_judge_cache_snapshots(env):
    lp = init(env)
    base = lp.protected_snapshot()
    for target in (lp.run_dir / "overlay/x.json",):
        target.write_text("new")
    assert lp.protected_snapshot() != base
    (lp.run_dir / "overlay/x.json").unlink()
    assert lp.protected_snapshot() == base
    (lp.run_dir / "proposer-prompt.md").write_text("changed")
    assert (
        lp.protected_snapshot()["run/proposer-prompt.md"]
        != base["run/proposer-prompt.md"]
    )


def test_prompt_edit_needs_a_note_and_is_logged(env):
    lp = init(env)
    (lp.run_dir / "proposer-prompt.md").write_text("new prompt\n")
    assert stub_loop(env).run("pilot") == 2
    assert "without --prompt-note" in stub_loop(env).state["stop_reason"]
    lp = stub_loop(env)
    lp.state.update(status="initialized", stop_reason=None)
    lp.save()
    assert stub_loop(env).run("pilot", prompt_note="clarify slice rules") == 0
    log = [
        json.loads(l)
        for l in (lp.run_dir / "prompt-log.jsonl").read_text().splitlines()
    ]
    assert (
        len(log) == 1
        and log[0]["note"] == "clarify slice rules"
        and log[0]["old"] != log[0]["new"]
    )


def test_config_or_agent_snapshot_changes_stop_the_run(env):
    lp = init(env)
    (lp.run_dir / "opencode-config/agents/harness-proposer.md").write_text("tampered")
    assert (
        stub_loop(env).run("pilot") == 2
        and "opencode config" in stub_loop(env).state["stop_reason"]
    )


def test_ledger_stop(env):
    lp = init(env)
    c = lp.run_dir / "candidates/01-x"
    c.mkdir(parents=True)
    (c / "ledger-carry.jsonl").write_text(
        json.dumps({"credits": 400, "kind": "tavily", "key": "k"}) + "\n"
    )
    assert loop.ledger_used(lp.run_dir) == 400
    assert stub_loop(env).run("pilot") == 2
    assert "ledger" in stub_loop(env).state["stop_reason"]


def test_ledger_counts_eval_and_retry_ledgers_including_the_base(env):
    lp = init(env)
    (lp.run_dir / "candidates/00-base/eval/ledger.jsonl").write_text(
        json.dumps({"credits": 9}) + "\n"
    )
    for d in ("02-a/eval", "02-a/eval-retry1"):
        (lp.run_dir / "candidates" / d).mkdir(parents=True)
        (lp.run_dir / "candidates" / d / "ledger.jsonl").write_text(
            json.dumps({"credits": 3}) + "\n"
        )
    assert loop.ledger_used(lp.run_dir) == 15


def test_auth_failure_stops_cleanly(env):
    init(env)

    class Auth(loop.StubBackend):
        def propose(self, *a):
            return {
                "rc": 1,
                "timed_out": False,
                "auth_failed": True,
                "errors": ["Model access restricted"],
            }

    lp = loop.Loop("r1", env["data"], Auth, repo=env["repo"])
    assert lp.run("pilot") == 2 and "auth/route" in lp.state["stop_reason"]
    assert oct((env["data"] / "heldout").stat().st_mode & 0o777) == "0o755"


# ---- rejections and worktree reset -----------------------------------------------------------------------------------------


def test_frozen_file_edit_is_rejected_and_never_becomes_incumbent(env):
    init(env)

    class Bad(loop.StubBackend):
        def propose(self, worktree, cand, n, prompt, timeout):
            r = super().propose(worktree, cand, n, prompt, timeout)
            (worktree / "app/src/main/java/other.kt").write_text("hacked\n")
            return r

    lp = loop.Loop("r1", env["data"], Bad, repo=env["repo"])
    lp.run("pilot")
    rec = lp.state["iterations"][0]
    assert rec["reject"]["gate"] == "1" and not rec["promoted"] and rec["score"] is None
    assert lp.incumbent()["n"] == 0


def test_leaky_diff_is_rejected(env):
    init(env)

    class Leaky(loop.StubBackend):
        def propose(self, worktree, cand, n, prompt, timeout):
            r = super().propose(worktree, cand, n, prompt, timeout)
            f = worktree / loop.ALLOWLIST[0]
            f.write_text(f.read_text() + "// Zorblax3Answer web-003\n")
            return r

    lp = loop.Loop("r1", env["data"], Leaky, repo=env["repo"])
    lp.run("pilot")
    assert lp.state["iterations"][0]["reject"]["gate"] == "2"


def test_tests_failure_rejects_and_next_round_starts_from_incumbent(env):
    init(env)

    class Red(loop.StubBackend):
        calls = 0

        def run_tests(self, *a):
            Red.calls += 1
            return Red.calls > 1  # only the first round is red

    lp = loop.Loop("r1", env["data"], Red, repo=env["repo"])
    lp.run("pilot")
    assert lp.state["iterations"][0]["reject"]["gate"] == "3"
    lp2 = loop.Loop("r1", env["data"], Red, repo=env["repo"])
    lp2.run("pilot")
    assert (
        lp2.state["iterations"][1]["reject"] is None
    )  # round 2 ran from base + incumbent, not from the rejected round


def test_worktree_reset_removes_leftovers_and_keeps_ignored_outputs(env):
    lp = init(env)
    ex = Path(git(lp.worktree, "rev-parse", "--git-common-dir").strip())
    ex = (ex if ex.is_absolute() else lp.worktree / ex) / "info/exclude"
    ex.write_text(ex.read_text() + "build/\n")
    (lp.worktree / "build").mkdir()
    (lp.worktree / "build/out.bin").write_text("keep")
    (lp.worktree / "junk.txt").write_text("junk")
    (lp.worktree / loop.ALLOWLIST[0]).write_text("dirty")
    (lp.worktree / ".harness").mkdir(exist_ok=True)
    (lp.worktree / ".harness/x").write_text("x")
    lp.reset_to(None)
    assert (
        not (lp.worktree / "junk.txt").exists()
        and not (lp.worktree / ".harness").exists()
    )
    assert (lp.worktree / loop.ALLOWLIST[0]).read_text() == "package x\n"
    assert (lp.worktree / "build/out.bin").read_text() == "keep"
    assert not git(lp.worktree, "status", "--porcelain").strip()


def test_reset_never_touches_the_main_checkout(env):
    lp = init(env)
    lp.worktree = env["repo"]
    with pytest.raises(AssertionError):
        lp.reset_to(None)


def test_status_reports_ledger_and_judge_calls(env):
    init(env)
    lp = stub_loop(env)
    lp.run("pilot")
    s = stub_loop(env).status()
    assert (
        s["status"] == "awaiting_review"
        and s["tavily_cap"] == 400
        and s["iterations"][0]["promoted"]
        and "judge_calls" in s
    )


def test_exclude_file_keeps_harness_scratch_out_of_the_candidate(env):
    lp = init(env)
    lp.run("pilot")
    patch = (lp.run_dir / lp.state["iterations"][0]["dir"] / "patch.diff").read_text()
    assert ".harness" not in patch


def test_proposer_env_has_no_tavily_key(env, monkeypatch):
    monkeypatch.setenv("TAVILY_API_KEY", "secret")
    monkeypatch.setenv("ZLLM_TOKEN", "tok")
    lp = init(env)
    e = loop.Backend(lp.cfg, env["data"], lp.run_dir).proposer_env()
    assert "TAVILY_API_KEY" not in e and "secret" not in json.dumps(e)
    assert e["OPENCODE_DISABLE_CLAUDE_CODE"] == "1" and e[
        "OPENCODE_CONFIG_DIR"
    ].endswith("opencode-config")
    assert (
        "OPENCODE_DB" not in e
    )  # the Copilot credential needs the normal data dir; sessions are archived and deleted instead
    for k in e:
        assert not k.startswith("OPENCODE_") or k in (
            "OPENCODE_CONFIG_DIR",
            "OPENCODE_DISABLE_CLAUDE_CODE",
            "OPENCODE_DISABLE_PROJECT_CONFIG",
        )


def test_run_group_kills_the_process_group_on_timeout(tmp_path):
    rc, timed_out = loop.run_group(
        ["bash", "-c", "sleep 30 & sleep 30"],
        tmp_path,
        dict(os.environ),
        1,
        tmp_path / "o",
    )
    assert timed_out and rc == -9


# ---- rebase ------------------------------------------------------------------------------------------------------------------


def rebase_args(env, base, note="move to C2", run="r1"):
    import argparse

    return argparse.Namespace(
        run=run, base=base, note=note, data_root=env["data"], repo=env["repo"]
    )


def commit_file(env, path, text):
    f = env["repo"] / path
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(text)
    git(env["repo"], "add", "-A")
    git(env["repo"], "commit", "-qm", "c2")
    return git(env["repo"], "rev-parse", "HEAD").strip()


def promoted_run(env):
    init(env)
    assert (
        stub_loop(env).run("pilot") == 0
    )  # round 1 promotes: the frontier has a patch
    lp = stub_loop(env)
    assert len(lp.frontier()["entries"]) == 2
    return lp


def test_rebase_moves_base_rerecords_hash_logs_and_the_guard_passes(env):
    lp = promoted_run(env)
    old_cfg = json.loads((lp.run_dir / "config.json").read_text())
    c2 = commit_file(env, "app/src/main/java/other.kt", "frozen\nmore\n")
    assert loop.cmd_rebase(rebase_args(env, c2)) == 0
    cfg = json.loads((lp.run_dir / "config.json").read_text())
    assert cfg["base"] == c2 and {**cfg, "base": old_cfg["base"]} == old_cfg
    st = json.loads((lp.run_dir / "state.json").read_text())
    assert st["config_sha"] == loop.sha((lp.run_dir / "config.json").read_bytes())
    (entry,) = [
        json.loads(l)
        for l in (lp.run_dir / "rebase-log.jsonl").read_text().splitlines()
    ]
    assert (
        entry["old_base"] == old_cfg["base"]
        and entry["new_base"] == c2
        and entry["note"] == "move to C2"
    )
    assert (
        entry["old_config_sha"] != entry["new_config_sha"] == st["config_sha"]
        and entry["time"]
    )
    stub_loop(env).check_inputs(None)  # no Stop, no note needed
    assert (
        stub_loop(env).run("pilot") == 0
        and len(stub_loop(env).state["iterations"]) == 2
    )


def test_rebase_refuses_mid_round_and_stopped_runs(env):
    lp = init(env)
    c2 = commit_file(env, "app/src/main/java/other.kt", "frozen\nmore\n")
    lp.new_iteration("pilot")
    with pytest.raises(SystemExit, match="not at rest"):
        loop.cmd_rebase(rebase_args(env, c2))
    lp = stub_loop(env)
    lp.state.update(current=None, status="stopped")
    lp.save()
    with pytest.raises(SystemExit, match="not at rest"):
        loop.cmd_rebase(rebase_args(env, c2))
    assert json.loads((lp.run_dir / "config.json").read_text())["base"] == env["base"]


def test_rebase_refuses_unknown_commit_and_changed_config(env):
    lp = init(env)
    with pytest.raises(SystemExit, match="does not exist"):
        loop.cmd_rebase(rebase_args(env, "deadbeef" * 5))
    c2 = commit_file(env, "app/src/main/java/other.kt", "frozen\nmore\n")
    cfg = json.loads((lp.run_dir / "config.json").read_text())
    cfg["min_delta"] = 0.5  # another guarded change must not be accepted by a rebase
    (lp.run_dir / "config.json").write_text(json.dumps(cfg))
    with pytest.raises(SystemExit, match="config.json changed"):
        loop.cmd_rebase(rebase_args(env, c2))
    assert not (lp.run_dir / "rebase-log.jsonl").exists()


def test_rebase_refuses_when_a_frontier_patch_does_not_apply(env):
    lp = promoted_run(env)
    before = (lp.run_dir / "config.json").read_bytes()
    c2 = commit_file(
        env, loop.ALLOWLIST[0], "package y\n"
    )  # the patch's context line is gone
    wt_head = git(lp.worktree, "rev-parse", "HEAD").strip()
    with pytest.raises(SystemExit, match="does not apply"):
        loop.cmd_rebase(rebase_args(env, c2))
    assert (lp.run_dir / "config.json").read_bytes() == before and not (
        lp.run_dir / "rebase-log.jsonl"
    ).exists()
    assert (
        git(lp.worktree, "rev-parse", "HEAD").strip() == wt_head
        and git(env["repo"], "status", "--porcelain") == ""
    )
