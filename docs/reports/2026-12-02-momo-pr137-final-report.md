# MOMO PR #137 이후 보안·운영·CI/CD 진행 보고서

- 작성일: 2026-12-02
- 저장소: https://github.com/madison-yoon/MOMO
- 범위: PR #137 준비·병합, main 검증, GHCR 게시, AWS 배포 시도, 리뷰 상세 API 후속 개선

## 1. 최종 요약

PR #137은 `b86aa25`로 main에 Squash Merge됐다. 이후 리뷰 상세의 반응 집계와 사용자 반응 조회를 단일 SQL/API 요청으로 통합하고, 배포 workflow의 EC2 ID 입력 경로를 Repository variable 우선·동명 Secret fallback으로 보강했다. 최종 main 커밋은 `50e1bfd3986b7418e654cb9fe15b5747aee82f6b`이다.

최종 커밋 `50e1bfd` 기준 Backend·Frontend·RAG 단위 테스트, Docker Compose Production Integration 및 t3.micro RAG 제한 검증, Browser E2E, CodeQL 3개 언어, GHCR 이미지 3종 게시가 모두 성공했다. AWS 자동 배포는 세 Repository 값이 Actions에 비어 있어 사전 검증에서 실패했다. AWS credential 구성과 SSM 호출은 실행되지 않았으므로 EC2 운영 배포는 미완료다.

## 2. PR #137 작업 범위

### 인증 및 CodeQL 보안 경고 9건

| 알림 | 대상 | 조치 |
|---|---|---|
| #1–#3 | `socialOAuthFlow.js` | OAuth 원문 state·계정 식별 정보의 Web Storage 저장 축소. state는 서버 쿠키 검증 흐름으로 이동하고 클라이언트에는 intent 및 불투명 세션 마커만 유지 |
| #4–#5 | `AxiosApi.js` | Access Token 메모리 보관. Refresh Token은 HttpOnly 쿠키로만 전달. 이전 localStorage 토큰 제거 |
| #6 | `ProfileEdit.js` | 닉네임 등 서버 프로필 정보의 중복 Web Storage 저장 제거 |
| #7–#8 | `completeLogin.js` | 로그인 사용자 식별 정보의 중복 저장 제거. Access Token 메모리 등록 계약으로 통일 |
| #9 | `SecurityConfig.java` | CSRF 전면 비활성화 대신 쿠키 기반 Refresh Token 재발급 POST에만 double-submit CSRF 검사 적용. Bearer API의 Stateless 계약 유지 |

Refresh Token은 JSON 응답에서 제외하고 `HttpOnly; SameSite=Lax` 쿠키로 제한했다. 브라우저 새로고침 시 쿠키로 Access Token을 메모리에 복원한다.

### 네트워크·배포 구조

- Docker Compose/AWS는 Nginx same-origin이므로 운영 CORS 허용 목록을 비운다. IDE에서 React와 Backend를 직접 별도 실행하는 개발용 CORS는 유지한다.
- WebSocket Origin 정책은 HTTP CORS와 별도로 설정한다.
- 중복 `.github/workflows/docker-publish.yml` 게시 경로를 없애고 `ci.yml`의 검증 후 단일 GHCR 게시 Job으로 통합했다.
- main CI의 GHCR 게시가 끝나야 workflow_run 기반 AWS SSM 배포가 시작되도록 구성했다.
- HTTPS 롤백 시 실제 Frontend 컨테이너 포트 바인딩을 기준으로 HTTPS/HTTP 모드를 판별하고 이를 회귀 테스트에 포함했다.

## 3. Git/PR 반영

| 항목 | 결과 |
|---|---|
| PR | [#137](https://github.com/madison-yoon/MOMO/pull/137) |
| 상태 | Merged (Squash) |
| 병합 커밋 | `b86aa253ced065554f7f02cf4d99fdd44c87b786` |
| 변경 파일 | 52 |
| 추가/삭제 | 약 +1,095 / -612 |
| 추가 PR | 없음. #137 하나로 작업·병합 |

PR 최종 SHA `8d3e1cb`에서 Backend Gradle, Frontend Test/Production Build, Python RAG, Docker Compose Production Integration/t3.micro, Browser E2E, Java·JavaScript/TypeScript·Python CodeQL, Gemini Code Review가 성공했다.

## 4. 병합 후 main 검증

PR #137 병합 후 main SHA `b86aa25`의 검증에 이어, 최종 main SHA `50e1bfd`에서도 아래 전체 검증이 다시 통과했다.

- Backend Gradle Test 및 executable JAR
- Frontend 테스트 및 Production Build
- Python RAG 테스트
- Docker Compose Production Integration: Flyway migration, Hibernate validate, MySQL healthcheck/schema preflight, Nginx API routing, signup/login, WebSocket 허용 Origin 101/외부 Origin 403, named volume·DB 보존
- t3.micro 제한 프로파일에서 RAG index/query 검증
- Browser E2E
- CodeQL Java/Kotlin, JavaScript/TypeScript, Python
- GitHub Pages 배포

## 5. GHCR 이미지 게시

main CI의 단일 게시 Job이 PR 병합 커밋 `b86aa25`와 후속 최종 커밋 `50e1bfd`에서 각각 성공했다. 최신 이미지 태그는 다음과 같다.

- `ghcr.io/madison-yoon/momo-backend:50e1bfd3986b7418e654cb9fe15b5747aee82f6b`
- `ghcr.io/madison-yoon/momo-frontend:50e1bfd3986b7418e654cb9fe15b5747aee82f6b`
- `ghcr.io/madison-yoon/momo-rag:50e1bfd3986b7418e654cb9fe15b5747aee82f6b`

## 6. AWS 배포 결과 및 차단 원인

- 최신 Deploy run: https://github.com/madison-yoon/MOMO/actions/runs/46844449871
- 실패 단계: `Validate deployment target and commit`
- Actions 로그의 빈 값: `EC2_INSTANCE_ID`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`
- 결과: AWS credentials 구성 skipped, SSM SendCommand skipped, SSM 결과 polling skipped

이 실행은 EC2에 접속하지 않았고 운영 서버를 변경하지 않았다. 로컬/EC2 `.env` 파일은 GitHub Actions runner에 자동으로 전달되지 않는다.

### 자동 배포 재개에 필요한 GitHub Actions 설정

GitHub 저장소 Settings → Secrets and variables → Actions에서 설정한다.

- Repository variable `AWS_EC2_INSTANCE_ID`: Sydney EC2 전체 Instance ID. 후속 workflow는 이를 우선 사용하고 동명 repository secret도 fallback으로 지원한다.
- Repository secret `AWS_ACCESS_KEY_ID`
- Repository secret `AWS_SECRET_ACCESS_KEY`

AWS 키 값은 채팅·문서·Git에 기록하지 않는다. IAM 권한은 SSM SendCommand/GetCommandInvocation, EC2 Instance Profile은 `AmazonSSMManagedInstanceCore`, SSM Agent 상태는 Online이어야 한다.

## 7. 리뷰 상세 중복 API 개선

리뷰 상세 화면에서 반응 집계와 로그인 회원의 반응 상태를 따로 조회하던 흐름을 통합했다. `GET /api/reviews/{reviewId}/reactions`가 집계와 viewer reaction을 하나의 SQL projection으로 반환하고 비회원은 `myReaction=null`을 받는다. 프론트엔드는 별도 `GET /reaction` 호출을 제거했다. Backend 서비스 테스트와 Frontend 화면 테스트를 추가했고, 최종 main SHA `50e1bfd`의 Backend Gradle·Frontend 테스트, Browser E2E, Docker 운영 통합이 모두 성공했다. 운영 실트래픽의 응답시간 전후 측정은 수행하지 않았다.

## 8. 기존 전달 목록 대비 상태

| 항목 | 상태 |
|---|---|
| IDE/Docker 기존 검증 | 기존 검증 유지, 반복 작업하지 않음 |
| AWS EC2 새 SHA 배포 | 미완료: Instance ID가 Actions에 전달되지 않아 SSM 이전 단계에서 중단 |
| DuckDNS/HTTPS/SSL | 기존 설정 유지, 새 배포 미실시. 다음 실갱신 주기 자동 갱신과 실제 rollback drill은 미검증 |
| MySQL/Backend/Frontend | 이전 운영 서비스는 유지. 새 main SHA가 운영 EC2에 적용됐다고 단정할 수 없음 |
| OAuth 3사 | authorize callback URL 200 확인 이력. 실계정 로그인·최초 가입·재로그인 왕복은 미검증 |
| Firebase | 코드 및 단위 테스트/읽기 전용 secret mount 확인. 운영 Storage 실업로드·조회·삭제는 미검증 |
| WebSocket | CI Nginx handshake 101/403 통과. 실제 운영 사용자 인증 채팅 송수신은 미검증 |
| Atlas/RAG | Stub/Mock Atlas 및 t3.micro 테스트 통과. 운영 Atlas collection/index 실연동·색인·질의는 미실행 |
| API 중복/리뷰 성능 | 리뷰 상세 reaction 조회를 단일 SQL/API로 통합했고 최신 main CI 통과. 운영 실트래픽 성능 측정은 미실시 |
| CodeQL 9건 | 코드 수정 및 3개 언어 분석 통과. 기존 Security UI 알림 종료 개수는 마지막 화면 확인 필요 |
| 중복 이미지 게시 | 단일 GHCR 게시 Job으로 통합, 이미지 3종 게시 성공 |
| HTTPS 롤백 | 코드·회귀 테스트 수정, CI 통과. 실제 운영 EC2 롤백 리허설은 미실시 |
| Backend 장기 안정성 | t3.micro bounded RAG 테스트 통과. soak/장시간 메모리 추이는 미검증 |

## 9. 로컬 Git 동기화 명령 (Git Bash)

```bash
cd /d/dev/MOMO

git status --short --branch
git fetch origin --prune
git switch main
git pull --ff-only origin main

git log -1 --oneline
git status --short --branch
```

PR #137 작업 브랜치를 로컬에서 정리하려면 main 동기화를 확인한 뒤 실행한다.

```bash
git branch -D security/codeql-sensitive-client-storage
git fetch origin --prune
git status --short --branch
```

최종 원격 main HEAD는 `50e1bfd3986b7418e654cb9fe15b5747aee82f6b`이다. GitHub에서 원격 main으로 커밋됐으므로 로컬 동기화는 Pull이며 별도 Push는 필요하지 않다. 로컬 변경이 표시되면 먼저 백업/커밋하고 `git reset --hard`로 임의 삭제하지 않는다.

## 10. 운영 보호 원칙

- AWS Region `ap-southeast-2`, 기존 EC2 `t3.micro` 사양을 유지한다.
- 운영/로컬 `.env`, Firebase JSON, JWT/AWS 키, SSL private key는 Git에 추가하지 않는다.
- 운영 DB, Flyway history, named volume, cache, poster/chat image volume을 초기화하지 않는다.
- 새 main SHA 배포 후 실제 HTTPS, OAuth, Firebase, WebSocket, Atlas RAG 및 SSM 결과를 별도 증거로 확인한다.


## 11. 최종 main 검증 링크와 배포 차단

- 최종 main Build/Test 및 GHCR 게시: https://github.com/madison-yoon/MOMO/actions/runs/46842804974 — Success
- 최종 main Browser E2E: https://github.com/madison-yoon/MOMO/actions/runs/46842805015 — Success
- 최종 main CodeQL: https://github.com/madison-yoon/MOMO/actions/runs/46842804975 — Success
- 최종 main Pages: https://github.com/madison-yoon/MOMO/actions/runs/46842806022 — Success
- 최종 main Deploy 시도: https://github.com/madison-yoon/MOMO/actions/runs/46844449871 — Failure (세 Actions 값이 비어 사전 검증에서 중단)

GitHub Code Scanning의 기존 알림 9건이 UI에서 모두 Closed로 바뀌었는지는 이 작업에서 직접 조회할 수 없었다. 코드 수정 및 최신 CodeQL 분석 성공은 확인했으나, 알림 수동 dismiss나 미확인 자동 종료 주장은 하지 않는다.
