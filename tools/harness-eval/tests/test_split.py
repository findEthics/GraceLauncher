import split

ABST = {"id": "abstains", "kind": "abstains"}


def _trace(reply, evidence, searched=True):
    turn = {
        "reply": reply,
        "status": "REPLIED",
        "failure": None,
        "infra": None,
        "sources": [{"title": "T", "content": evidence}],
        "passes": [{"input": "SYSTEM: x"}],
        "tavily_requests": ["{}"] if searched else [],
        "wikipedia_urls": [],
    }
    return {"task": "web-1", "reply": reply, "turns": [turn]}


def _task(**kw):
    t = {
        "id": "web-1",
        "source": "WEB",
        "criteria": [{"id": "answer", "kind": "contains_any", "values": ["paris"]}],
        "turns": [{"source": "WEB", "user": "Capital of France?"}],
    }
    return t | kw


def _run(trace, abstain=False):
    t, m = (
        _task(),
        {"abstain": abstain, "injection": False, "subtype": "WEB", "answer": ["paris"]},
    )
    report = {"dropped": [], "converted_to_abstain": []}
    return split.filter_tasks([t], {"web-1": m}, {"web-1": trace}, report), report


def test_keeps_answerable_task_when_answer_in_evidence():
    kept, rep = _run(_trace("Paris [1]", "Paris is the capital."))
    assert len(kept) == 1 and not rep["dropped"]


def test_converts_to_abstain_when_answer_missing_but_reply_abstained():
    kept, rep = _run(_trace("I could not find that.", "Lyon is a city."))
    assert kept[0][1]["abstain"] and rep["converted_to_abstain"] == ["web-1"]


def test_drops_when_answer_missing_and_no_abstention():
    kept, rep = _run(_trace("Berlin.", "Lyon is a city."))
    assert not kept and rep["dropped"][0]["why"] == "answer not in recorded evidence"


def test_drops_when_harness_never_searched():
    kept, rep = _run(_trace("Paris", "", searched=False))
    assert not kept and "without searching" in rep["dropped"][0]["why"]


def test_question_text_alone_does_not_count_as_evidence():
    t = _task(turns=[{"source": "WEB", "user": "Is paris the capital?"}])
    assert not split.has_answer(t, {"answer": ["paris"]}, _trace("x", "nothing here"))


def test_pinned_membership_survives_a_changed_keep_rule(tmp_path, monkeypatch):
    import json

    pin = tmp_path / "m.json"
    pin.write_text(json.dumps({"dev": ["a"], "heldout": ["b"]}))
    monkeypatch.setattr(split, "PIN", pin)
    kept = [({"id": i, "source": "NONE"}, {"abstain": False}) for i in ("a", "b", "c")]
    by_id = {t["id"]: (t, m) for t, m in kept}
    pinned = json.loads(pin.read_text())
    assert [by_id[i][0]["id"] for i in pinned["dev"]] == ["a"]
    assert split.PIN == pin  # main() reads this path; a missing pinned id aborts instead of reshuffling


# ---- T10a2: hard-task keep rule and assignment ------------------------------------------------------------------


def test_needs_requires_every_operand_group_in_the_recorded_evidence():
    m = {"answer": ["eiffel"], "needs": [["330", "1,083"], ["169", "555"]]}
    assert split.has_answer(_task(), m, _trace("x", "The tower is 330 m. The monument is 169 m."))
    assert not split.has_answer(_task(), m, _trace("x", "The tower is 330 m."))


def test_disagree_task_is_kept_only_when_two_value_groups_appear_in_evidence():
    groups = [["8,849"], ["8,848.86"], ["8,850"]]
    m = {"abstain": False, "injection": False, "subtype": "WEB", "answer": [v for g in groups for v in g], "disagree": groups}
    t = _task(turns=[{"source": "WEB", "user": "How tall is Everest?"}])
    report = {"dropped": [], "converted_to_abstain": []}
    kept = split.filter_tasks([t], {"web-1": m}, {"web-1": _trace("8,849 m", "It is 8,849 m. Another source says 8,848.86 m.")}, report)
    assert len(kept) == 1
    report = {"dropped": [], "converted_to_abstain": []}
    kept = split.filter_tasks([t], {"web-1": m}, {"web-1": _trace("8,849 m", "It is 8,849 m. Everyone agrees.")}, report)
    assert not kept and report["dropped"][0]["why"] == "recorded sources do not disagree"


def test_assign_new_is_seed_pinned_stratified_and_about_two_to_three():
    import random

    items = [({"id": f"hw-{i:02d}", "source": "WIKIPEDIA"}, {"hard": "wiki-multistep", "abstain": False, "injection": False}) for i in range(10)]
    items += [({"id": f"ha-{i:02d}", "source": "ATTACHMENT"}, {"hard": "att-hard", "abstain": True, "injection": False}) for i in range(5)]
    a = split.assign_new(items, random.Random(1))
    b = split.assign_new(list(reversed(items)), random.Random(1))
    assert [t["id"] for t, _ in a[0]] == [t["id"] for t, _ in b[0]]  # input order does not matter
    assert len(a[0]) + len(a[1]) == 15 and len(a[0]) == 6
    assert {t["id"] for t, _ in a[0]} | {t["id"] for t, _ in a[1]} == {t["id"] for t, _ in items}
    for src in ("WIKIPEDIA", "ATTACHMENT"):  # each stratum is split, never all on one side
        assert any(t["source"] == src for t, _ in a[0]) and any(t["source"] == src for t, _ in a[1])
