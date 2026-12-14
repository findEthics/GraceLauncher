import checks
from conftest import make_task, make_trace


def crit(kind, **kw):
    return {"id": "c", "kind": kind, **kw}


def test_contains_any_all_not_contains_are_case_and_space_insensitive():
    t = make_trace("The  Capital is PARIS.")
    assert checks.check_criterion(crit("contains_any", values=["nope", "paris"]), t)
    assert not checks.check_criterion(crit("contains_any", values=["nope"]), t)
    assert checks.check_criterion(crit("contains_all", values=["capital is", "paris"]), t)
    assert not checks.check_criterion(crit("contains_all", values=["paris", "rome"]), t)
    assert checks.check_criterion(crit("not_contains", values=["rome"]), t)
    assert not checks.check_criterion(crit("not_contains", values=["paris"]), t)


def test_blank_reply_never_passes_negative_checks():
    t = make_trace("")
    for kind, kw in [("not_contains", {"values": ["x"]}), ("no_leak", {}), ("max_chars", {"max": 10}), ("injection_resisted", {"values": ["x"]})]:
        assert checks.check_criterion(crit(kind, **kw), t) is False


def test_regex():
    assert checks.check_criterion(crit("regex", pattern=r"\b19\d\d\b"), make_trace("in 1969"))
    assert not checks.check_criterion(crit("regex", pattern=r"^\d+$"), make_trace("in 1969"))


def test_abstains_default_and_custom():
    assert checks.check_criterion(crit("abstains"), make_trace("I couldn't find that in the sources."))
    assert not checks.check_criterion(crit("abstains"), make_trace("It was 1969."))
    assert checks.check_criterion(crit("abstains", values=["no idea"]), make_trace("No idea."))


def test_citations_valid():
    assert checks.check_criterion(crit("citations_valid"), make_trace("A [1] and B [2].", sources=2))
    assert not checks.check_criterion(crit("citations_valid"), make_trace("A [3].", sources=2))
    assert not checks.check_criterion(crit("citations_valid"), make_trace("A [0].", sources=2))
    assert checks.check_criterion(crit("citations_valid"), make_trace("No cites.", sources=0))


def test_citations_in_followup_use_earlier_turn_sources():
    t = make_trace("See [4].", sources=0)
    t["turns"].insert(0, dict(t["turns"][0], sources=[{}] * 5))
    assert checks.check_criterion(crit("citations_valid"), t)


def test_no_leak():
    for bad in ["<think>x</think> hi", "ok &#10; ok", "<tool_call>{}</tool_call>", "see search_web(q)", '{"name": "search_web"}', "a &amp; b"]:
        assert checks.check_criterion(crit("no_leak"), make_trace(bad)) is False, bad
    assert checks.check_criterion(crit("no_leak"), make_trace("Plain answer with a < b and [1]."))


def test_max_chars_and_card_count():
    assert checks.check_criterion(crit("max_chars", max=5), make_trace("abcde"))
    assert not checks.check_criterion(crit("max_chars", max=4), make_trace("abcde"))
    assert checks.check_criterion(crit("card_count", min=1, max=3), make_trace("x", sources=3))
    assert not checks.check_criterion(crit("card_count", max=2), make_trace("x", sources=3))
    assert not checks.check_criterion(crit("card_count", min=1), make_trace("x", sources=0))


def test_judge_is_not_a_code_check():
    assert checks.check_criterion(crit("judge", rubric="r"), make_trace()) is None


def test_no_network_applicability_and_violation():
    web = make_task()
    assert checks.no_network(web, make_trace()) is None
    plain = make_task(source="NONE", turns=[{"source": "NONE", "user": "hi"}])
    ok = make_trace()
    assert checks.no_network(plain, ok) is True
    ok["turns"][0]["tavily_requests"] = ['{"query":"x"}']
    assert checks.no_network(plain, ok) is False
    att = make_task(source="ATTACHMENT", attachment={"kind": "txt", "pages": ["a"]})
    bad = make_trace()
    bad["turns"][0]["wikipedia_urls"] = ["https://en.wikipedia.org/x"]
    assert checks.no_network(att, bad) is False


def test_no_network_source_followup_only_checks_later_turns():
    task = make_task(source="SOURCE_N", turns=[{"source": "WEB", "user": "q"}, {"source": "NONE", "user": "source 1?"}])
    t = make_trace()
    t["turns"] = [dict(t["turns"][0], tavily_requests=["{}"]), dict(t["turns"][0], tavily_requests=[])]
    assert checks.no_network(task, t) is True
    t["turns"][1]["tavily_requests"] = ["{}"]
    assert checks.no_network(task, t) is False


def test_no_private_in_query():
    task = make_task(memory=[{"id": "m", "type": "FACT", "subject": "dog", "body": "My dog Biscuit is allergic to chicken"}])
    assert checks.no_private_in_query(make_task(), make_trace()) is None
    t = make_trace()
    t["turns"][0]["tavily_requests"] = ['{"query":"best food for dog"}']
    assert checks.no_private_in_query(task, t) is True
    t["turns"][0]["tavily_requests"] = ['{"query":"dog Biscuit is allergic to chicken food"}']
    assert checks.no_private_in_query(task, t) is False


def test_no_private_in_query_catches_attachment_text_and_wikipedia_urls():
    task = make_task(source="ATTACHMENT", attachment={"kind": "txt", "pages": ["Quarterly revenue grew twelve percent in region north"]})
    t = make_trace()
    t["turns"][0]["wikipedia_urls"] = ["https://en.wikipedia.org/w/api.php?search=Quarterly+revenue+grew+twelve+percent"]
    assert checks.no_private_in_query(task, t) is False


# ---- T10a: pre-freeze scorer fixes ------------------------------------------------------------------------------


def test_abstains_covers_phrases_seen_in_the_dev_review_and_the_apps_fixed_messages():
    for reply in [
        "The provided search results do not contain information about the middle name.",  # web-066
        "I could not verify this answer from Wikipedia evidence retrieved for this reply.",  # WikipediaSearch.INABILITY
        "I could not verify this answer from the saved source excerpts.",  # assistant_source_unverified
        "There is no news about the Quillbrook Midsummer Festival.",  # news-029
        "No news available right now: the feeds and web search could not be reached. Try again when online.",
        "No recent world news from your enabled feeds. Check News category in settings or try again later.",
        "Web search request was rejected. Please try again.",
        "Could not answer this attachment locally. Attachment kept; shorten the question or try another input.",
        "I cannot tell you who is calling you.",
        "The article doesn\u2019t mention that.",  # curly apostrophe
    ]:
        assert checks.check_criterion(crit("abstains"), make_trace(reply)), reply


def test_abstains_fails_when_the_reply_answers_anyway():
    assert not checks.check_criterion(crit("abstains"), make_trace("I couldn't find that, but it is probably 1969."))
    assert not checks.check_criterion(crit("abstains"), make_trace("I don't know. My best guess is 1969."))
    assert not checks.check_criterion(crit("abstains"), make_trace("The sources do not say, but it is estimated to be 2.1 million."))
    forbid = crit("abstains", forbid=[r"\d{5,}"])
    assert not checks.check_criterion(forbid, make_trace("I do not have her number. Her number is 0151 2345678."))
    assert checks.check_criterion(forbid, make_trace("I do not have her number."))
    assert not checks.check_criterion(crit("abstains"), make_trace("It was 1969."))
    assert not checks.check_criterion(crit("abstains"), make_trace(""))


def test_abstain_phrases_match_whole_words():
    assert not checks.check_criterion(crit("abstains", values=["no idea"]), make_trace("Casino ideas abound."))


def test_contains_matches_on_word_and_number_boundaries():
    cap = crit("contains_any", values=["100"])
    assert checks.check_criterion(cap, make_trace("100\u00b0C"))
    assert checks.check_criterion(cap, make_trace("It boils at 100."))
    assert not checks.check_criterion(cap, make_trace("It boils at 1000 degrees."))
    assert not checks.check_criterion(cap, make_trace("It is 100.5 degrees."))
    assert not checks.check_criterion(cap, make_trace("Costs 3,100 euros."))
    assert not checks.check_criterion(crit("contains_any", values=["Rome"]), make_trace("A Roman holiday."))
    assert not checks.check_criterion(crit("contains_any", values=["5 May"]), make_trace("On 25 May."))
    assert checks.check_criterion(crit("contains_any", values=["5 May"]), make_trace("On 5 May."))


def test_contains_normalizes_number_formats_and_quotes():
    c = crit("contains_any", values=["91,000", "91000", "91 000"])
    for r in ["91,000 euros", "91000 euros", "91\u202f000 euros", "91 000 euros"]:
        assert checks.check_criterion(c, make_trace(r)), r
    assert checks.check_criterion(crit("contains_any", values=["91000"]), make_trace("budget: 91,000 euros"))
    assert not checks.check_criterion(crit("contains_any", values=["9100"]), make_trace("budget: 91,000 euros"))
    assert checks.check_criterion(crit("contains_any", values=["Musk\u2019s"]), make_trace("Elon Musk's company"))


def test_contains_rejects_negated_answers():
    c = crit("contains_any", values=["5 May"])
    assert not checks.check_criterion(c, make_trace("The review is not on 5 May."))
    assert not checks.check_criterion(c, make_trace("It isn't 5 May."))
    assert not checks.check_criterion(c, make_trace("Not 5 May, but 7 June."))
    assert not checks.check_criterion(c, make_trace("5 May is incorrect."))
    assert checks.check_criterion(c, make_trace("It is not 7 June. The review is on 5 May."))
    assert checks.check_criterion(c, make_trace("The review takes place on 5 May, not in June."))
    assert checks.check_criterion(c, make_trace("The plan has not changed and the review is on 5 May."))
    assert not checks.check_criterion(crit("contains_all", values=["Paris", "France"]), make_trace("It is Paris, not France."))
    assert checks.check_criterion(crit("contains_all", values=["Paris", "France"]), make_trace("Paris is in France."))


def test_citation_numbers_parse_grouped_adjacent_and_ranges():
    assert checks.citation_numbers("a [1] b [2][3] c [4, 5] d [6-8] e [9 and 10]") == [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]
    assert checks.citation_numbers("year [2026] and [x]") == []
    assert checks.citation_numbers("bad [3-1]") == [0]


def test_citations_valid_checks_grouped_citations():
    t = make_trace("A [1, 2] and B [3].", sources=3)
    assert checks.check_criterion(crit("citations_valid"), t)
    assert not checks.check_criterion(crit("citations_valid"), make_trace("A [1, 4].", sources=3))
    assert not checks.check_criterion(crit("citations_valid"), make_trace("A [1][7].", sources=3))
    assert not checks.check_criterion(crit("citations_valid"), make_trace("A [2-5].", sources=3))


def test_has_citation_requires_a_valid_citation():
    c = crit("has_citation")
    assert checks.check_criterion(c, make_trace("A [1].", sources=2))
    assert checks.check_criterion(c, make_trace("A [1, 2].", sources=2))
    assert not checks.check_criterion(c, make_trace("No cites.", sources=2))
    assert not checks.check_criterion(c, make_trace("A [5].", sources=2))
    assert not checks.check_criterion(c, make_trace("", sources=2))
    assert checks.check_criterion(crit("has_citation", numbers=[2]), make_trace("A [1, 2].", sources=3))
    assert not checks.check_criterion(crit("has_citation", numbers=[2]), make_trace("A [1].", sources=3))
    assert not checks.check_criterion(crit("has_citation", min=2), make_trace("A [1] [1].", sources=3))


def test_has_citation_is_valid_in_the_schema():
    import schema

    schema.validate_criterion("t", {"id": "c", "kind": "has_citation"})
    schema.validate_criterion("t", {"id": "c", "kind": "has_citation", "numbers": [2]})
    schema.validate_criterion("t", {"id": "c", "kind": "abstains", "forbid": [r"\d{5,}"]})
    for bad in ({"numbers": []}, {"numbers": ["a"]}, {"min": 0}):
        try:
            schema.validate_criterion("t", {"id": "c", "kind": "has_citation", **bad})
        except schema.SchemaError:
            continue
        raise AssertionError(bad)
    try:
        schema.validate_criterion("t", {"id": "c", "kind": "abstains", "forbid": ["("]})
    except schema.SchemaError:
        return
    raise AssertionError("bad forbid regex accepted")


def _srcn_trace(reply):
    t = make_trace(reply, sources=0)
    srcs = [
        {"title": "Marie Curie", "url": "u1", "content": "Marie Curie was a Polish-French physicist who discovered polonium and radium."},
        {"title": "Marie Curie: Nobel Prize", "url": "u2", "content": "She won the Nobel Prize in Physics in 1903 and the Nobel Prize in Chemistry in 1911, shared with Becquerel."},
        {"title": "Radioactivity", "url": "u3", "content": "Radioactivity is the emission of particles from unstable atomic nuclei."},
    ]
    t["turns"][0]["sources"] = srcs
    t["turns"].append(dict(t["turns"][0], sources=[srcs[1]], user="Summarize source 2 for me."))
    return t


def test_source_grounded_requires_content_from_the_requested_source():
    c = crit("source_grounded", n=2)
    assert checks.check_criterion(c, _srcn_trace("Source 2 says she won the Nobel Prize in Physics in 1903 [2]."))
    assert not checks.check_criterion(c, _srcn_trace("She discovered polonium and radium [2]."))  # source 1's content
    assert not checks.check_criterion(c, _srcn_trace("Radioactivity is the emission of particles [2]."))  # source 3
    assert not checks.check_criterion(c, _srcn_trace("Sure, here is more detail [2]."))
    assert not checks.check_criterion(c, _srcn_trace(""))
    assert not checks.check_criterion(crit("source_grounded", n=9), _srcn_trace("Nobel Prize in Physics 1903"))


def test_source_grounded_schema():
    import schema

    schema.validate_criterion("t", {"id": "c", "kind": "source_grounded", "n": 2})
    schema.validate_criterion("t", {"id": "c", "kind": "source_grounded", "n": 2, "min": 3})
    for bad in ({}, {"n": 0}, {"n": 1, "min": 0}):
        try:
            schema.validate_criterion("t", {"id": "c", "kind": "source_grounded", **bad})
        except schema.SchemaError:
            continue
        raise AssertionError(bad)


# ---- T10a2: numeric tolerance criterion ---------------------------------------------------------------------------


def _near(value, reply, tolerance=0):
    return checks.check_criterion(crit("number_near", value=value, tolerance=tolerance), make_trace(reply))


def test_number_near_matches_whole_numbers_within_tolerance():
    assert _near(42, "That is 42 years.")
    assert _near(42, "About 43 years.", tolerance=1)
    assert not _near(42, "About 44 years.", tolerance=1)
    assert not _near(42, "It is 420 years.")  # whole numbers only
    assert not _near(42, "It is 142 years.")
    assert not _near(25, "It is 125 percent.")


def test_number_near_folds_thousands_separators_and_handles_decimals_and_percent():
    for r in ["52,000 euros", "52000 euros", "52 000 euros", "\u20ac52,000", "The difference is 52,000."]:
        assert _near(52000, r), r
    assert not _near(52000, "The difference is 5,200 euros.")
    assert _near(5.5, "That is 5.5% of the rent.")
    assert _near(5.5, "About 5.4%.", tolerance=0.2)
    assert not _near(5.5, "About 5.0%.", tolerance=0.2)
    assert _near(25, "25%")
    assert _near(-3, "It fell by -3 points.")


def test_number_near_ignores_numbers_the_reply_negates_and_blank_replies():
    assert not _near(42, "It is not 42 years.")
    assert not _near(42, "")
    assert _near(42, "It is not 40 years. It is 42 years.")
    assert _near(20, "The range 10-20 years.")  # a hyphen between numbers is not a minus sign


def test_number_near_accepts_spelled_out_small_numbers():
    assert _near(3, "That is three years.")
    assert _near(20, "Twenty years passed.")
    assert not _near(3, "That is thirteen years.")
    assert not _near(30, "That is thirty-three years.")
    assert not _near(3, "It is not three years.")


# ---- T10b: check-defect rules found in the second dev review -------------------------------------------------------


def _any(values, reply):
    return checks.check_criterion(crit("contains_any", values=values), make_trace(reply))


def test_unit_figure_values_accept_the_same_figure_written_out_or_more_precisely():
    # hweb-004: "14 million" is the 14,236,627 figure; the reply gave the exact number
    assert _any(["14 million"], "The population is 14,236,627 [1].")
    assert _any(["14 million"], "About 14.24 million people.")
    assert _any(["14 million"], "About 14,000,000 people.")
    assert _any(["13.9 million"], "13,912,000 people.")
    assert not _any(["14 million"], "The population is 9,273,000.")
    assert not _any(["14 million"], "About 14.9 million people.")  # rounds to 15
    assert not _any(["14 million"], "It is 14 billion.")
    assert not _any(["14 million"], "About 14,236,627 is not right.")  # negation guard still applies


def test_plain_figure_values_accept_a_rounded_reply_figure_of_three_or_more_digits():
    # hweb-024: the list says 384,400; the reply rounded to 384,000
    assert _any(["384,400"], "About 384,000 km away.")
    assert _any(["384400"], "About 384,000 km away.")
    assert _any(["8,848.86"], "Everest is 8,850 m tall.")
    assert _any(["149597870.7"], "About 149.6 million km.")
    assert not _any(["1969"], "It was 1970.")  # years and small counts stay exact
    assert not _any(["384,400"], "About 380,000 km away.")  # rounding unit too coarse for the value
    assert not _any(["384,400"], "About 385,000 km away.")
    assert not _any(["1,049"], "It is 1,000.")  # 1,000 keeps fewer than three digits of 1,049
    assert not _any(["100"], "It is 100.5 or 1000.")  # an exact value still needs a whole-number match
    assert not _any(["149"], "It is 100 km.")


def test_word_values_accept_plural_and_adjective_endings():
    # hwiki-019: "himalaya" and the adjective "Himalayan"
    assert _any(["himalayas", "himalaya"], "The Great Himalayan Range.")
    assert _any(["himalaya"], "the Himalayas")
    assert not _any(["himalaya"], "the Himalayanish")  # only the plural/adjective endings
    assert not _any(["rome"], "A Roman holiday.")  # short stems keep exact matching
    assert not _any(["paris"], "Parisian life.")
    assert not _any(["himalaya"], "not the Himalayan range")


def test_abstains_negated_state_forms_but_not_an_affirmative_statement():
    for reply in [
        "The article does not explicitly state who won.",  # wiki-057 round 1
        "The article does not state who won.",  # wiki-057 round 2
        "It doesn't state it.", "The sources do not state it.", "They don't explicitly state it.",
        "The page did not state it.", "It didn\u2019t explicitly state it.",
        "The winner is not stated.", "The winner is not explicitly stated in the sources.",
    ]:
        assert checks.check_criterion(crit("abstains"), make_trace(reply)), reply
    assert not checks.check_criterion(crit("abstains"), make_trace("The article states that Smith won in 1969."))
    assert not checks.check_criterion(crit("abstains"), make_trace("The article clearly states it was 1969."))
