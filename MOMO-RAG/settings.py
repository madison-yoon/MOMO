from pathlib import Path
from typing import Literal
from pydantic import Field, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """파일 위치로 최상위 .env를 선택하며 명시적 환경변수가 우선한다."""
    model_config = SettingsConfigDict(env_file=Path(__file__).resolve().parent.parent / ".env", env_file_encoding="utf-8", extra="ignore", hide_input_in_errors=True)
    service_token: str = Field(min_length=1)
    rag_engine: Literal["stub", "atlas"] = "stub"
    # t3.micro에서는 동시 외부 호출과 스레드 스택 메모리를 제한한다.
    rag_max_worker_threads: int = Field(default=8, ge=1, le=16)
    # 최초 검색 이후 재작성을 최대 한 번만 허용한다.
    max_rewrites: int = Field(default=1, ge=0, le=1)
    chunk_size: int = Field(default=500, ge=2)
    chunk_overlap: int = Field(default=80, ge=0)
    stub_min_score: float = Field(default=0.3, ge=0, le=1)
    min_score: float = Field(default=0.78, ge=0, le=1)
    openai_api_key: str = ""
    openai_embedding_model: str = "text-embedding-3-small"
    openai_chat_model: str = "gpt-4.1-mini"
    embedding_dimensions: int = Field(default=1536, gt=0)
    mongodb_uri: str = ""
    mongodb_db: str = "momo_rag"
    mongodb_collection: str = "review_chunks"
    atlas_index_name: str = "review_vector_index"
    embedding_timeout_seconds: float = Field(default=4, gt=0)
    rewrite_timeout_seconds: float = Field(default=5, gt=0)
    answer_timeout_seconds: float = Field(default=8, gt=0)
    mongo_timeout_seconds: float = Field(default=3, gt=0)
    index_budget_seconds: float = Field(default=12, gt=0)
    query_budget_seconds: float = Field(default=25, gt=0)
    daily_embedding_requests: int = Field(default=500, ge=0, le=500)
    daily_llm_requests: int = Field(default=200, ge=0, le=200)

    @model_validator(mode="after")
    def valid_chunking(self):
        if self.chunk_overlap >= self.chunk_size:
            raise ValueError("chunk_overlap must be smaller than chunk_size")
        return self

    @model_validator(mode="after")
    def valid_atlas_target(self):
        """Atlas 연결 전에 대상 누락을 거부하며 Stub에는 외부 설정을 요구하지 않는다."""
        if self.rag_engine == "atlas":
            targets = (self.mongodb_db, self.mongodb_collection, self.atlas_index_name)
            if any(not target.strip() for target in targets):
                raise ValueError("Atlas target requires MONGODB_DB, MONGODB_COLLECTION and ATLAS_INDEX_NAME")
        return self
