# MOMO RAG — FastAPI 서비스

리뷰 청킹·색인·삭제와 LangGraph 검색을 제공하는 내부 서비스입니다. 기본은 **문자 2-gram 메모리 StubEngine**이며, 6차시부터 `RAG_ENGINE=atlas`를 선택해 실제 OpenAI·Atlas 구현을 사용할 수 있습니다. 실제 외부 연동은 사용자 확인 전까지 미검증입니다. 같은 리뷰 ID는 청크를 교체하고, 근거가 부족하면 최대 한 번 질문을 재작성해 재검색한 뒤 답변을 보류합니다.

5차시의 Spring 이벤트·색인 상태·단건/전체 재색인·ALL/MINE 질문 API·운영자 설정·최신 원본 검증·복구·검증 결과는 [RAG 상세 문서](../docs/RAG.md)에 모았습니다. 전체 시스템은 [아키텍처](../docs/ARCHITECTURE.md), 프로젝트 실행은 [README](../README.md)를 참고하세요.

## 로컬 실행

Python 3.14와 프로젝트 `.venv`를 사용합니다. 다른 Python 환경의 pip와 혼용하지 않습니다. 기존 가상환경이 없으면 저장소 루트에서 먼저 생성합니다.

```powershell
python -m venv .\MOMO-RAG\.venv
.\MOMO-RAG\.venv\Scripts\python.exe -m pip install -r .\MOMO-RAG\requirements.txt
Set-Location MOMO-RAG
# settings.py 파일 위치를 기준으로 저장소 루트 .env를 읽습니다. 명시적 환경변수가 우선합니다.
.\.venv\Scripts\python.exe -m uvicorn app:app --host 127.0.0.1 --port 8000 --workers 1
```

`SERVICE_TOKEN`이 없거나 비어 있으면 기동하지 않습니다. Spring의 `RAG_SERVICE_TOKEN`에 같은 비밀값을 주입하며 `RAG_ENABLED=true`로 활성화합니다. 토큰은 사용자 JWT와 별개이고 코드·문서·로그에 기록하지 않습니다.

`GET /health`는 공개이며 `POST /index`, `DELETE /index/{review_id}`, `POST /query`는 `X-Service-Token`이 필요합니다. 작성자 이메일·닉네임·MOMO JWT는 Python에 전달하지 않습니다. API 계약·타임아웃·질문 흐름은 [상세 문서](../docs/RAG.md)를 따릅니다.

## 재시작과 검증

메모리 색인은 재시작 시 사라지므로 **FastAPI 재시작 후 운영자가 Spring 전체 재색인을 실행해야 합니다.** 여러 worker 사이에 청크가 공유되지 않아 단일 worker로 실행합니다. 자동 복구·영속 큐·분산 잠금은 없습니다.

저장소 루트에서 DB 접근 없는 Python 검증을 실행합니다. pytest는 검증 환경에 별도로 필요하며 서비스 실행 의존성과 구분합니다.

```powershell
Set-Location MOMO-RAG
.\.venv\Scripts\python.exe -m pytest tests -q
```

5차시의 실제 통과 수치와 H2 통합·실제 MySQL 미검증 범위는 [검증 결과](../docs/RAG.md#실행과-검증)에서 확인합니다. 기존 리뷰·공유 DB는 이 Python 테스트의 데이터가 아닙니다.


## 6차시 엔진 전환

Stub은 외부 연결 없이 기존 테스트에 사용합니다. Atlas는 저장소 루트 `.env.example`의 설정을 사용자가 직접 준비하고 벡터 인덱스 생성·질문 제한·전체 재색인을 마친 뒤 사용합니다. 상세 순서는 [6차시 전환·검증 절차](../docs/RAG.md#6차시-atlasopenai-전환과-사용자-검증)를 따릅니다. 실제 비밀값은 저장소·로그에 기록하지 않습니다.

### IDE·Docker·운영 색인 대상 분리

IDE 실행은 루트 `.env`의 `MONGODB_DB`·`MONGODB_COLLECTION`·`ATLAS_INDEX_NAME`을 읽습니다. 기본 Compose는 `DOCKER_MONGODB_COLLECTION`·`DOCKER_ATLAS_INDEX_NAME`을 FastAPI 표준 변수로 전달하며 기본 컬렉션은 `review_chunks_docker`입니다. 명시적 환경변수가 `.env`보다 우선하는 기존 로딩 방식은 유지합니다.

운영 Compose는 `PROD_MONGODB_DB`·`PROD_MONGODB_COLLECTION`·`PROD_ATLAS_INDEX_NAME`을 사용합니다. 운영 컬렉션과 인덱스는 아직 미확정이며 Atlas 모드에서는 빈 대상 이름을 시작 전에 거부합니다. Stub/Mock CI는 Atlas 대상 없이 실행합니다. URI와 OpenAI 키에 대한 기존 엔진 검증도 유지합니다.

독립 MySQL에서 같은 reviewId가 발생할 수 있으므로 IDE·로컬 Docker·운영이 같은 컬렉션에 동시에 쓰면 안 됩니다. 인덱스 이름이 같아도 컬렉션별로 별도 존재해야 합니다. 기존 인덱스 재사용은 동일 컬렉션과 원본 DB의 대응 관계가 유지될 때만 검토합니다. 실제 생성·이전·재색인은 자동 실행하지 않습니다. [환경별 설정 안내](../docs/DEPLOYMENT.md#rag-환경별-색인-대상)를 따르세요.


## 시연 데이터

`python scripts/seed.py`는 네트워크 없는 미리보기입니다. 실제 생성은 별도 로컬 테스트 DB 연결을 사용자가 확인한 후 `python scripts/seed.py --execute --confirm-local-test-db --base-url http://localhost:8111`로 실행합니다. 전용 회원2명·동일 영화5편의 서로 다른 감상10개를 기존 Spring API로 등록하고, 기존 동일 데이터는 건너뜁니다. 기존 데이터 수정·삭제와 전체 재색인은 하지 않습니다. Atlas 모드에서는 자동 색인으로 유료 임베딩이 발생할 수 있습니다. [상세 실행 조건·예시 질문](../docs/RAG.md#시연용-seed--로컬-테스트-db에서-사용자-실행)을 먼저 확인하세요.
## Docker RAG 재시작과 DNS

RAG가 내려간 동안 Backend에서 질의하면 JVM이 실패한 DNS 조회를 기본 10초간 캐시할 수 있습니다.
이 경우 RAG `/health`가 다시 정상이어도 첫 수동 재색인이 `INDEX_ResourceAccessException`으로
실패합니다. 같은 IP·동일 클라이언트에서 `UnknownHostException`을 재현했습니다.

Backend 이미지는 시작 시 `dns.security.properties`를 JDK 기본 보안 설정에 추가하여
`networkaddress.cache.negative.ttl=0`만 적용합니다. 성공 DNS 캐시·TLS/암호화 기본값·Micro의
CPU/RAM/JVM 제한·요청 예산은 유지하며 HTTP 자동 재시도나 유료 요청 재전송은 추가하지 않습니다.
IDE의 IP 기반 직접 실행에는 이 이미지 설정이 적용되지 않습니다.

Stub 색인은 여전히 메모리 데이터입니다. 재시작 후 MySQL 리뷰의 READY 표시만으로 Stub 데이터가
복원되지는 않으므로, 서비스 준비 확인 후 권한 있는 운영자가 해당 환경을 명시적으로 재색인합니다.
실제 서비스 중단, IP 교체, 초기화 실패나 네트워크 장애의 모든 재시도를 보장하는 수정은 아닙니다.
운영 Atlas 컬렉션은 원본 MySQL과 일대일로 대응시키며 실제 Atlas/OpenAI 검증은 별도로 수행합니다.

[JDK 21 DNS 캐시 정책](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/InetAddress.html)과
[추가 보안 속성 파일](https://docs.oracle.com/en/java/javase/21/security/security-properties-file.html)을 따른다.
이미지는 단일 `=`로 추가 파일을 읽으며 JDK 기본 보안 설정 전체를 교체하지 않는다.
