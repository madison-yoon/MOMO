# MOMO Docker 실행 및 운영 안내

기존 IDE 개발 환경과 분리된 MySQL·파일 Volume으로 서비스를 재현합니다. 전체 기능의 Docker 검증과 향후 AWS 경량 환경 설계는 구분합니다. 프로젝트 개요와 기능은 [상위 README](../README.md), 모든 설정 이름과 한글 설명은 [최상위 예제](../.env.example)에 있습니다.

## 1. 서비스와 접속 경로

| 서비스 | 역할 | 내부 주소 |
|---|---|---|
| frontend | Node24/Yarn 빌드 결과 + Nginx1.30, SPA와 프록시 | :80 |
| backend | Java21 Spring Boot, 인증·영화·리뷰·채팅 | backend:8111 |
| rag | Python3.14 FastAPI, Stub 또는 Atlas | rag:8000 |
| mysql | MySQL8.4, Docker 전용 데이터 | mysql:3306 |

기본적으로 호스트에는 `127.0.0.1:8088`만 공개합니다. `/api/` 접두사를 제거하지 않고 Backend로 전달하며 `/ws/`는 Upgrade 헤더를 전달합니다. `/posters/`도 Backend로, `/oauth/`와 나머지 화면은 React SPA로 처리합니다. Spring→FastAPI 요청은 내부 서비스 토큰으로 인증합니다. 브라우저에 FastAPI 포트를 공개하지 않습니다.

## 2. 신규 Clone의 최초 준비

Docker Desktop/Engine을 준비하고 저장소 루트에서 실행합니다. 이미지 빌드·새 MySQL 초기화 전 디스크 여유를 확인합니다. Windows C: 공간 고갈로 Docker Engine이 중단된 이력이 있으므로 기존 Volume을 삭제해 해결하지 않습니다.

```powershell
Copy-Item .env.example .env  # 기존 .env가 없는 최초 환경에서만 실행합니다.
```

최상위 `.env`에 실제 값을 직접 입력합니다. Backend/RAG의 하위 `.env.example`은 최상위 예제를 가리키며 하위 `.env`를 다시 만들지 않습니다.

- Docker DB: `MYSQL_USER=momo_app`, `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`, `DOCKER_MYSQL_DATABASE`. 앱 계정과 root는 구분합니다. 기존 IDE의 `DB_URL`·`DB_USERNAME`·`DB_PASSWORD`는 보존하며 Docker에는 내부 mysql 주소와 Docker 전용 계정을 전달합니다.
- JWT: `JWT_SECRET`과 만료 설정을 준비합니다. 키 변경은 기존 로그인 세션에 영향을 줄 수 있으므로 기존 환경 값을 임의 변경하지 않습니다.
- 통신: `SERVICE_TOKEN` 하나를 Java `RAG_SERVICE_TOKEN`과 Python `SERVICE_TOKEN`으로 전달합니다. `RAG_BASE_URL`은 IDE용이며 Compose에서는 `http://rag:8000`을 사용합니다.
- 공개 주소: `DOCKER_WEB_PORT=8088`, `DOCKER_PUBLIC_ORIGIN=http://localhost:8088`을 일치시킵니다. 프론트에는 공개 origin만 빌드 인자로 전달하며 `/api`를 덧붙이지 않습니다. 주소 변경 시 프론트를 다시 빌드합니다.
- 외부 영화 API: KOBIS/KMDb/TMDb 항목은 기존 키를 직접 준비합니다. Docker 프로필은 예약 수집을 끄지만 사용자의 영화 조회는 외부 API를 호출할 수 있습니다.
- 비밀값은 명령 인수·README·로그·PR에 붙이지 않습니다. 전체 `docker compose config` 출력에도 확장된 값이 포함될 수 있으므로 공유하지 않고 `--quiet`로 확인합니다.

### Firebase 파일

팀 Backend의 기존 `config/firebase-service-account.json` 코드는 변경하지 않습니다. **저장소 최상위에 `config` 폴더를 직접 생성**하고 팀에서 별도로 전달받은 인증 JSON을 그 안에 배치합니다. 인증 JSON은 PR·Git·이미지에 포함하지 않습니다.

```powershell
New-Item -ItemType Directory -Force config
# config/firebase-service-account.json 파일은 팀원이 직접 배치합니다.
```

실제 서비스 계정 JSON을 `FIREBASE_CREDENTIALS_PATH`의 **프로젝트 상대 경로**에 직접 준비합니다(기본 `config/firebase-service-account.json`). Compose가 `/app/config/firebase-service-account.json`에 읽기 전용 Bind Mount합니다. 파일이 없으면 자동으로 디렉터리를 만들지 않고 실패합니다. Stub에서도 기존 Backend의 Firebase SDK 초기화에 파일이 필요합니다. 일반 실행에 가짜 인증파일을 사용하라는 의미가 아니며 실제 파일을 이미지·Git에 넣지 않습니다.

### OAuth

사용할 공급자의 Client ID/Secret 등 기존 항목을 준비하고 개발자 콘솔에 공개 origin의 `/oauth/kakao`, `/oauth/naver`, `/oauth/google`을 등록합니다. Compose가 해당 origin으로 Redirect URI를 전달합니다. 기존 IDE용 localhost3000 URI와 구분합니다. 현재 로컬 HTTP 쿠키 정책은 유지하며 공개 HTTPS/프록시 운영 정책은 별도 검토합니다.

## 3. 실행·상태·로그·종료

```powershell
docker compose config --quiet
docker compose up -d --build --wait --wait-timeout 360
docker compose ps
docker compose logs --tail 100 backend rag
docker compose logs --tail 100 mysql frontend
```

최초 실행에는 다운로드와 컴파일·MySQL 초기화 시간이 필요합니다. 준비 실패 시 서비스 로그와 디스크 상태를 먼저 확인합니다. Backend health는 TCP 준비 상태이고, DB 컬럼 정합성은 기동 중 Hibernate validate로 검사합니다. FastAPI health는 `status=OK`, `ready=true`를 확인하지만 실제 OpenAI 인증·임베딩·답변 성공까지 보장하지 않습니다. Backend는 RAG healthy에 강제 의존하지 않습니다.

```powershell
docker compose stop                    # 컨테이너만 정지
docker compose start --wait            # 기존 컨테이너 재시작
docker compose restart backend        # 기존 Backend 재시작
docker compose up -d --no-build --wait # 기존 이미지로 구성 변경 반영/필요 시 재생성
docker compose down                    # 컨테이너·네트워크 종료, Named Volume 유지
```

**`down -v`, `volume rm/prune`, `system prune --volumes`는 데이터 손실을 일으킬 수 있으므로 실행하지 않습니다.** Named Volume은 백업을 대체하지 않습니다. Compose 프로젝트 이름을 바꾸면 새 Volume이 선택될 수 있어 기존 데이터가 사라진 것처럼 보일 수 있습니다.

## 4. MySQL 최초 스키마와 데이터

[001_schema.sql](mysql-init/001_schema.sql)은 데이터 없는 15개 테이블·113개 컬럼의 초기 DDL입니다. PK·FK·UNIQUE·인덱스를 보존하고 JPA14개 테이블 외 기존 `box_offices`도 포함합니다. 회원·영화·리뷰 실제 행, 계정 생성·GRANT·DEFINER·DB 지정 구문은 없습니다. 신규 환경은 회원가입 및 별도 테스트 데이터 준비가 필요하며 기존 호스트 DB를 자동 복사하지 않습니다.

공식 MySQL 이미지가 **새 Volume을 처음 초기화할 때만** SQL을 적용합니다. 기존 Volume에는 파일 수정만으로 재적용되지 않습니다. 팀 합의에 따라 기본 `application.properties`의 `ddl-auto=create`도 `validate`로 한 줄 변경했습니다. 임시 재색인 허용 설정은 포함하지 않습니다. 이 설정은 스키마를 생성하지 않으므로 기존 팀 DB가 Entity와 일치하는지 별도로 확인해야 합니다. Docker에서는 신규 Volume 초기 DDL 적용 후 `ddl-auto=validate`, `spring.sql.init.mode=never`를 유지하고 create/create-drop으로 기존 데이터를 초기화하지 않습니다. 기존 OAuth/RAG 보완 SQL은 기존 테이블 변경용이므로 초기 DDL과 무조건 이어 붙이지 않습니다.

개인 개발환경에서 추출한 원본 DB의 `movie_cache.content_json`은 TEXT였고 JPA는 MEDIUMTEXT를 선언해 validate가 실패했습니다. 사용자 승인으로 **Docker 초기 DDL의 이 컬럼만 MEDIUMTEXT로 보정**했습니다. 로컬 DB와 Java Entity는 변경하지 않았습니다. Hibernate validate가 모든 FK·UNIQUE·인덱스의 동등성을 보장하는 것은 아닙니다.

MySQL healthcheck는 앱 계정으로 접속해 JPA14개 테이블을 확인합니다. 느린 최초 초기화에 대비해 start_period를180초로 늘렸고 새 격리 환경의 전체 준비를 약65초에 확인했습니다. 모든 디스크/부하에서 같은 시간이 보장되지는 않습니다. 스키마 파일 하나만 Git 공유를 허용하며 다른 SQL·덤프는 제외합니다.

## 5. Stub·Atlas 전환과 환경 분리

예제는 `DOCKER_RAG_ENGINE=stub`, `RAG_ENABLED=false`, `RAG_QUERY_ENABLED=false`입니다. Stub의 AI 흐름을 사용하려면 두 활성화 항목을 true로 설정하고 필요한 컨테이너를 재생성합니다. Stub은 메모리 색인·모의 답변이며 Atlas 장애 시 자동 대체되는 모드는 아닙니다. 재시작하면 메모리 색인은 사라져 원본 DB의 READY 상태와 달라질 수 있습니다. 이를 무조건 실제 Atlas READY로 해석하지 않습니다.

Atlas는 사용자가 `OPENAI_API_KEY`, `MONGODB_URI`, DB/컬렉션/인덱스와 접근 권한을 준비한 후 `DOCKER_RAG_ENGINE=atlas`로 전환합니다. 모델·차원·청킹·점수·타임아웃·일일 제한은 최상위 설정을 따릅니다. 현재 기본 임베딩은 text-embedding-3-small/1536차원이며 벡터 인덱스에는 embedding(cosine), reviewId·active 필터가 필요합니다. 자동 전체 재색인은 실행하지 않습니다. 이미 존재하는 리뷰의 초기 색인은 [RAG 문서](../docs/RAG.md)의 운영자 절차를 따르며 실제 임베딩은 유료 호출이 발생합니다.

```powershell
# .env의 엔진/활성화 항목 변경 후 필요한 서비스만 갱신합니다.
docker compose up -d --no-build --wait rag backend
```

독립 MySQL에서는 같은 reviewId가 다른 리뷰를 가리킬 수 있어 Atlas 컬렉션을 분리합니다. 로컬 개발은 `review_chunks`, Docker는 `DOCKER_MONGODB_COLLECTION=review_chunks_docker`와 `DOCKER_ATLAS_INDEX_NAME=review_vector_index`를 사용합니다. DB별 색인·삭제가 다른 환경에 영향을 주지 않게 한 결정입니다. 현재 무료 Search Index3개를 모두 사용하고 있으며 추가 인덱스는 생성하지 않았습니다. **AWS 운영 컬렉션 전환은 미확정**이며 AWS에서 RAG를 비활성화하면 Atlas를 사용하지 않을 수 있습니다. 독립 개발 DB와 운영 DB가 같은 컬렉션에 동시에 쓰지 않게 합니다.

## 6. IDE 실행과 환경변수 우선순위

- **Spring/IntelliJ**: 작업 디렉터리를 저장소 루트로 지정합니다. 공유 `.run/MOMO Backend root env.run.xml`을 선택하거나 기존 실행 구성의 작업 경로를 바꿉니다. Gradle 모듈명은 해당 IDE에서 실제 백엔드 모듈을 선택합니다. 기존 `spring.config.import`가 최상위 `.env`를 읽고 명시적 OS 환경변수·실행 인수가 우선합니다. Firebase 상대 경로도 이 작업 디렉터리를 기준으로 합니다. `docker` 프로필은 IDE에서 임의 활성화하지 않습니다. 작업 폴더를 저장소 루트로 맞춰야 같은 `config/...` 상대 경로를 읽습니다. 백엔드 폴더만 IDE 프로젝트로 열었더라도 실행 작업 폴더는 저장소 루트의 절대 경로로 지정합니다.
- **React/VS Code**: `momo-frontend`에서 `yarn start` 또는 `yarn build`. 로더가 루트 `.env`의 `REACT_APP_` 공개 변수만 읽고 이미 주입된 값이 우선합니다. 비밀값 전체를 프론트에 넘기지 않습니다.
- **FastAPI/PyCharm**: 기존 `MOMO-RAG` 작업 폴더에서 `.venv` 인터프리터로 `python -m uvicorn app:app --host 127.0.0.1 --port 8000 --workers 1`. `settings.py`가 실행 폴더와 무관하게 루트 `.env`를 읽습니다. 명시적 환경변수가 파일보다 우선합니다.

IDE용 localhost DB/RAG 주소·OAuth URI와 Docker의 mysql/rag DNS·8088 origin·Atlas 컬렉션은 별도 항목으로 관리합니다. 하위 중복 `.env`와 두 `.gitignore`를 제거하기 전에 로딩·값 충돌·제외 규칙 동등성을 확인했습니다. 서비스별 `.dockerignore`는 빌드 컨텍스트마다 필요해 유지합니다. 실제 `.env`와 Firebase JSON, IDE 개인 설정, PEM 개인키·로그·백업은 공유하지 않습니다.

**사용자 직접 확인**: 기존 IDE 실행 구성의 환경변수 오버라이드와 작업 디렉터리를 확인한 뒤 각 서버를 실행하고 기본 화면·로그인을 확인합니다. Spring 기동은 기존 로컬 DB에 연결될 수 있어 자동 검증에서 직접 실행하지 않았습니다. 설정만 읽는 Spring ConfigData 검사와 Docker validate는 통과했으며 IDE GUI 기동 완료와 구분합니다.

## 7. 재생성·데이터 보존 설계

Backend 재생성 후 Nginx가 이전 IP를 유지해502가 발생한 문제를 Docker DNS `127.0.0.11`과 Nginx `server ... resolve`, 공유 upstream zone으로 개선했습니다. `/api/`, `/ws/`, `/posters/` 경로·헤더는 유지했고 실제 Backend IP 변경 후 수동 reload 없이 API·WebSocket 복구를 확인했습니다. 단일 Backend 교체 중 일시 중단은 남으므로 무중단 배포를 보장하지 않습니다. FastAPI 교체 직후 Spring의 첫 요청 실패와 잠시 후 후속 복구 기록도 남아 있습니다.

| 저장 대상 | 보존 범위 |
|---|---|
| MySQL Named Volume | DB 스키마·회원·리뷰·토큰 등 DB 데이터 |
| 포스터 Named Volume | 포스터 물리 파일 |
| 채팅 이미지 Named Volume | 이미지 바이트만 보존; 접근 메타데이터는 RAM |
| Firebase 인증 Bind Mount | 호스트 파일을 읽기 전용 연결; 이미지에 포함하지 않음 |
| Atlas/Firebase Storage | 외부 저장소 유지, 컨테이너 종료와 별개 |
| 채팅 메시지·이미지 메타데이터·OAuth State·Caffeine | 재시작 시 초기화 가능한 메모리 상태 |
| RAG 메모리 호출 카운터·Stub 색인 | 재시작 시 초기화; 금전적 절대 상한 아님 |

물리 파일과 접근 메타데이터, DB 원본과 Atlas 파생 데이터는 같은 영속성 수준이 아닙니다. 재시작/재생성에서 DB·파일 해시 보존은 확인했지만 모든 데이터가 영구 보존된다고 표현하지 않습니다.

## 8. 검증 기록과 한계

2026-12-01의 기존 단계 기록: 기본 회귀87 PASS, OAuth 자동51 PASS와 사용자 실제 로그인 확인, 외부 영화 API·Firebase 실연동, Atlas/OpenAI 최초·수정 색인 및 세대 교체/삭제, 컨테이너 재생성·Volume 보존을 확인했습니다. 유료 실연동·사용자 수동 확인·Mock/Stub 검증은 구분합니다. 최초 임베딩4초 timeout2회는 세부 원인이 미확정이며 같은 정책으로 최소 보완 검증에 성공했습니다.

6단계 보완에서는 최신 소스 Docker 빌드3개(동일 입력 캐시 포함), 새 DB15테이블/113컬럼과 validate, 실제 Headless 브라우저의18088 로그인·API·WebSocket, Java RagClient→Stub ALL/MINE과 출처를 확인했습니다. C: 공간 부족/SIGBUS로 중단된 검증은 공간 확보 후 재개했으며 실패한 Volume도 보존했습니다. 검증용 Fixture를 정리하고 검증 컨테이너만 정지했습니다.

일반 GitHub Actions 테스트는 명시적 Stub/Mock과 H2/격리 DB를 사용합니다. 운영 MySQL·Atlas·OpenAI 실연동은 일반 CI와 분리하며 이번 Docker 작업은 신규 워크플로나 배포 CI/CD를 추가하지 않았습니다. 다만 기본 ddl-auto가create에서validate로 바뀌어 기존 Browser E2E의 빈 MySQL에서 자동 테이블 생성에 의존할 수 없으므로, 사용자 승인으로 **기존 browser-e2e.yml에 MySQL 준비 후·Spring 기동 전 001_schema.sql을 적용하는 단계만 추가**했습니다. 격리된 GitHub MySQL 서비스에만 적용하며 SQL 오류는 CI 실패로 처리합니다. 기존 실행 조건·테스트·검증 기준은 그대로입니다. 개인 저장소7단계의 Docker-only 사본에서는 Backend428 PASS/26 SKIP, Frontend219 PASS, Python80 PASS를 확인했습니다. 팀 main 기준 통합에서는 Backend428 PASS/26 SKIP, Python80 PASS, Frontend214 PASS/5 FAIL입니다. 실패5개는 기존 팀 AI 화면 문구와 AiAssistant.test.js의 선택자가 맞지 않는 문제이며 두 파일을 변경하지 않았습니다. 팀용 이미지3개 빌드와 별도 격리 환경의 validate·Firebase 읽기 전용 경로·실제 브라우저/API/WebSocket·Java RagClient→Stub 연결14개는 통과했습니다. MySQL 조건부25개와 RAG 실연동1개는 실행하지 않았습니다. 실제 IDE GUI 기동·새 GitHub Actions 실행과 구분합니다. 이미지 검사도 현재 비밀값·주요 산출물 중심으로 수행했으며 모든 과거 이력/레이어에 대한 전면 보안 감사는 아닙니다.

## 9. 점진적 업데이트 대상 (이번 범위 제외)

| 발견 배경·현재 문제 | 후속 개선 방향 |
|---|---|
| 없는 포스터의 NoResourceFoundException이500으로 변환됨 | 리소스 없음 응답과 공통 예외 처리 구분 |
| 포스터 미확보·다른 영화 후보 매칭 위험 | ID 매핑·후보 검증/갱신 흐름 보강, 정확도 측정 |
| 외부 API 예약 예산과 성공 호출 수가 다름 | 호출 제한·관측 지표 최적화, 공급자 quota와 구분 |
| 로컬 movie_cache TEXT와 JPA MEDIUMTEXT 불일치 | 별도 승인하에 기존 DB 자료형 정합성 검토 |
| 서버 재시작 시 공용 채팅 이력이 사라짐 | 채팅 영속화 검토 |
| 시간 기반 채팅 보관·자동 삭제 정책 없음 | 보관 기간 및 삭제 정책 결정 |
| 이미지 파일만 남고 RAM 메타데이터가 사라질 수 있음 | 고아 이미지 식별·정리 정책 |
| 현재 공용 팝업 채팅 | 독립 채팅방·채팅 페이지 검토 |
| 간헐적 임베딩 timeout의 세부 원인 미확정 | 네트워크/SDK 단계 진단 보완; 정책 임의 상향 제외 |
| RAG 비용 카운터가 재시작 시 초기화됨 | 프로세스 밖에 유지되는 호출/비용 제한 검토 |

## 10. AWS 배포 인수인계 (별도 작업)

**0순위는 실제 개인 결제 비용 방지, 1순위는 Micro1GiB 배포 검토**입니다. Free Plan 유지, 사용자 승인 없는 유료 전환·인스턴스 상향 금지. 핵심 기능과 로컬 Docker 전체 기능을 유지하며 AWS 전용 경량 구성·Backend/MySQL 최적화·AWS에서 RAG 비활성화를 검토합니다. 기존 기능을 영구 삭제하는 결정이 아닙니다.

이전 Windows Docker Desktop 한 시점 실측: Backend867.8MiB, MySQL445.7MiB, FastAPI109.4MiB, Frontend7.578MiB, 합계 약1.40GiB. JVM 실제 사용 Heap 약390MiB/확보605MiB, MySQL Buffer Pool128MiB/max_connections151. 시작/부하 전체의 상한이나 AWS Ubuntu 값이 아니며 **Micro1GiB 실행 적합성은 미검증**입니다.

AWS 단계에서는 비용·Free Plan 자격/기간/잔액 확인을 먼저 하고, OS/Docker 여유·메모리·디스크/로그·빌드 부담·CPU 크레딧·HTTPS·DB/Atlas 환경 분리를 검토합니다. EC2에서 직접 빌드하는 대신 사전 빌드 이미지를 실행하는 방안도 검토 대상입니다. 이번 단계에서 JVM/MySQL/캐시/RAG/API/의존성/메모리 상한 또는 AWS 설정은 변경하지 않았습니다.
