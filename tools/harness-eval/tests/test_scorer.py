import json

import pytest

import judge
import scorer
from conftest import make_task, make_trace


def test_estimate_tokens_matches_the_app_formula():
    assert scorer.estimate_tokens("") == 0
    assert scorer.estimate_tokens("abc") == 1 and scorer.estimate_tokens("abcd") == 2  # (n+2)/3
    assert scorer.estimate_tokens("é") == 2  # 2 UTF-8 bytes
    assert scorer.estimate_tokens("a€") == 1 + 3  # (1+2)//3 + 3 bytes
    assert scorer.estimate_tokens("😀") == 4


def test_weighted_tokens_is_input_plus_ten_times_output():
    t = make_trace(passes=[{"input": "abc", "output": "def"}, {"input": "abcdef", "output": ""}])
    assert scorer.weighted_tokens(t) == (1 + 10 * 1) + (2 + 0)
    assert scorer.weighted_tokens({"turns": []}) == 0


def test_score_task_counts_criteria_and_invariants():
    task = make_task(source="NONE", turns=[{"source": "NONE", "user": "hi"}],
                     criteria=[{"id": "a", "kind": "contains_any", "values": ["Paris"]}, {"id": "b", "kind": "no_leak"}])
    row = scorer.score_task(task, make_trace("Paris"))
    assert (row["passed"], row["total"], row["all_pass"]) == (3, 3, True)  # + no_network invariant
    assert row["invariants"] == {"no_network": True}
    assert row["model_calls"] == 1 and row["weighted_tokens"] == (1 + 10 * 1)
    bad = scorer.score_task(task, make_trace("Rome"))
    assert (bad["passed"], bad["all_pass"]) == (2, False)


def test_missing_trace_and_infra_error_are_infra_not_failures():
    task = make_task()
    assert scorer.score_task(task, None)["infra"] == "missing trace"
    t = make_trace(infra_error=True)
    t["turns"][0]["infra"] = "replay miss: tavily abc"
    row = scorer.score_task(task, t)
    assert row["infra"] == "replay miss: tavily abc" and row["all_pass"] is False


def test_judge_failure_is_infra_and_verdicts_count():
    task = make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}])
    assert scorer.score_task(task, make_trace(), None, "failed")["infra"].startswith("judge")
    ok = scorer.score_task(task, make_trace(), {"j": {"pass": True, "reason": "x"}})
    assert ok["all_pass"] and ok["total"] == 1
    no = scorer.score_task(task, make_trace(), {"j": {"pass": False, "reason": "x"}})
    assert not no["all_pass"] and no["passed"] == 0


def test_aggregate_and_objective_recomputed_from_rows():
    rows = [
        {"id": "a", "source": "WEB", "infra": None, "passed": 2, "total": 2, "all_pass": True, "model_calls": 2, "weighted_tokens": 100, "latency_ms": 10, "invariants": {}},
        {"id": "b", "source": "WEB", "infra": None, "passed": 1, "total": 2, "all_pass": False, "model_calls": 3, "weighted_tokens": 300, "latency_ms": 30, "invariants": {"no_network": True}},
        {"id": "c", "source": "NONE", "infra": "missing trace"},
    ]
    m = scorer.aggregate(rows, live_tavily=2)
    assert m["pooled"] == 3 / 4 and m["all_pass"] == 0.5 and m["infra_errors"] == 1 and m["tavily_live_calls"] == 2
    assert m["per_source"]["WEB"]["max_model_calls"] == 3 and "NONE" not in m["per_source"]
    assert m["invariants"]["no_network"] == {"applicable": 1, "passed": 1}
    assert m["mean_weighted_tokens"] == 200
    assert scorer.objective(m, 200) == pytest.approx(0.75 + 0.25)
    assert scorer.objective(m, 100) == pytest.approx(0.75 + 0.25 - 0.1)  # +100% tokens costs 0.1
    assert scorer.recompute_objective(rows, 400) == pytest.approx(scorer.objective(m, 400))
    with pytest.raises(ValueError):
        scorer.objective(m, 0)


def test_token_penalty_ten_percent_costs_point_zero_one():
    m = {"pooled": 0.5, "all_pass": 0.5, "mean_weighted_tokens": 110.0}
    assert scorer.objective(m, 100.0) == pytest.approx(0.75 - 0.01)
    m["mean_weighted_tokens"] = 90.0
    assert scorer.objective(m, 100.0) == pytest.approx(0.75 + 0.01)


def test_judge_cache_key_depends_on_every_input():
    c = [{"id": "j", "rubric": "r"}]
    base = judge.cache_key("t", c, "reply", "d")
    assert base == judge.cache_key("t", c, "reply", "d")
    for k in [judge.cache_key("u", c, "reply", "d"), judge.cache_key("t", [{"id": "j", "rubric": "r2"}], "reply", "d"),
              judge.cache_key("t", c, "reply2", "d"), judge.cache_key("t", c, "reply", "e"),
              judge.cache_key("t", c, "reply", "d", model="m"), judge.cache_key("t", c, "reply", "d", prompt_version="v9")]:
        assert k != base


def test_judge_task_caches_and_skips_non_judge_tasks(tmp_path):
    task = make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}, {"id": "a", "kind": "no_leak"}])
    calls = []

    def fake(payload, ids):
        calls.append((json.loads(payload), ids))
        return {"j": {"pass": True, "reason": "ok"}}

    t = make_trace()
    want = {"j": {"pass": True, "reason": "ok", "samples": [True, True, True]}}
    assert scorer.judge_task(task, t, tmp_path, fake) == want
    assert scorer.judge_task(task, t, tmp_path, fake) == want
    assert len(calls) == 3 and calls[0][1] == ["j"] and calls[0][0]["criteria"] == [{"id": "j", "text": "r"}]
    changed = make_trace("different")
    scorer.judge_task(task, changed, tmp_path, fake)
    assert len(calls) == 6
    assert scorer.judge_task(make_task(), t, tmp_path, fake) == {} and len(calls) == 6


def test_judge_response_validation():
    good = '{"criteria":[{"id":"a","pass":true,"reason":"x"}]}'
    assert judge.parse_response(good, ["a"]) == {"a": {"pass": True, "reason": "x"}}
    for bad, ids in [('{"criteria":[{"id":"a","pass":"yes","reason":"x"}]}', ["a"]), (good, ["a", "b"]), (good, ["z"]), ("not json", ["a"]),
                     ('{"criteria":[{"id":"a","pass":true,"reason":"x"},{"id":"a","pass":true,"reason":"x"}]}', ["a"])]:
        with pytest.raises((ValueError, KeyError)):
            judge.parse_response(bad, ids)


def test_judge_failure_marks_row_infra_via_score_all(monkeypatch, tmp_path):
    import evaluate

    task = make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}])

    def boom(payload, ids):
        raise judge.JudgeError("judge failed after 3 attempts")

    rows = evaluate.score_all([task], {"t1": make_trace()}, tmp_path, judge_fn=boom)
    assert rows[0]["infra"].startswith("judge:")


def test_manifest_ok_mismatch_unlisted(tmp_path):
    split = tmp_path / "dev"
    (split / "replay").mkdir(parents=True)
    (split / "tasks.jsonl").write_text("{}\n")
    (split / "replay" / "a.json").write_text("1")
    hashes = scorer.file_hashes(split)
    assert set(hashes) == {"tasks.jsonl", "replay/a.json"}
    manifest = tmp_path / "manifest.json"
    assert scorer.verify_manifest("dev", split, manifest)["status"] == "unlisted"
    manifest.write_text(json.dumps({"splits": {"dev": hashes}}))
    assert scorer.verify_manifest("dev", split, manifest)["status"] == "ok"
    assert scorer.verify_manifest("heldout", split, manifest)["status"] == "unlisted"
    (split / "replay" / "a.json").write_text("2")
    (split / "replay" / "b.json").write_text("3")
    r = scorer.verify_manifest("dev", split, manifest)
    assert r["status"] == "mismatch" and "changed replay/a.json" in r["problems"] and "extra replay/b.json" in r["problems"]
    (split / "tasks.jsonl").unlink()
    assert "missing tasks.jsonl" in scorer.verify_manifest("dev", split, manifest)["problems"]


def test_ledger_credits(tmp_path):
    p = tmp_path / "ledger.jsonl"
    assert scorer.ledger_credits(p) == 0
    p.write_text('{"kind":"tavily","key":"a","credits":1}\n{"kind":"wikipedia","key":"b","credits":0}\n\n{"kind":"tavily","key":"c","credits":1}\n')
    assert scorer.ledger_credits(p) == 2


def _news_trace(meta_line, title="Headline one"):
    t = make_trace(sources=0)
    turn = t["turns"][0]
    turn["source"] = "NEWS"
    turn["sources"] = [{"title": title, "url": "https://x/1", "content": "c1", "provider": "NEWS", "published": "2026-12-13T07:13:26Z"}]
    turn["passes"] = [{"kind": "pass", "input": f"SYSTEM: ...\nNews items retrieved on 2026-12-13\n[1] Headline: {meta_line}\nExcerpt: c1", "output": "o", "millis": 1, "tool_calls": []}]
    return t


def test_build_evidence_adds_the_publisher_and_age_the_model_saw():
    task = make_task()
    assert scorer.build_evidence(task, _news_trace("Headline one (BBC News, 3 h ago)")) == "[1] Headline one (https://x/1) (BBC News, 3 h ago): c1"
    assert scorer.build_evidence(task, _news_trace("Headline one (DW, just now)")).endswith("(DW, just now): c1")


def test_build_evidence_line_without_details_is_unchanged():
    task = make_task()
    assert scorer.build_evidence(task, _news_trace("Headline one")) == "[1] Headline one (https://x/1): c1"
    # a title that itself ends in parentheses is not mistaken for details
    assert scorer.build_evidence(task, _news_trace("Headline one (video)", "Headline one (video)")) == "[1] Headline one (video) (https://x/1): c1"
    plain = make_trace()  # no pass input with a headline line, as for WEB/WIKIPEDIA/attachment sources
    assert scorer.build_evidence(task, plain) == "[1] t (u): c"


# ---- T14b: every scored judge verdict is the majority of 3 samples ---------------------------------------------------------


def v(*passes, reason="r"):
    return {"j": {"pass": passes[0], "reason": f"{reason}{int(passes[0])}"}}


def seq_judge(*outs):
    calls = []

    def fake(payload, ids):
        calls.append(ids)
        return outs[len(calls) - 1]

    fake.calls = calls
    return fake


def jtask():
    return make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}])


def key_of(task, trace):
    crit = [c for c in task["criteria"] if c["kind"] == "judge"]
    return judge.cache_key(task["id"], crit, trace["reply"], scorer.evidence_digest(scorer.build_evidence(task, trace)))


def test_judge_task_takes_the_two_of_three_majority_and_keeps_an_agreeing_reason(tmp_path):
    fake = seq_judge(v(True), v(False), v(False))
    out = scorer.judge_task(jtask(), make_trace(), tmp_path / "dev" / "judge-cache", fake)
    assert out == {"j": {"pass": False, "reason": "r0", "samples": [True, False, False]}} and len(fake.calls) == 3
    row = scorer.score_task(jtask(), make_trace(), out)
    assert row["criteria"]["j"] is False and row["judge_samples"] == {"j": [True, False, False]}


def test_judge_task_makes_no_calls_when_three_samples_exist(tmp_path):
    cache, t, task = tmp_path / "dev" / "judge-cache", make_trace(), jtask()
    scorer.judge_task(task, t, cache, seq_judge(v(True), v(True), v(False)))
    fake = seq_judge()
    assert scorer.judge_task(task, t, cache, fake)["j"]["samples"] == [True, True, False] and not fake.calls


def test_old_single_entry_is_topped_up_with_exactly_two_calls_and_stays_byte_identical(tmp_path):
    cache, t, task = tmp_path / "dev" / "judge-cache", make_trace(), jtask()
    key = key_of(task, t)
    cache.mkdir(parents=True)
    (cache / f"{key}.json").write_text('{"j": {"pass": true, "reason": "old"}}')
    before = (cache / f"{key}.json").read_bytes()
    fake = seq_judge(v(False), v(False))
    out = scorer.judge_task(task, t, cache, fake)
    assert len(fake.calls) == 2 and out["j"]["pass"] is False and out["j"]["samples"] == [True, False, False]
    assert (cache / f"{key}.json").read_bytes() == before
    stored = sorted((tmp_path / "dev" / "judge-cache-resamples").glob("*.json"))
    assert len(stored) == 2 and json.loads(stored[0].read_text()) == {"task": "t1", "key": key, "verdicts": v(False)}
    assert len(list(cache.glob("*"))) == 1  # nothing else landed in the canonical cache
    fake = seq_judge()
    assert scorer.judge_task(task, t, cache, fake)["j"]["samples"] == [True, False, False] and not fake.calls


def test_a_miss_writes_sample_one_as_the_canonical_entry_then_draws_two_more(tmp_path):
    cache, t, task = tmp_path / "dev" / "judge-cache", make_trace(), jtask()
    scorer.judge_task(task, t, cache, seq_judge(v(True), v(True), v(True)))
    key = key_of(task, t)
    assert json.loads((cache / f"{key}.json").read_text()) == v(True)  # the plain, old entry format


def test_t11d_resamples_are_picked_up_when_the_key_matches(tmp_path):
    cache, t, task = tmp_path / "dev" / "judge-cache", make_trace(), jtask()
    key = key_of(task, t)
    cache.mkdir(parents=True)
    (cache / f"{key}.json").write_text(json.dumps(v(True)))
    for i, other in ((1, key), (2, "other-key")):
        f = tmp_path / "baselines" / "judge-noise" / f"resample-{i}" / "t1.json"
        f.parent.mkdir(parents=True)
        f.write_text(json.dumps({"task": "t1", "key": other, "verdicts": v(False)}))
    fake = seq_judge(v(True))
    out = scorer.judge_task(task, t, cache, fake)
    assert len(fake.calls) == 1 and out["j"]["samples"] == [True, False, True]  # resample-2's key differs: drawn fresh
    errored = tmp_path / "baselines" / "judge-noise" / "resample-1" / "t1.json"
    errored.write_text(json.dumps({"task": "t1", "key": key, "error": "boom"}))  # a failed T11d call is not a sample
    assert errored.is_file()


def test_slice_mode_writes_only_beside_its_own_cache_never_under_the_data_root(tmp_path):
    data, work = tmp_path / "data", tmp_path / "wt" / ".harness"
    (data / "dev" / "judge-cache").mkdir(parents=True)
    before = sorted(p for p in data.rglob("*"))
    scorer.judge_task(jtask(), make_trace(), work / "judge-cache", seq_judge(v(True), v(False), v(True)))
    assert sorted(p for p in data.rglob("*")) == before
    assert len(list((work / "judge-cache").glob("*.json"))) == 1 and len(list((work / "judge-cache-resamples").glob("*.json"))) == 2


def test_spotcheck_style_single_sample_reads_the_canonical_entry_only(tmp_path):
    cache, t, task = tmp_path / "dev" / "judge-cache", make_trace(), jtask()
    scorer.judge_task(task, t, cache, seq_judge(v(True), v(False), v(False)))
    fake = seq_judge()
    assert scorer.judge_task(task, t, cache, fake, n_samples=1)["j"]["pass"] is True and not fake.calls


# ---- defect 2: runtime exceptions -------------------------------------------


def failed_trace(failure="LiteRtLmJniException: bad call", **over):
    t = make_trace("", **over)
    t["turns"][0].update(status="FAILED", failure=failure)
    return t


def test_final_attempt_failure_fails_every_criterion_without_a_judge_call(tmp_path):
    task = make_task(criteria=[{"id": "a", "kind": "contains_any", "values": [""]}, {"id": "j", "kind": "judge", "rubric": "r"}])
    called = []
    t = failed_trace(failed_attempts=["X: 1", "X: 2", "X: 3"])
    assert scorer.judge_task(task, t, tmp_path, lambda p, i: called.append(1)) == {} and not called
    row = scorer.score_task(task, t, {})
    assert row["harness_failure"] is True and row["infra"] is None and row["all_pass"] is False
    assert row["criteria"] == {"a": False, "j": False} and row["passed"] == 0 and row["total"] >= 2
    assert scorer.aggregate([row])["infra_errors"] == 0 and scorer.aggregate([row])["tasks"] == 1


def test_old_failed_trace_with_a_class_only_failure_now_fails_all_criteria():
    task = make_task(criteria=[{"id": "n", "kind": "contains_any", "values": ["zzz"]}, {"id": "m", "kind": "no_leak"}])
    row = scorer.score_task(task, failed_trace("LiteRtLmJniException"))
    assert row["harness_failure"] and row["criteria"] == {"n": False, "m": False} and not row["all_pass"]


def test_recovered_rerun_is_scored_normally_and_counted_separately():
    task = make_task()
    t = make_trace("Paris", failed_attempts=["IllegalStateException: boom"])
    row = scorer.score_task(task, t)
    assert row["all_pass"] and row["infra"] is None and "harness_failure" not in row and row["recovered_runtime_errors"] == 1
    other = scorer.score_task(make_task(id="t2", source="NONE", turns=[{"source": "NONE", "user": "hi"}]), make_trace("Paris"))
    m = scorer.aggregate([row, other])
    assert m["recovered_runtime_errors"] == 1 and m["per_source"]["WEB"]["recovered_runtime_errors"] == 1
    assert m["per_source"]["NONE"]["recovered_runtime_errors"] == 0 and m["infra_errors"] == 0
    assert "recovered_runtime_errors" not in other


def test_a_replay_miss_failure_stays_infra_not_a_harness_failure():
    t = failed_trace("IllegalStateException", infra_error=True)
    t["turns"][0]["infra"] = "replay miss: tavily abc"
    row = scorer.score_task(make_task(), t)
    assert row["infra"] == "replay miss: tavily abc" and "harness_failure" not in row


def test_a_trace_without_failed_attempts_scores_as_before():
    row = scorer.score_task(make_task(), make_trace("Paris"))
    assert "recovered_runtime_errors" not in row and "harness_failure" not in row and row["all_pass"]
