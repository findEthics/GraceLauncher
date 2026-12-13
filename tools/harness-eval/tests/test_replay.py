import replay

# Same vectors as ReplayStoreTest.keysMatchThePythonScorerVectors on the Kotlin side.
TAVILY = '{"query":"  Who  won the Cup? ","search_depth":"basic","max_results":20,"chunks_per_source":2,"include_answer":false,"topic":"news"}'


def test_tavily_key_vector():
    assert replay.tavily_key(TAVILY) == "e417adeaaf86a2a4ce6c3d9743858b55306d89b250f72eef9994a1ebd26153ad"


def test_tavily_key_ignores_case_space_order_and_max_results():
    other = '{"max_results":3,"topic":"news","include_answer":false,"chunks_per_source":2,"search_depth":"basic","query":"who won the cup?"}'
    assert replay.tavily_key(TAVILY) == replay.tavily_key(other)


def test_tavily_key_changes_with_each_key_field():
    base = replay.tavily_key(TAVILY)
    for old, new in [("news", "general"), ('"basic"', '"advanced"'), ("2,", "3,"), ("false", "true"), ("Cup", "Final")]:
        assert replay.tavily_key(TAVILY.replace(old, new)) != base, old


def test_wikipedia_key_vector_and_normalization():
    a = replay.wikipedia_key("HTTPS://EN.Wikipedia.org/w/api.php?titles=Ada&format=json&action=query#x")
    assert a == "931764c20eb927f4bd3bb9d5f5e789ba2f14b2db793beb620688850a40e7a9d9"
    assert a == replay.wikipedia_key("https://en.wikipedia.org/w/api.php?action=query&format=json&titles=Ada")
    assert a != replay.wikipedia_key("https://en.wikipedia.org/w/api.php?action=query&format=json&titles=Bob")
