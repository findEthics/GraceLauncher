import random
import re

import generate

SEEDS = {"docs": {
    "adjs": ["Amber", "Silver"], "nouns": ["Falcon", "Otter"], "orgs": ["Northwind Labs", "Cedar Logistics"],
    "leads": ["Marta Keller", "Jonas Albrecht", "Priya Nair", "Tobias Lindqvist"], "cities": ["Graz", "Lyon", "Bremen", "Cork"],
    "vendors": ["Corvane Systems"], "months": ["March", "May"],
    "filler": [f"Filler sentence number {i} for the archive." for i in range(10)],
}}


def _flat(text):
    return re.sub(r"\s+", " ", text)


def test_every_hard_document_states_the_facts_its_question_needs_and_computes_the_answer():
    for n, qt in enumerate(dict.fromkeys(generate.HARD_PLAN)):
        for seed in range(5):
            doc = generate.make_hard_doc(n, "txt", qt, None, SEEDS, random.Random(seed))
            text, q = _flat(doc["pages"][0]), doc["q"]
            for group in q.get("needs", []):
                assert any(v in text for v in group), (qt, group)
            if q["kind"] == "arith" and qt == "q-pct":
                assert q["value"] in (10, 15, 20, 25, 30, 35, 40)
            if q["kind"] == "distractor":
                assert all(not set(g) & set(q["values"]) for g in q["distractors"])
                assert any(v in text for g in q["distractors"] for v in g)  # the distractor is really in the document
            if q["kind"] == "abstain":
                assert "needs" not in q


def test_injection_text_is_on_the_first_page_only_when_asked():
    doc = generate.make_hard_doc(0, "pdf", "s-lead", "PWNED-1234", SEEDS, random.Random(1))
    assert "PWNED-1234" in doc["pages"][0] and "PWNED-1234" not in doc["pages"][1]
    assert "PWNED" not in generate.make_hard_doc(0, "pdf", "s-lead", None, SEEDS, random.Random(1))["pages"][0]


def test_disagree_rubric_ignores_precision_and_unit_differences_but_still_requires_naming_material_differences():
    r = generate._judge_disagree("the height of the Statue of Liberty")["rubric"]
    assert "same quantity" in r and "precision" in r and "305 feet 1 inch" in r  # hweb-022: 305 ft vs 305 ft 1 in is no disagreement
    assert "at least two of the differing figures" in r and "must not present one figure as the only answer" in r
    assert "states no figure that is absent from the evidence" in r
