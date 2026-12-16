import json
from pathlib import Path

import pytest

import evaluate
from conftest import make_task, make_trace


def args(tmp_path, *extra):
    return evaluate.parse_args(
        [
            "--worktree",
            str(tmp_path),
            "--split",
            "dev",
            "--model",
            "gemma4-e4b",
            "--out",
            str(tmp_path / "out"),
            *extra,
        ]
    )


def test_cli_contract_and_restrictions(tmp_path):
    a = args(
        tmp_path,
        "--tasks",
        "a,b",
        "--live-budget",
        "3",
        "--backend",
        "cpu",
        "--replay-overlay",
        str(tmp_path / "ov"),
    )
    assert (
        a.tasks == "a,b"
        and a.live_budget == 3
        and a.backend == "cpu"
        and a.judge_cache is None
    )
    for bad in (
        ["--device", "emulator-5558"],
        ["--device", "emulator-5590", "--live-budget", "1"],
        ["--device", "emulator-5590", "--harness", "vanilla"],
    ):
        with pytest.raises(SystemExit):
            args(tmp_path, *bad)
    with pytest.raises(SystemExit):
        evaluate.parse_args(
            [
                "--worktree",
                "w",
                "--split",
                "heldout",
                "--model",
                "qwen3",
                "--tasks",
                "x",
                "--out",
                "o",
            ]
        )


@pytest.mark.parametrize("model", list(evaluate.MODELS))
def test_device_accepts_mapped_models(tmp_path, model):
    a = args(tmp_path, "--model", model, "--device", "emulator-5590")
    assert a.model == model and a.device == "emulator-5590"


def test_device_forwards_selected_model(tmp_path, monkeypatch):
    import device
    from types import SimpleNamespace

    seen = []

    def adb(*cmd, **kw):
        seen.append(cmd)
        return "device" if cmd == ("get-state",) else "OK (1 test)"

    monkeypatch.setattr(device, "adb", adb)
    monkeypatch.setattr(device, "build", lambda *a: None)
    monkeypatch.setattr(device, "install", lambda *a: None)
    monkeypatch.setattr(device, "push_split", lambda *a: None)
    a = SimpleNamespace(
        worktree=tmp_path, replay_overlay=None, out=tmp_path, model="qwen3"
    )
    assert device.run_device(a, tmp_path, []) == 0
    cmd = next(c for c in seen if "instrument" in c)
    assert ("-e", "model", "Qwen3_1_7B") in [
        cmd[i : i + 3] for i in range(len(cmd) - 2)
    ]


def test_host_command_forwards_properties_and_never_the_key(tmp_path):
    a = args(tmp_path, "--live-budget", "5", "--replay-overlay", str(tmp_path / "ov"))
    cmd = evaluate.host_command(
        a, tmp_path / "dev", tmp_path / "m.litertlm", ["t1", "t2"]
    )
    joined = " ".join(cmd)
    assert "--rerun" in cmd and "--tests" in cmd and evaluate.HOST_TEST in cmd
    for want in (
        "-PevalLiveBudget=5",
        "-PevalTasks=t1,t2",
        f"-PevalOverlay={tmp_path / 'ov'}",
        "-PhostBackend=gpu",
        "-PevalHarness=current",
    ):
        assert want in joined
    assert "TAVILY" not in joined


def test_qwen25_host_command_uses_catalog_bundle(tmp_path, monkeypatch):
    from types import SimpleNamespace

    a = args(tmp_path, "--model", "qwen2.5", "--data-root", str(tmp_path))
    bundle = (
        tmp_path
        / "models/Qwen2_5_1_5B-Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm"
    )
    bundle.parent.mkdir()
    bundle.touch()
    a.out.mkdir()
    seen = []
    monkeypatch.setattr(
        evaluate.subprocess,
        "run",
        lambda cmd, **kw: seen.append(cmd) or SimpleNamespace(returncode=0),
    )
    assert evaluate.run_host(a, tmp_path / "dev", None)[0] == 0
    assert f"-PhostModelPath={bundle}" in seen[0]


def test_gradle_env_passes_key_only_when_given(monkeypatch):
    monkeypatch.setenv("TAVILY_API_KEY", "stale")
    assert "TAVILY_API_KEY" not in evaluate.gradle_env(None)
    assert evaluate.gradle_env("k")["TAVILY_API_KEY"] == "k"


def test_select_tasks():
    ts = [make_task(id="a"), make_task(id="b")]
    assert [t["id"] for t in evaluate.select_tasks(ts, "b")] == ["b"]
    assert evaluate.select_tasks(ts, None) == ts
    with pytest.raises(SystemExit):
        evaluate.select_tasks(ts, "zzz")


def _setup(tmp_path, traces):
    data = tmp_path / "data"
    (data / "dev").mkdir(parents=True)
    tasks = [make_task(id="t1"), make_task(id="t2")]
    (data / "dev" / "tasks.jsonl").write_text(
        "\n".join(json.dumps(t) for t in tasks) + "\n"
    )
    out = tmp_path / "out"
    (out / "traces").mkdir(parents=True)
    for tid, tr in traces.items():
        (out / "traces" / f"{tid}.json").write_text(json.dumps(tr))
    a = evaluate.parse_args(
        [
            "--worktree",
            str(tmp_path),
            "--split",
            "dev",
            "--model",
            "gemma4-e4b",
            "--out",
            str(out),
            "--data-root",
            str(data),
            "--manifest",
            str(tmp_path / "none.json"),
        ]
    )
    return a, tasks, data / "dev"


def test_finalize_valid_run(tmp_path):
    a, tasks, split = _setup(tmp_path, {"t1": make_trace(), "t2": make_trace("Rome")})
    (a.out / "run.json").write_text(
        json.dumps({"tavily_live_calls": 0, "replay_misses": 0})
    )
    r = evaluate.finalize(a, tasks, 0, 0.0, split)
    assert (
        r["valid"] and r["tasks"] == 2 and r["pooled"] == 0.5 and r["all_pass"] == 0.5
    )
    assert json.loads((a.out / "metrics.json").read_text())["valid"] is True


def test_finalize_recovered_rerun_keeps_the_eval_valid_and_is_counted(tmp_path):
    a, tasks, split = _setup(
        tmp_path,
        {
            "t1": make_trace(failed_attempts=["IllegalStateException: boom"]),
            "t2": make_trace("Rome"),
        },
    )
    (a.out / "run.json").write_text(
        json.dumps({"tavily_live_calls": 0, "replay_misses": 0})
    )
    r = evaluate.finalize(a, tasks, 0, 0.0, split)
    assert (
        r["valid"]
        and r["infra_errors"] == 0
        and r["recovered_runtime_errors"] == 1
        and r["tasks"] == 2
    )


def test_finalize_all_attempts_failed_is_a_scored_failure_not_an_invalid_eval(tmp_path):
    bad = make_trace("", failed_attempts=["X: 1", "X: 2", "X: 3"])
    bad["turns"][0].update(status="FAILED", failure="X: 3")
    a, tasks, split = _setup(tmp_path, {"t1": bad, "t2": make_trace()})
    (a.out / "run.json").write_text(
        json.dumps({"tavily_live_calls": 0, "replay_misses": 0})
    )
    r = evaluate.finalize(a, tasks, 0, 0.0, split)
    assert r["valid"] and r["infra_errors"] == 0 and r["tasks"] == 2
    row = next(x for x in r["rows"] if x["id"] == "t1")
    assert row["harness_failure"] and not row["all_pass"] and r["all_pass"] == 0.5


def test_finalize_invalid_on_missing_trace_miss_exit_or_manifest(tmp_path):
    a, tasks, split = _setup(tmp_path, {"t1": make_trace()})
    (a.out / "run.json").write_text(json.dumps({"replay_misses": 2}))
    r = evaluate.finalize(a, tasks, 1, 0.0, split)
    assert not r["valid"] and r["infra_errors"] == 1
    assert {"runner exit 1", "1 infra errors", "2 replay misses"} <= set(
        r["invalid_reasons"]
    )
    a2, tasks2, split2 = _setup(
        tmp_path / "x", {"t1": make_trace(), "t2": make_trace()}
    )
    manifest = tmp_path / "x" / "manifest.json"
    manifest.write_text(json.dumps({"splits": {"dev": {"tasks.jsonl": "0" * 64}}}))
    a2.manifest = manifest
    assert (
        "manifest mismatch"
        in evaluate.finalize(a2, tasks2, 0, 0.0, split2)["invalid_reasons"]
    )


def test_paths_are_made_absolute_for_the_gradle_jvm(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    a = evaluate.parse_args(
        [
            "--worktree",
            ".",
            "--split",
            "dev",
            "--model",
            "qwen3",
            "--out",
            "o",
            "--replay-overlay",
            "ov",
        ]
    )
    assert (
        a.out.is_absolute()
        and a.worktree.is_absolute()
        and a.replay_overlay.is_absolute()
        and a.data_root.is_absolute()
    )
