import json
import shutil

import pytest

import loop
from test_final import at_main_complete, backend_cls, final_loop, heldout


def initialize(env, *args):
    assert (
        loop.main(
            [
                "init",
                "--run",
                "r1",
                "--base",
                env["base"],
                "--repo",
                str(env["repo"]),
                "--data-root",
                str(env["data"]),
                *args,
            ]
        )
        == 0
    )
    return loop.Loop("r1", env["data"], loop.StubBackend, repo=env["repo"])


@pytest.mark.parametrize("target", ["qwen3", "gemma4-e2b"])
def test_init_target_and_proposer_scope(env, target):
    lp = initialize(env, "--target-model", target)
    assert lp.cfg["models"]["search"] == target
    assert lp.state["target_model"] == lp.status()["target_model"] == target
    for path in ("proposer-prompt.md", "opencode-config/agents/harness-proposer.md"):
        text = (lp.run_dir / path).read_text()
        assert ("Qwen3" if target == "qwen3" else "Gemma 4 E2B") in text
        assert f"--model {target}" in text
        assert "only" in text and "shared" in text and "ModelPrompts.kt" in text
        if target == "qwen3":
            assert "Qwen-gated" in text and "never shared or Gemma" in text


def test_qwen25_is_not_a_loop_target(env):
    with pytest.raises(SystemExit) as exc:
        initialize(env, "--target-model", "qwen2.5")
    assert exc.value.code == 2
    assert loop.FINAL_MODELS == ("gemma4-e4b", "gemma4-e2b", "qwen3")


def test_default_proposer_copies_are_byte_identical(env):
    lp = initialize(env)
    assert lp.cfg["models"]["search"] == "gemma4-e4b"
    assert (lp.run_dir / "proposer-prompt.md").read_bytes() == (
        loop.HERE / "proposer-protocol.md"
    ).read_bytes()
    assert (lp.run_dir / "opencode-config/agents/harness-proposer.md").read_bytes() == (
        loop.EVAL / "opencode/agents/harness-proposer.md"
    ).read_bytes()


def test_custom_baseline_ledger_and_overlay(env):
    baseline = env["tmp"] / "custom"
    shutil.copytree(env["data"] / "baselines/current-1", baseline)
    metrics = json.loads((baseline / "metrics.json").read_text())
    metrics["rows"][0]["weighted_tokens"] = 333
    (baseline / "metrics.json").write_text(json.dumps(metrics))
    (baseline / "ledger.jsonl").write_text('{"credits": 7}\n')
    (baseline / "traces/one.json").write_text("{}")
    shutil.rmtree(env["data"] / "baselines/current-1")
    overlay = env["tmp"] / "overlay"
    (overlay / "tavily").mkdir(parents=True)
    (overlay / "tavily/key.json").write_text('{"result": "cached"}')
    (overlay / "tavily/ignore.txt").write_text("not a replay")
    lp = initialize(
        env, "--baseline", str(baseline), "--baseline-overlay", str(overlay)
    )
    copied = lp.run_dir / "candidates/00-base/eval"
    assert (copied / "metrics.json").read_bytes() == (
        baseline / "metrics.json"
    ).read_bytes()
    assert (copied / "traces/one.json").exists()
    assert (copied / "ledger.jsonl").read_bytes() == (
        baseline / "ledger.jsonl"
    ).read_bytes()
    assert loop.ledger_used(lp.run_dir) == lp.state["tavily_used"] == 7
    assert (lp.run_dir / "overlay/tavily/key.json").read_bytes() == (
        overlay / "tavily/key.json"
    ).read_bytes()
    assert not (lp.run_dir / "overlay/tavily/ignore.txt").exists()


def test_iteration_evaluate_uses_target(env, monkeypatch):
    lp = initialize(env, "--target-model", "qwen3")
    seen = []
    monkeypatch.setattr(
        loop, "run_group", lambda cmd, *a, **kw: (seen.append(cmd), (0, False))[1]
    )
    loop.Backend(lp.cfg, env["data"], lp.run_dir).evaluate(
        env["repo"], env["tmp"] / "out", 0, 60
    )
    assert seen[0][seen[0].index("--model") + 1] == "qwen3"


def test_final_qwen_device_and_all_host_models(env):
    lp = at_main_complete(env)
    lp.cfg["models"]["search"] = "qwen3"
    loop.write_json(lp.run_dir / "config.json", lp.cfg)
    lp.state["config_sha"] = loop.file_sha(lp.run_dir / "config.json")
    lp.save()
    heldout(env, 1)
    calls, events, device = [], [], []
    lp = final_loop(
        env,
        backend_cls(
            calls, events=events, dev={"eval": lambda c: device.append(c) or 0}
        ),
    )
    assert lp.final() == 0
    assert [(c["model"], c["device"]) for c in device] == [
        ("qwen3", "emulator-5590")
    ] * 2
    assert {c["model"] for c in calls} == {"qwen3", "gemma4-e4b", "gemma4-e2b"}
    assert [e[2] for e in events if e[0] == "test"] == [
        {"modelMatrix": "true", "models": "Qwen3_1_7B"},
        {"attachmentModelSmoke": "true", "model": "Qwen3_1_7B"},
        {"memoryQuality": "true", "model": "Qwen3_1_7B"},
    ]
    summary = (env["repo"] / "app/build/reports/harness-loop/r1/summary.md").read_text()
    assert "### qwen3 (held-out)" in summary and "### gemma4-e4b (transfer)" in summary
    assert "Qwen3_1_7B, replay-only" in summary


@pytest.mark.parametrize("drop,landable", [(0.02, False), (0.009, True)])
@pytest.mark.parametrize("transfer", ["gemma4-e4b", "gemma4-e2b"])
def test_final_transfer_landability(env, monkeypatch, drop, landable, transfer):
    at_main_complete(env)
    heldout(env, 1)
    lp = final_loop(env, backend_cls([]))
    lp.cfg["models"]["search"] = "qwen3"
    loop.write_json(lp.run_dir / "config.json", lp.cfg)
    lp.state["config_sha"] = loop.file_sha(lp.run_dir / "config.json")
    lp.save()
    original = lp.final_metrics

    def metrics(res):
        m = original(res)
        m["objective"] = 1.0 - (
            drop if res["out"].endswith(f"host-{transfer}-frontier") else 0
        )
        return m

    monkeypatch.setattr(lp, "final_metrics", metrics)
    assert lp.final() == 0
    result = lp.state["final"]["steps"]["summary"]
    assert result["landable"] is landable
    assert bool(result["reasons"]) is (not landable)
    text = (env["repo"] / "app/build/reports/harness-loop/r1/summary.md").read_text()
    assert ("not landable as-is" in text) is (not landable)
