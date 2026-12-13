import json

import pytest

import schema
from conftest import make_task


def test_valid_task_passes():
    assert schema.validate_task(make_task())["id"] == "t1"


@pytest.mark.parametrize("over", [
    {"split": "x"}, {"source": "HEALTH"}, {"now": "yesterday"}, {"turns": []},
    {"turns": [{"source": "NEWS_WORLD", "user": "hi"}]}, {"turns": [{"source": "WEB", "user": " "}]},
    {"criteria": []}, {"criteria": [{"id": "a", "kind": "bogus"}]},
    {"criteria": [{"id": "a", "kind": "contains_any", "values": []}]},
    {"criteria": [{"id": "a", "kind": "regex", "pattern": "("}]},
    {"criteria": [{"id": "a", "kind": "judge"}]},
    {"criteria": [{"id": "a", "kind": "max_chars", "max": 0}]},
    {"criteria": [{"id": "a", "kind": "number_near"}]},
    {"criteria": [{"id": "a", "kind": "number_near", "value": "5"}]},
    {"criteria": [{"id": "a", "kind": "number_near", "value": 5, "tolerance": -1}]},
    {"criteria": [{"id": "a", "kind": "no_leak"}, {"id": "a", "kind": "no_leak"}]},
    {"source": "ATTACHMENT"}, {"source": "MEMORY"},
    {"news_archive": "../x.json"},
    {"attachment": {"kind": "txt", "pages": ["a", "b"]}},
    {"attachment": {"kind": "pdf", "pages": ["a", "b"], "range": [2, 1]}},
    {"attachment": {"kind": "docx", "pages": ["a"], "summary": True}},
    {"memory": [{"id": "m", "type": "BAD", "subject": "s", "body": "b"}]},
])
def test_invalid_tasks_rejected(over):
    with pytest.raises(schema.SchemaError):
        schema.validate_task(make_task(**over))


def test_expected_split_enforced():
    with pytest.raises(schema.SchemaError):
        schema.validate_task(make_task(), expected_split="heldout")


def test_load_tasks_rejects_duplicates_and_bad_json(tmp_path):
    p = tmp_path / "tasks.jsonl"
    line = json.dumps(make_task())
    p.write_text(line + "\n\n" + line + "\n")
    with pytest.raises(schema.SchemaError, match="duplicate"):
        schema.load_tasks(p)
    p.write_text("{nope\n")
    with pytest.raises(schema.SchemaError, match="invalid JSON"):
        schema.load_tasks(p)
    p.write_text(line + "\n")
    assert len(schema.load_tasks(p, "dev")) == 1


def test_number_near_with_tolerance_and_operands_is_valid():
    ok = {"id": "a", "kind": "number_near", "value": 5.5, "tolerance": 0.5}
    assert schema.validate_task(make_task(criteria=[ok]))["id"] == "t1"
    assert schema.validate_task(make_task(criteria=[{"id": "a", "kind": "number_near", "value": 7}]))
