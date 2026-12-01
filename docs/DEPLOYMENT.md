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

운영 배포는 기존 MOMO의 `users`, `reviews`, `movies` 테이블을 먼저 확인한다. 기존 스키마가 확인되면 Flyway가 기준 버전 `20261130`으로 1회 baseline을 기록하고 그 이후 버전 마이그레이션만 적용한다. 빈 DB나 잘못된 DB는 baseline 전에 거부한다. 현재 버전 마이그레이션은 OAuth 식별 컬럼·고유 인덱스, RAG 리뷰 색인 컬럼, 영화 row_version을 보완한다. 마이그레이션 후 별도 사전검사가 전체 필수 컬럼과 제약을 확인하고, Hibernate `validate`가 전체 JPA 매핑을 검증한다. 운영에서 Hibernate `update/create`는 허용하지 않는다.

운영 데이터가 있는 환경에서 `docker compose down -v`를 실행하지 않는다. 이 명령은 MySQL과 파일 영속 볼륨을 삭제한다.

운영 배포 및 DB 이전 절차는 [AWS EC2 배포 가이드](AWS_DEPLOYMENT.md)를 따른다.

## React API 주소

로컬 React 개발은 `REACT_APP_API_BASE_URL=http://localhost:8111`을 사용한다. 운영 빌드는 Nginx와 동일한 출처를 사용하도록 빈 문자열로 빌드 인자를 전달한다. 이때 REST는 `/api`, WebSocket은 현재 브라우저의 `ws://` 또는 `wss://` 주소를 사용한다.
