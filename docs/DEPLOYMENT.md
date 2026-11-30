# MOMO 로컬 환경 및 저장소 구성

## 저장소 구조

MOMO는 루트 Git 저장소 하나로 관리한다. `momo-backend`, `momo-frontend`, `MOMO-RAG`는 하위 애플리케이션 디렉터리이며 별도 Git 저장소나 서브모듈로 두지 않는다.

현재 원격 저장소에는 Git 서브모듈과 `.gitmodules`가 없다. 루트 `.git`은 유지해야 한다. 하위 폴더에 과거 개별 clone에서 남은 `.git` 메타데이터가 로컬에 있을 때만 정리 스크립트를 실행한다.

PowerShell에서 저장소 루트 기준으로 먼저 탐지만 한다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\remove-nested-git.ps1
```

출력 내용을 확인한 뒤 하위 저장소의 별도 커밋 이력이 더 이상 필요할 때만 다음 명령을 실행한다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\remove-nested-git.ps1 -Apply
```

이 스크립트는 세 하위 디렉터리의 `.git` 메타데이터만 대상으로 한다. 소스 파일은 삭제하지 않는다. 루트 `.git`은 절대 삭제하지 않는다.

## 환경변수 파일 하나로 통합

1. 저장소 루트에서 `.env.example`을 `.env`로 복사한다.
2. 기존에 사용하던 DB 주소·계정·비밀번호·JWT 서명키와 외부 API 키를 루트 `.env`에 입력한다.
3. Firebase 서비스 계정 파일은 `config/firebase-service-account.json`에 둔다. 이 파일은 Git에 커밋하지 않는다.
4. 백엔드와 RAG 폴더의 개별 `.env.example`은 사용하지 않는다.
5. 실제 `.env`는 로컬과 서버에 각각 생성하며 저장소에 올리지 않는다.

Spring Boot는 프로젝트 루트 또는 `momo-backend` 작업 디렉터리에서 실행해도 루트 `.env`를 읽는다. FastAPI는 `MOMO-RAG` 작업 디렉터리에서 실행하며 `../.env`를 읽는다. Docker Compose는 프로젝트 루트의 동일한 `.env`에서 변수를 치환한다.

`SERVICE_TOKEN` 하나를 Spring Boot와 FastAPI가 공유한다. 백엔드 RAG 클라이언트는 `RAG_SERVICE_TOKEN`이 별도로 지정되지 않으면 `SERVICE_TOKEN`을 사용한다.

## 데이터베이스 스키마

기본값은 `SPRING_JPA_HIBERNATE_DDL_AUTO=update`다. Hibernate가 엔티티 변경을 DB 스키마에 반영하지만, 백업이나 스키마 검토를 대체하지는 않는다. 운영 DB에 연결하기 전에 백업을 확보하고 변경될 스키마를 확인한다. CI 테스트는 격리된 DB에서 실행한다.

기존 운영 DB로 첫 연결할 때는 기존 DB 주소와 계정, JWT 서명키를 그대로 사용한다. 데이터 초기화, DB 볼륨 교체, `docker compose down -v`를 실행하지 않는다.

## React API 주소

로컬 React 개발은 `REACT_APP_API_BASE_URL=http://localhost:8111`을 사용한다. 운영 빌드는 Nginx와 동일한 출처를 사용하도록 빈 문자열로 빌드 인자를 전달한다. 이때 REST는 `/api`, WebSocket은 현재 브라우저의 `ws://` 또는 `wss://` 주소를 사용한다.
