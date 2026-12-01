"""실제 인증정보 대신 임시 저장소로 최상위 환경설정 로딩 계약을 확인한다."""
from pathlib import Path
import runpy
import shutil

import pytest
from settings import Settings


@pytest.fixture
def isolated_repository(tmp_path, monkeypatch):
    # 사용자 환경변수와 실제 .env가 검사에 섞이지 않도록 격리한다.
    for field in Settings.model_fields:
        monkeypatch.delenv(field.upper(), raising=False)
    root = tmp_path / "repository"
    service = root / "MOMO-RAG"
    service.mkdir(parents=True)
    (root / "other" / "nested").mkdir(parents=True)
    (root / ".env").write_text("SERVICE_TOKEN=root-test-token\n", encoding="utf-8")
    (tmp_path / ".env").write_text("SERVICE_TOKEN=wrong-parent-token\n", encoding="utf-8")
    # 같은 소스를 임시 위치에서 로딩해 실제 저장소의 .env는 읽지 않는다.
    shutil.copyfile(Path(__file__).resolve().parents[1] / "settings.py", service / "settings.py")
    settings_type = runpy.run_path(str(service / "settings.py"))["Settings"]
    return root, settings_type


@pytest.mark.parametrize("directory", [".", "MOMO-RAG", "other/nested"])
def test_repository_env_does_not_depend_on_working_directory(isolated_repository, monkeypatch, directory):
    root, settings_type = isolated_repository
    monkeypatch.chdir(root / directory)
    assert settings_type().service_token == "root-test-token"


def test_explicit_environment_overrides_repository_env(isolated_repository, monkeypatch):
    root, settings_type = isolated_repository
    monkeypatch.chdir(root)
    monkeypatch.setenv("SERVICE_TOKEN", "explicit-test-token")
    assert settings_type().service_token == "explicit-test-token"


@pytest.mark.parametrize("field", ["mongodb_db", "mongodb_collection", "atlas_index_name"])
@pytest.mark.parametrize("value", ["", "   "])
def test_atlas_rejects_missing_target_before_external_connection(isolated_repository, field, value):
    # 운영 Compose의 빈 값을 개발 기본값으로 대체하지 않고 명시적으로 거부한다.
    _, settings_type = isolated_repository
    with pytest.raises(ValueError, match="Atlas target") as error:
        settings_type(rag_engine="atlas", service_token="sensitive-test-marker", **{field: value})
    assert "sensitive-test-marker" not in str(error.value)


def test_stub_does_not_require_atlas_target(isolated_repository):
    _, settings_type = isolated_repository
    settings = settings_type(rag_engine="stub", mongodb_collection="", atlas_index_name="")
    assert settings.rag_engine == "stub"


def test_service_token_is_still_required(isolated_repository):
    _, settings_type = isolated_repository
    with pytest.raises(ValueError):
        settings_type(service_token="")


def test_explicit_atlas_target_overrides_repository_file(isolated_repository, monkeypatch):
    root, settings_type = isolated_repository
    with (root / ".env").open("a", encoding="utf-8") as stream:
        stream.write("MONGODB_COLLECTION=review_chunks\nATLAS_INDEX_NAME=ide_index\n")
    monkeypatch.setenv("MONGODB_COLLECTION", "isolated_docker_chunks")
    monkeypatch.setenv("ATLAS_INDEX_NAME", "isolated_docker_index")
    settings = settings_type(rag_engine="atlas")
    assert settings.mongodb_collection == "isolated_docker_chunks"
    assert settings.atlas_index_name == "isolated_docker_index"
