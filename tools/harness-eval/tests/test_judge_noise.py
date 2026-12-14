import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import judge_noise as jn  # noqa: E402


def v(p):
    return {"pass": p, "reason": ""}


def test_flips_lists_differing_pairs_and_skips_missing_samples():
    canon = {"a": {"x": v(True), "y": v(False)}, "b": {"x": v(True)}}
    sample = {"a": {"x": v(False), "y": v(False)}}  # task b failed: left out
    assert jn.flips(canon, sample) == [("a", "x")]


def test_sigma_judge_is_sample_std():
    assert jn.sigma_judge([1.0, 1.0, 1.0]) == 0.0
    assert abs(jn.sigma_judge([1.0, 1.02, 1.04]) - 0.02) < 1e-12
    assert jn.sigma_judge([1.0]) == 0.0
