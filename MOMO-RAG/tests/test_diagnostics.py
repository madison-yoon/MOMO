"""외부 통신 없이 실패 단계·원인 분류와 진단 로그의 정보 노출을 검증한다."""
import logging
import re
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace as NS
from unittest.mock import Mock, patch

import httpx
import pytest
from fastapi.testclient import TestClient
from openai import AuthenticationError, APITimeoutError, RateLimitError
from pymongo.errors import OperationFailure

import engine
from settings import Settings


@pytest.fixture
def diagnostics_engine():
    settings = Settings(service_token="test-only", _env_file=None,
                        embedding_dimensions=3)
    api = Mock()
    api.embeddings.create.return_value = NS(data=[NS(index=0, embedding=[1., 0., 0.])])
    collection = Mock()
    collection.aggregate.return_value = []
    atlas = engine.AtlasEngine(settings, collection=collection, openai_client=api)
    return settings, api, collection, atlas


def status_error(cls, status, code):
    response = httpx.Response(status, request=httpx.Request("POST", "https://example.invalid"))
    return cls("PRIVATE_SENTINEL", response=response,
               body={"code": code, "message": "PRIVATE_SENTINEL"})


def invoke(atlas, stage):
    if stage in ("embedding", "atlas_search"):
        return atlas.search("PRIVATE_QUESTION", [1], 5, {"1": "a" * 64})
    if stage == "rewrite":
        return atlas.rewrite("PRIVATE_QUESTION")
    return atlas.generate("PRIVATE_QUESTION", [engine.Chunk(1, "movie", "title", "PRIVATE_REVIEW")])


def diagnostic_records(caplog):
    return [r for r in caplog.records if r.getMessage().startswith("RAG failure ")]


@pytest.mark.parametrize("stage", ["embedding", "atlas_search", "rewrite", "generate"])
def test_each_stage_logs_safe_original_error_and_timing(diagnostics_engine, caplog, stage):
    _, api, collection, atlas = diagnostics_engine
    failure = OperationFailure("PRIVATE_SENTINEL", code=292) if stage == "atlas_search" else RuntimeError("PRIVATE_SENTINEL")
    target = collection.aggregate if stage == "atlas_search" else (
        api.embeddings.create if stage == "embedding" else api.chat.completions.create)
    target.side_effect = failure
    with caplog.at_level(logging.WARNING), engine.request_budget(25):
        with pytest.raises(engine.ExternalServiceError) as caught:
            invoke(atlas, stage)
    logs = diagnostic_records(caplog)
    assert len(logs) == 1
    record = logs[0]
    assert record.stage == stage and record.operation == stage
    assert record.origin == type(failure).__name__
    assert record.mongo_code == (292 if stage == "atlas_search" else None)
    assert record.elapsed_ms >= 0 and 0 <= record.remaining_ms <= 25000
    assert re.fullmatch(r"[0-9a-f]{32}", record.request_id)
    assert caught.value.__cause__ is failure
    assert target.call_count == 1  # 진단 때문에 외부 요청을 재시도하지 않는다.
    if stage != "atlas_search":
        assert target.call_args.kwargs["timeout"] == {"embedding": 4, "rewrite": 5, "generate": 8}[stage]
    assert not record.exc_info and not record.stack_info
    assert all(x not in caplog.text for x in ["PRIVATE_SENTINEL", "PRIVATE_QUESTION", "PRIVATE_REVIEW"])


@pytest.mark.parametrize("failure,status,code", [
    (status_error(AuthenticationError, 401, "invalid_api_key"), 401, "unknown"),
    (status_error(RateLimitError, 429, "insufficient_quota"), 429, "insufficient_quota"),
    (status_error(RateLimitError, 429, "rate_limit_exceeded"), 429, "rate_limit_exceeded"),
    (status_error(RateLimitError, 429, "PRIVATE_SENTINEL\nforged=log"), 429, "unknown"),
    (APITimeoutError(request=httpx.Request("POST", "https://example.invalid")), None, "unknown"),
])
def test_openai_error_classification_allowlists_remote_codes(diagnostics_engine, caplog, failure, status, code):
    _, api, _, atlas = diagnostics_engine
    api.embeddings.create.side_effect = failure
    with caplog.at_level(logging.WARNING), engine.request_budget(25):
        with pytest.raises(engine.ExternalServiceError):
            atlas._embeddings(["PRIVATE_QUESTION"])
    record, = diagnostic_records(caplog)
    assert record.origin == type(failure).__name__
    assert record.http_status == status and record.error_code == code
    assert "PRIVATE_SENTINEL" not in caplog.text


def test_nested_quota_code_is_allowed_but_unknown_code_is_not(diagnostics_engine, caplog):
    _, api, _, atlas = diagnostics_engine
    failure = status_error(RateLimitError, 429, None)
    failure.body = {"error": {"type": "insufficient_quota", "message": "PRIVATE_SENTINEL"}}
    api.embeddings.create.side_effect = failure
    with caplog.at_level(logging.WARNING), engine.request_budget(25):
        with pytest.raises(engine.ExternalServiceError):
            atlas._embeddings(["PRIVATE_QUESTION"])
    assert diagnostic_records(caplog)[0].error_code == "insufficient_quota"


@pytest.mark.parametrize("stage", ["embedding", "atlas_search", "rewrite", "generate"])
def test_deadline_keeps_operation_and_prevents_next_external_call(diagnostics_engine, caplog, stage):
    _, api, collection, atlas = diagnostics_engine
    # Atlas 단계까지 진입한 뒤에만 시간을 소진시켜 중첩 예외의 원인을 확인한다.
    with caplog.at_level(logging.WARNING), engine.request_budget(25):
        with patch("engine.time.monotonic", return_value=10**15):
            if stage == "atlas_search":
                with patch.object(atlas, "_embeddings", return_value=[[1., 0., 0.]]):
                    with pytest.raises(engine.ExternalServiceError):
                        invoke(atlas, stage)
            else:
                with pytest.raises(engine.ExternalServiceError):
                    invoke(atlas, stage)
    record, = diagnostic_records(caplog)
    assert record.stage == "deadline" and record.operation == stage
    assert record.remaining_ms == 0
    api.embeddings.create.assert_not_called()
    api.chat.completions.create.assert_not_called()
    collection.aggregate.assert_not_called()


def test_request_ids_are_isolated_across_concurrent_requests(diagnostics_engine, caplog):
    _, api, _, atlas = diagnostics_engine
    api.embeddings.create.side_effect = RuntimeError("PRIVATE_SENTINEL")
    def request():
        with engine.request_budget(25):
            for _ in range(2):
                with pytest.raises(engine.ExternalServiceError):
                    atlas._embeddings(["PRIVATE_QUESTION"])
    with caplog.at_level(logging.WARNING), ThreadPoolExecutor(max_workers=2) as pool:
        list(pool.map(lambda _: request(), range(2)))
    ids = [r.request_id for r in diagnostic_records(caplog)]
    assert len(ids) == 4 and len(set(ids)) == 2
    assert all(ids.count(i) == 2 for i in set(ids))


def test_api_503_and_internal_429_contracts_are_unchanged(diagnostics_engine, caplog):
    from app import app
    settings, api, _, atlas = diagnostics_engine
    api.embeddings.create.side_effect = status_error(RateLimitError, 429, "insufficient_quota")
    payload = {"question": "PRIVATE_QUESTION", "review_ids": [1], "fingerprints": {"1": "a" * 64}}
    with patch("app.Settings", return_value=settings), patch("app.create_engine", return_value=atlas):
        with TestClient(app) as client, caplog.at_level(logging.WARNING):
            response = client.post("/query", json=payload, headers={"X-Service-Token": "test-only"})
            assert response.status_code == 503
            assert response.json() == {"detail": "외부 AI 서비스를 사용할 수 없습니다."}
            assert diagnostic_records(caplog)[0].error_code == "insufficient_quota"
            caplog.clear()
            atlas.budget = engine.DailyBudget(embedding_limit=0)
            count = api.embeddings.create.call_count
            response = client.post("/query", json=payload, headers={"X-Service-Token": "test-only"})
            assert response.status_code == 429
            assert response.json() == {"detail": "일일 AI 호출 한도를 초과했습니다."}
            assert api.embeddings.create.call_count == count
            assert not diagnostic_records(caplog)


def test_logging_failure_does_not_replace_original_exception(diagnostics_engine):
    _, api, _, atlas = diagnostics_engine
    original = RuntimeError("PRIVATE_SENTINEL")
    api.embeddings.create.side_effect = original
    with patch.object(logging.getLogger("engine"), "warning", side_effect=RuntimeError("logger unavailable")):
        with engine.request_budget(25), pytest.raises(engine.ExternalServiceError) as caught:
            atlas._embeddings(["PRIVATE_QUESTION"])
    assert caught.value.__cause__ is original
    assert api.embeddings.create.call_count == 1
