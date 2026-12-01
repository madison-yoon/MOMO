# MOMO 로컬 환경 및 저장소 구성

## 저장소 구조

MOMO는 루트 Git 저장소 하나로 관리한다. `momo-backend`, `momo-frontend`, `MOMO-RAG`는 하위 애플리케이션 디렉터리이며 별도 Git 저장소나 서브모듈로 두지 않는다.

현재 원격 저장소에는 Git 서브모듈과 `.gitmodules`가 없다. 루트 `.git`은 유지해야 한다. 하위 폴더에 과거 개별 clone에서 남은 `.git` 메타데이터가 로컬에 있을 때만 정리 스크립트를 실행한다.

PowerShell에서 MOMO 저장소 루트 기준으로 실행하면 세 하위 폴더에 남아 있는 기존 Git 메타데이터를 바로 삭제한다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\remove-nested-git.ps1
```

대상은 `momo-backend/.git`, `momo-frontend/.git`, `MOMO-RAG/.git`뿐이다. 해당 하위 저장소의 독립 Git 이력은 제거하고 소스 파일은 유지한다. MOMO 전체 저장소를 관리하는 루트 `.git`은 보존한다.

## 환경변수 파일 하나로 통합

기존 프로젝트를 루트 .env 통합 구조로 옮기는 경우 PowerShell에서 MOMO 저장소 루트 기준으로 먼저 실행한다.

```powershell
powershell -ExecutionPolicy Bypass -File .\\scripts\\merge-env-files.ps1
```

이 스크립트는 루트 및 기존 백엔드·프런트엔드·RAG .env를 읽어 루트 `.env.example`의 키 순서로 통합한다. 값이 충돌하면 중단하고 원본 파일을 보존한다. 통합에 성공하면 기존 파일을 저장소 밖 `momo-env-backup-<timestamp>`에 백업한 뒤 하위 .env만 삭제한다. 백업 폴더는 Git 저장소 밖에 생성되며 실제 비밀값을 출력하지 않는다.

새 환경을 만드는 경우에는 저장소 루트에서 `.env.example`을 `.env`로 복사한다. 기존에 사용하던 DB 주소·계정·비밀번호·JWT 서명키와 외부 API 키를 루트 `.env`에 입력한다. Firebase 서비스 계정 파일은 `FIREBASE_CREDENTIALS_HOST_PATH`가 가리키는 경로에 둔다(기본 예시는 `momo-backend/config/firebase-service-account.json`). 이 파일은 Git에 커밋하지 않는다. 백엔드·RAG 전용 .env는 사용하지 않는다. 실제 `.env`는 로컬과 서버에 각각 생성하며 저장소에 올리지 않는다.

Spring Boot는 프로젝트 루트 또는 `momo-backend` 작업 디렉터리에서 실행해도 루트 `.env`를 읽는다. FastAPI는 `MOMO-RAG` 작업 디렉터리에서 실행하며 `../.env`를 읽는다. Docker Compose는 프로젝트 루트의 동일한 `.env`에서 변수를 치환한다.

`SERVICE_TOKEN` 하나를 Spring Boot와 FastAPI가 공유한다. 백엔드 RAG 클라이언트는 `RAG_SERVICE_TOKEN`이 별도로 지정되지 않으면 `SERVICE_TOKEN`을 사용한다.

## 데이터베이스 스키마

루트 `.env.example`의 기본값은 `SPRING_JPA_HIBERNATE_DDL_AUTO=validate`다. Hibernate는 엔티티와 DB 스키마를 검증만 하며 DDL을 변경하지 않는다. DB 변경은 `momo-backend/src/main/resources/db/migration`의 Flyway 버전 마이그레이션만 수행한다. 테스트 프로파일은 H2 격리 스키마를 사용하며 Flyway를 비활성화한다.

운영 Compose는 기존 EC2 호스트 MySQL이나 외부 MySQL에 직접 연결하지 않고, 별도 MySQL 8.4 컨테이너와 `momo-mysql-data` 영속 볼륨을 사용한다. 기존 로컬 `momo_db`를 운영에 가져갈 때는 백업 덤프를 새 MySQL 컨테이너에 복원한다. 운영 데이터 이전 전에 DB 주소·계정뿐 아니라 수동 SQL 마이그레이션 적용 여부를 확인한다.

운영 컨테이너 보안 경계는 다음과 같다.

- MySQL은 `momo-data` internal 네트워크에만 연결되고 호스트 포트를 공개하지 않는다.
- Backend는 애플리케이션 네트워크와 DB 전용 네트워크에 모두 연결한다.
- Frontend와 RAG는 애플리케이션 네트워크만 사용한다.
- Backend와 RAG는 read-only root filesystem, 제한된 `/tmp`, Linux capability 제거, `no-new-privileges`로 실행한다.
- Frontend는 UID 101의 unprivileged Nginx로 실행하며 컨테이너 8080 포트만 사용한다. 외부 포트 80/443은 Compose가 연결한다.

기존 DB를 업데이트하는 일반 운영 배포는 MOMO의 `users`, `reviews`, `movies` 테이블을 먼저 확인한다. 기존 무이력 스키마는 백업·사전검사와 승인된 baseline 설정/절차에 따라 기준 버전 `20261130`을 1회 기록하고 이후 V Migration을 적용한다. 이미 이력이 있으면 미적용 V만 실행한다. 빈 DB나 잘못된 DB는 baseline 전에 거부한다. 현재 버전 마이그레이션은 OAuth 식별 컬럼·고유 인덱스, RAG 리뷰 색인 컬럼, 영화 row_version을 보완한다. 마이그레이션 후 별도 사전검사가 전체 필수 컬럼과 제약을 확인하고, Hibernate `validate`가 전체 JPA 매핑을 검증한다. 운영에서 Hibernate `update/create`는 허용하지 않는다.

운영 데이터가 있는 환경에서 `docker compose down -v`를 실행하지 않는다. 이 명령은 MySQL과 파일 영속 볼륨을 삭제한다.

신규 AWS 설치만 `bash server/scripts/deploy.sh <40자리-SHA> --initialize-empty-db <MYSQL_DATABASE>`를 사용한다. 명시한 DB 식별자·완전히 빈 스키마·배포 이력/Backend 부재를 확인한 후 자동 baseline=false로 B+V를 적용한다. 이후 업데이트는 기존 SHA 단일 인자 명령을 사용한다. 기존 DB 검사나 Micro CPU/RAM/JVM/MySQL 제한을 우회하지 않는다. 자세한 실패·재실행 절차는 [DB 관리](DATABASE.md)를 따른다.

운영 배포 및 DB 이전 절차는 [AWS EC2 배포 가이드](AWS_DEPLOYMENT.md)를 따른다.

## React API 주소

로컬 React 개발은 `REACT_APP_API_BASE_URL=http://localhost:8111`을 사용한다. 운영 빌드는 Nginx와 동일한 출처를 사용하도록 빈 문자열로 빌드 인자를 전달한다. 이때 REST는 `/api`, WebSocket은 현재 브라우저의 `ws://` 또는 `wss://` 주소를 사용한다.


## 로컬 Compose 실행 기준

기본 `docker-compose.yml`의 공개 주소는 `http://localhost:8088`이며 loopback에만 바인딩합니다. 포트 매핑은 호스트8088→Nginx8080이고, Frontend Healthcheck도 내부8080을 검사합니다. 운영 Compose의80/443과 Micro 자원 설정은 변경하지 않습니다.

`WEB_PORT`로 외부 포트를 바꿀 수 있습니다. `MOMO_PUBLIC_URL`을 명시했다면 같은 포트의 공개 origin으로 맞추며 끝에 `/`를 붙이지 않습니다. 공개 origin을 생략하면 `http://localhost:<WEB_PORT>`를 사용합니다. 로컬 Docker의 CORS와 세 공급자의 `/oauth/kakao`, `/oauth/naver`, `/oauth/google`은 이 origin에서 파생합니다. IDE용 공급자 URI와 실제.env는 자동 변경하지 않으며 Frontend는 same-origin 설정을 유지합니다. 공급자 콘솔에도 사용할 공개 콜백 URI가 등록돼 있어야 합니다.

실제.env를 편집하지 않고 로컬 실행 값을 지정하려면 현재 PowerShell 세션에서 `WEB_PORT=8088`, `MOMO_PUBLIC_URL=http://localhost:8088`을 환경변수로 지정할 수 있습니다. 기존 파일이나 실행 환경에 명시한 값은 기본값보다 우선합니다.

기본 Hibernate 정책은 `validate`입니다. Flyway는 유지하며 기본 로컬 Compose에서는 `SPRING_FLYWAY_BASELINE_ON_MIGRATE=false`로 기존 DB의 baseline 자동 등록을 막습니다. 이미 이력이 있는 DB의 버전 마이그레이션 동작은 유지합니다. 이력이 없는 기존 DB는 팀의 사전 점검·명시적 baseline 절차를 먼저 거쳐야 합니다. 빈 DB는 `B20261130`과 기존 두 V Migration으로 초기화합니다. [DB 관리 절차](DATABASE.md)를 따릅니다.

FastAPI는 실행 작업 폴더와 무관하게 settings.py 위치를 기준으로 루트.env를 읽습니다. 기존 worker·모델·예산·timeout 설정과 명시적 환경변수 우선순위는 유지합니다.


## RAG 환경별 색인 대상

독립적인 MySQL은 같은 reviewId를 서로 다른 리뷰에 사용할 수 있습니다. 색인·수정·삭제 대상 Atlas 컬렉션을 원본 MySQL 환경과 일대일로 대응시킵니다.

| 실행 환경 | 원본 MySQL | Engine | Atlas DB / 컬렉션 / 인덱스 참조 |
|---|---|---|---|
| 로컬 IDE | 기존 개발 DB | Stub 또는 Atlas | `MONGODB_DB` / `MONGODB_COLLECTION` / `ATLAS_INDEX_NAME` (예제: momo_rag / review_chunks / review_vector_index) |
| 기본 로컬 Compose | `mysql:3306`의 독립 `DOCKER_MYSQL_DATABASE` (기본 momo_docker), 전용 로컬 Volume | Stub 또는 Atlas | `MONGODB_DB` / `DOCKER_MONGODB_COLLECTION` / `DOCKER_ATLAS_INDEX_NAME` (기본: momo_rag / review_chunks_docker / review_vector_index) |
| 일반 CI | 격리 테스트 DB | Stub/Mock | 실제 Atlas 사용 안 함 |
| 운영 Compose | 운영 MySQL 컨테이너 | 선택적 rag 프로필, Stub 또는 Atlas | `PROD_MONGODB_DB` / `PROD_MONGODB_COLLECTION` / `PROD_ATLAS_INDEX_NAME` (DB 기본 momo_rag, 컬렉션·인덱스는 미확정) |

Compose는 환경 전용 이름을 FastAPI의 표준 `MONGODB_DB`, `MONGODB_COLLECTION`, `ATLAS_INDEX_NAME`으로 매핑합니다. FastAPI 코드에서 Docker 전용 변수명을 중복 해석하지 않습니다. URI·API 키·서비스 토큰은 기존 변수와 주입 정책을 유지합니다. 실제 `.env`는 사용자가 준비하고 명시적인 환경변수가 파일보다 우선합니다.

기본 Compose는 로컬 전용 MySQL 서비스와 `momo-local-mysql-data` Volume을 사용하며 호스트 DB에 연결하지 않습니다. 기존 `DOCKER_DB_URL`은 더 이상 사용하지 않습니다. `DOCKER_DB_USERNAME`, `DOCKER_DB_PASSWORD`, `DOCKER_MYSQL_ROOT_PASSWORD`를 별도로 준비합니다. IDE와 Docker의 원본 DB 및 Atlas 컬렉션 대응을 유지해야 하며, 환경별 데이터 이동은 자동 수행하지 않습니다.

운영 Compose에서 대상 컬렉션·인덱스를 생략하면 빈 값이 전달됩니다. Stub 실행에는 문제가 없지만 Atlas 모드는 Settings 검증에서 기동을 거부하며 개발 대상 기본값으로 돌아가지 않습니다. 잘못된 Engine과 필수 SERVICE_TOKEN 검증, URI·OpenAI 키의 기존 엔진 검증은 유지합니다. 설정 오류 문자열에는 입력값을 표시하지 않습니다.

Atlas 인덱스는 컬렉션에 종속됩니다. 같은 `review_vector_index`라는 이름을 새 컬렉션에 지정하는 것만으로 기존 인덱스를 사용할 수 없습니다. 선택한 컬렉션에 해당 인덱스가 실제로 존재하고 embedding 차원 및 reviewId/active 필터 정의가 맞는지 연결 승인 후 확인해야 합니다. 이번 통합은 컬렉션·인덱스 생성이나 데이터 이전을 수행하지 않습니다.

향후 운영에서 기존 `review_chunks_docker` 재사용을 검토할 수 있으나, 테스트 데이터 정리·운영 MySQL 대응 확인·로컬 Docker 쓰기 중단이 선행 조건입니다. 독립 로컬 DB와 운영 DB가 같은 컬렉션에 동시에 쓰면 안 됩니다. 설정만으로 다른 프로세스의 잘못된 대상 지정까지 자동 감지하지는 못합니다. 운영용 변수는 반드시 명시적으로 지정하고 배포 전 검토합니다.

검색 정책은 변경하지 않았습니다. 현재 팀 기준 코드·Compose·예제의 MIN_SCORE 기본값은 0.78이며 요청 기준 0.68과 차이가 있습니다. 실제 환경변수에 0.68이 지정되어 있으면 해당 값이 우선하며 실제 .env는 자동 변경하지 않습니다. 기본값을 임의 보정하지 않았으며 정책 변경은 별도 결정 사항입니다. 모델·차원·청킹·재작성 1회·한도·timeout·API 계약도 유지합니다.
