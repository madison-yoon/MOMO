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

1. 저장소 루트에서 `.env.example`을 `.env`로 복사한다.
2. 기존에 사용하던 DB 주소·계정·비밀번호·JWT 서명키와 외부 API 키를 루트 `.env`에 입력한다.
3. Firebase 서비스 계정 파일은 `FIREBASE_CREDENTIALS_HOST_PATH`가 가리키는 경로에 둔다(기본 예시는 `momo-backend/config/firebase-service-account.json`). 이 파일은 Git에 커밋하지 않는다.
4. 백엔드와 RAG 폴더의 개별 `.env.example`은 사용하지 않는다.
5. 실제 `.env`는 로컬과 서버에 각각 생성하며 저장소에 올리지 않는다.

Spring Boot는 프로젝트 루트 또는 `momo-backend` 작업 디렉터리에서 실행해도 루트 `.env`를 읽는다. FastAPI는 `MOMO-RAG` 작업 디렉터리에서 실행하며 `../.env`를 읽는다. Docker Compose는 프로젝트 루트의 동일한 `.env`에서 변수를 치환한다.

`SERVICE_TOKEN` 하나를 Spring Boot와 FastAPI가 공유한다. 백엔드 RAG 클라이언트는 `RAG_SERVICE_TOKEN`이 별도로 지정되지 않으면 `SERVICE_TOKEN`을 사용한다.

## 데이터베이스 스키마

루트 `.env.example`의 기본값은 `SPRING_JPA_HIBERNATE_DDL_AUTO=validate`다. Hibernate가 엔티티와 기존 DB 스키마의 일치 여부만 확인하며 DDL을 변경하지 않는다. 로컬 개발에서 스키마 자동 변경이 꼭 필요하면 격리된 개발 DB에서만 `update`를 명시적으로 사용한다. 운영 Compose는 `validate`를 기본으로 하며, OAuth·RAG·영화 버전 관련 수동 SQL은 백업과 대상 확인 후 별도로 적용한다. CI 테스트는 격리된 DB에서 실행한다.

운영 Compose는 기존 EC2 호스트 MySQL이나 외부 MySQL에 직접 연결하지 않고, 별도 MySQL 8.4 컨테이너와 `momo-mysql-data` 영속 볼륨을 사용한다. 기존 로컬 `momo_db`를 운영에 가져갈 때는 백업 덤프를 새 MySQL 컨테이너에 복원한다. 운영 데이터 이전 전에 DB 주소·계정뿐 아니라 수동 SQL 마이그레이션 적용 여부를 확인한다.

운영 배포 스크립트는 MySQL이 healthy인지만 확인하지 않는다. OAuth 식별 컬럼·고유 인덱스, RAG 리뷰 색인 컬럼, 영화 row_version까지 필수 스키마를 검사하고 불일치하면 애플리케이션 배포를 중단한다. 운영에서는 `SPRING_JPA_HIBERNATE_DDL_AUTO=validate`만 허용한다.

운영 데이터가 있는 환경에서 `docker compose down -v`를 실행하지 않는다. 이 명령은 MySQL과 파일 영속 볼륨을 삭제한다.

운영 배포 및 DB 이전 절차는 [AWS EC2 배포 가이드](AWS_DEPLOYMENT.md)를 따른다.

## React API 주소

로컬 React 개발은 `REACT_APP_API_BASE_URL=http://localhost:8111`을 사용한다. 운영 빌드는 Nginx와 동일한 출처를 사용하도록 빈 문자열로 빌드 인자를 전달한다. 이때 REST는 `/api`, WebSocket은 현재 브라우저의 `ws://` 또는 `wss://` 주소를 사용한다.
