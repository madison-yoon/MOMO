# MOMO 운영 런북

이 문서는 EC2 단일 인스턴스 운영에서 서비스 상태 확인, 배포·롤백, 백업·복구, 장애 대응 순서를 정의한다. 실제 운영에서는 비밀값을 출력하지 않고, 모든 변경은 Git SHA와 실행 결과를 기록한다.

## 1. 기본 운영 원칙

- 공개 진입점은 Nginx의 HTTP 80, 도메인·인증서를 적용한 이후에는 HTTPS 443뿐이다.
- MySQL 3306, Spring Boot 8111, RAG 8000은 호스트 포트로 공개하지 않는다.
- DB 변경은 검토된 Flyway 마이그레이션으로만 적용하고 Hibernate는 `validate`로 검증한다.
- 컨테이너 교체·재시작과 DB/업로드 파일 백업을 구분한다. named volume이 있다고 백업이 완료된 것은 아니다.
- 운영 DB 또는 파일 볼륨을 삭제하는 `docker compose down -v`는 사용하지 않는다.
- 배포 SHA, 실패 원인, 실제 복구 결과를 작업 이력에 기록한다.

## 2. EC2 리소스 프로파일

운영 서버의 .env에는 MOMO_EC2_PROFILE을 반드시 기록한다.

- micro: 1 GiB급 EC2 전용. Compose 메모리 제한을 낮추고 RAG 컨테이너를 실행하지 않는다. Swap 512 MiB 이상(권장 1 GiB)이 없으면 배포 스크립트가 중단한다.
- standard: 최소 2 GiB RAM. RAG_ENABLED=true일 때만 rag 프로파일을 추가로 실행한다.

micro 인스턴스에서 RAG_ENABLED=true를 사용하지 않는다. micro 프로파일은 저동시성·검증용 절충 구성이며 지속적인 Swap 사용은 성능 저하 신호다. Swap이 계속 사용되거나 OOM이 발생하면 더 큰 인스턴스로 전환한다.

프로파일과 실제 자원을 확인한다.

```bash
grep '^MOMO_EC2_PROFILE=' .env
free -h
swapon --show
docker stats --no-stream
```

## 3. 상태 점검

EC2에서 저장소 루트로 이동한다.

```bash
cd /opt/momo
docker compose --env-file .env -f docker-compose.deploy.yml ps
```

개별 서비스 로그는 필요한 범위만 확인한다. 비밀번호·토큰·개인정보가 노출될 수 있으므로 로그를 공유하기 전 반드시 검토한다.

```bash
docker compose --env-file .env -f docker-compose.deploy.yml logs --since=15m --tail=200 backend
docker compose --env-file .env -f docker-compose.deploy.yml logs --since=15m --tail=100 frontend
docker compose --env-file .env -f docker-compose.deploy.yml logs --since=15m --tail=100 mysql
docker compose --env-file .env -f docker-compose.deploy.yml logs --since=15m --tail=100 rag
```

호스트 자원과 볼륨 사용량을 확인한다.

```bash
df -h
free -h
docker stats --no-stream
docker system df
docker volume ls
```

정리되지 않은 컨테이너·이미지·볼륨을 무조건 prune하지 않는다. 특히 운영 MySQL, 포스터, 채팅 이미지 볼륨은 서비스 데이터다.

## API CORS와 WebSocket Origin

- Docker/AWS: 브라우저는 Nginx와 같은 출처로 통신하므로 `MOMO_CORS_ALLOWED_ORIGINS`는 비워 둔다.
- IDE 분리 실행: React 개발 서버가 Backend에 직접 호출할 때만 React 주소를 CORS 허용 목록에 넣는다.
- WebSocket: `MOMO_WEBSOCKET_ALLOWED_ORIGINS`는 별도 설정이며 Docker Compose에서 `MOMO_PUBLIC_URL`을 기준으로 적용한다. 운영 HTTPS에서는 공개 도메인만 허용한다.

## 4. 배포

1. PR에서 CI가 통과한 변경을 main에 반영한다.
2. main push 시 GitHub Actions가 Backend/RAG/Frontend 테스트와 Docker 통합·micro 프로파일 검증을 수행한다.
3. 모든 검증이 성공해야 별도 권한의 `publish-images` Job이 같은 커밋 SHA로 GHCR 이미지 3개를 한 번 게시한다. 이 Job은 CI workflow 완료 전에 끝나므로 Deploy workflow가 이미지 게시보다 먼저 시작되지 않는다.
4. 이미지 게시를 포함한 CI workflow가 성공으로 끝나면 Deploy workflow가 시드니 EC2에 SSM 명령을 전달한다.
5. EC2는 해당 SHA로 저장소를 전환한 뒤 `server/scripts/deploy.sh <SHA>`를 실행한다. GitHub Actions는 SSM 최종 실행 결과까지 확인한다.
6. 배포가 실패하면 Actions 로그와 SSM 표준 출력/오류를 확인한다. 배포 스크립트가 애플리케이션 롤백을 수행했는지, DB 마이그레이션 상태가 어떤지 별도로 확인한다.

긴급 수동 배포만 다음 명령을 사용한다.

```bash
bash server/scripts/deploy.sh <40자리-main-commit-sha>
```

GitHub Actions Repository secrets에는 `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_EC2_INSTANCE_ID`가 필요하다. `AWS_EC2_INSTANCE_ID`는 `i-` 뒤에 8자리 또는 17자리 소문자 16진수가 오는 전체 EC2 Instance ID여야 한다. Name·IPv4·ARN을 입력하면 검증 단계에서 중단된다. AWS 리전은 `ap-southeast-2`이며, IAM 사용자는 지정 EC2 대상 SSM SendCommand와 명령 결과 조회 권한을 가져야 한다. EC2는 SSM 관리형 인스턴스로 온라인이어야 한다.

최초 빈 DB 설치에만 `deploy.sh <SHA> --initialize-empty-db <DB명>`을 명시한다. DB 식별자·빈 스키마·이력/Backend 부재 확인을 통과해야 하며 초기화 실행에서 자동 baseline을 끈다. 성공 후에는 일반 배포를 사용하고, 실패한 부분 스키마는 자동 삭제/repair하지 않는다. [DB 관리](DATABASE.md)를 따른다.

배포 스크립트는 이미지 pull, MySQL baseline preflight, Flyway, Hibernate validate, DB schema preflight, 서비스 healthcheck, Nginx/API smoke test 순으로 실행한다. 성공 SHA는 `server/scripts/.deploy-state`에 권한 0600으로 기록한다.

## 5. 배포 실패와 애플리케이션 롤백

- 이미지 pull 또는 Compose 사전검사가 실패하면 기존 컨테이너는 변경하지 않는다.
- 새 backend가 healthcheck를 통과하지 못하면 직전 성공 SHA를 재기동한다.
- 최초 배포라 직전 성공 SHA가 없으면 애플리케이션을 중지하고 named volume은 보존한다.
- 로그와 Flyway 실행 이력을 확인한다. 실패한 마이그레이션을 수동으로 지우거나 flyway history 행을 임의 수정하지 않는다.
- DB 스키마가 새 버전과 호환되지 않으면 애플리케이션 rollback만으로 해결된다고 가정하지 않는다. 필요하면 별도 DB restore 절차를 검토한다.

현재 스크립트의 자동 rollback은 이미지/애플리케이션 버전을 이전 SHA로 복구하는 기능이다. 모든 DB 변경을 역방향으로 되돌리는 자동 down-migration 기능은 제공하지 않는다. 운영 마이그레이션은 가능한 한 backward-compatible add/change 방식으로 설계하고, 파괴적 변경은 별도 승인·백업·복구 계획을 요구한다.

## 6. 백업과 복구

백업은 systemd timer를 통해 매일 실행한다. 마지막 실행 상태와 다음 실행 시각을 확인한다.

```bash
systemctl status momo-backup.timer --no-pager
systemctl list-timers momo-backup.timer
journalctl -u momo-backup.service --since today --no-pager
```

수동 실행:

```bash
sudo systemctl start momo-backup.service
sudo systemctl status momo-backup.service --no-pager
```

복구는 운영 DB 및 파일 볼륨을 백업 시점으로 덮어쓰는 파괴적 작업이다. 세 백업 파일과 SHA-256 manifest를 확인하고, 서비스 중단과 복구 승인 후에만 `server/scripts/restore.sh`를 실행한다. 복구 후 backend readiness, schema checker, frontend smoke test와 실제 로그인·이미지 조회를 확인한다.

백업 성공 로그만으로 복구 가능성이 증명되지는 않는다. 정기적으로 격리된 복구 환경에서 복구 리허설을 수행하고 소요 시간과 누락 데이터를 기록한다.

## 7. DB 마이그레이션

- 기존 DB를 대상으로 baseline을 수행하기 전에 `mysql-baseline-check.sh`가 통과해야 한다.
- `flyway_schema_history`의 성공 버전과 실제 필수 스키마를 함께 확인한다.
- 운영 DB에서 `SPRING_JPA_HIBERNATE_DDL_AUTO=update/create`를 사용하지 않는다.
- 신규 마이그레이션은 버전 번호, 변경 목적, 기존 데이터 영향, 잠금·실행 시간, 실패 후 재시도 가능성, 롤백/복구 계획을 PR에 기재한다.
- DDL은 MySQL 8.4 기준으로 별도 Compose 통합 테스트를 통과시킨다. H2 테스트 성공만으로 MySQL DDL 호환성을 판단하지 않는다.

## 8. 보안 사고·비밀정보 교체

- 비밀값이 로그, PR, 이슈, 빌드 산출물에 노출되면 우선 해당 키/토큰을 폐기·재발급한다. Git에서 문자열만 지우는 것으로 유출 대응을 끝내지 않는다.
- JWT 서명키 교체는 기존 로그인 세션을 무효화할 수 있으므로 사용자 영향과 배포 시점을 계획한다.
- Firebase 서비스 계정 키를 교체하면 서버의 읽기 전용 마운트 파일을 안전하게 바꾸고 backend health 및 Firebase 실제 연동을 검증한다.
- SSH는 개인 공인 IP(/32)만 허용하고 MySQL·backend·RAG 포트를 보안 그룹에 추가하지 않는다.
- S3 백업 버킷은 Block Public Access를 유지하고, EC2 인스턴스 프로파일에는 지정 백업 prefix의 최소 권한만 부여한다.

## 9. 현재 아키텍처의 의도된 제한

초기 비용을 제한하기 위해 EC2 단일 인스턴스를 사용한다. 따라서 EC2 장애, AZ 장애, 호스트 커널/디스크 장애에 대해 서비스 무중단을 보장하지 않는다. RTO/RPO는 실제 백업 주기와 복구 리허설 결과로 정해야 한다.

WebSocket 접속자 상태와 실시간 브로드캐스트, 메시지 전송 제한 버킷은 애플리케이션 프로세스 범위다. 채팅 본문과 이미지 메타데이터는 MySQL에 영속화하지만, 여러 backend 인스턴스로 수평 확장하려면 Redis Pub/Sub 또는 메시지 브로커 기반의 세션·이벤트 동기화와 분산 rate limiter가 별도 필요하다.

무중단 다중 AZ, 자동 트래픽 우회, RDS 고가용성, 중앙 집중형 로그/메트릭·알림, 자동 키 회전은 초기 단일 EC2 구성에 포함되지 않는다. 서비스 규모와 운영 요구가 생기면 별도 설계·비용 검토 후 추가한다.


## 10. Nginx 주소 갱신 및 인증정보 로그 보호

Nginx 1.30의 공유 upstream과 `resolve`, Docker DNS(`127.0.0.11`, 캐시 5초)를 사용한다. Backend만 재생성해도 Nginx 재시작 없이 새 주소를 조회한다. 교체 도중의 일시적인 502나 기존 WebSocket 연결 종료는 발생할 수 있으며, 단일 Backend의 무중단 배포를 보장하지 않는다. `/api/`, `/ws/`, `/posters/` 및 문서 프록시는 URI와 쿼리를 그대로 전달한다.

HTTP와 HTTPS 모두 접근 로그에 메서드, 쿼리를 제외한 원래 경로, 상태, 전송 크기, 처리 시간, upstream 주소·상태만 기록한다. OAuth 콜백의 code/state, 토큰, Authorization, Cookie, Referer는 접근 로그에 기록하지 않는다. 실제 전달되는 인증 헤더와 쿼리는 변경하지 않는다.

Nginx 오류 로그는 별도 형식 마스킹을 지원하지 않으므로 서버 범위의 오류 로그 수준을 `crit`로 제한해 일반 프록시 오류에 붙는 원문 쿼리 노출을 줄인다. 4xx/5xx 진단은 안전한 접근 로그를 먼저 사용한다. 이는 치명적 오류·전역 시작 로그와 애플리케이션 로그까지 완전히 마스킹하는 보장은 아니다. URL 경로 자체에 비밀값을 넣지 않고, 운영 로그의 접근 권한과 보관 기간을 관리한다. 자세한 원문 오류 로그 활성화가 필요하면 인증정보 노출 위험을 먼저 검토한다.

## RAG 재기동 후 재색인 진단

RAG가 healthy인데 첫 재색인이 `INDEX_ResourceAccessException`이면, 먼저 Backend에서 RAG의
health와 이름 해석을 확인한다. Docker Backend는 실패한 DNS 조회 캐시를 끄는 시작 설정을
포함하며, 성공 DNS 캐시·TLS 기본값·Micro 메모리/JVM 옵션은 유지한다. 자동 HTTP 재전송은 없다.
자세한 재현 조건과 Stub 데이터 복원은 [RAG README](../MOMO-RAG/README.md#docker-rag-재시작과-dns)를 따른다.
실제 서비스 장애는 이 설정만으로 복구되지 않으며 실패한 요청은 원인 확인 후 명시적으로 재시도한다.

MySQL 설정 파일이 world-writable이면 MySQL이 파일을 무시할 수 있다. Micro 검증/배포 시 Linux
파일 권한(예: 0644)과 `@@performance_schema=0`, buffer pool 48MiB, max_connections 12를 확인한다.
Windows 마운트 권한 문제를 RAM/CPU 제한 완화로 우회하지 않는다.


## 11. 2026-12-02 HTTPS 롤백 모드 정합성

현재 운영 인수인계에서 확인된 불일치(실제 HTTPS 서비스 중 `server/scripts/.deploy-state`의 `CURRENT_HTTPS_ENABLED=false`)를 고려해 배포 스크립트는 롤백 모드를 상태 파일만으로 결정하지 않는다.

- 배포 시작 시 Docker Compose 프로젝트 `momo`의 실행/존재하는 `frontend` 컨테이너를 조회한다.
- 실제 컨테이너의 `8443/tcp → host 443` 바인딩이 확인되면 마지막 정상 실행 모드를 HTTPS로 판정한다.
- HTTPS 바인딩이 없고 `8080/tcp`의 호스트 포트 바인딩이 확인되면 HTTP로 판정한다.
- 컨테이너 또는 지원하는 포트 바인딩을 찾을 수 없으면 추정하지 않고 기존 상태 파일 값을 유지한다.
- 상태 파일과 실제 포트 구성이 다르면 배포 로그에 불일치를 기록하고, `restore_last_good()`는 확인된 실제 실행 모드로 Compose override를 구성한다.
- 대상 버전 배포가 성공하면 `CURRENT_HTTPS_ENABLED`를 새 배포 설정으로 다시 기록한다.

`server/scripts/test-deploy-helpers.sh`는 HTTPS(443), HTTP 포트, 컨테이너 미존재 세 경우를 회귀 검증하며 CI에서 실행한다. 이는 실제 운영 서버의 상태 파일을 수정하거나 서비스를 재기동하지 않는 단위 검증이다.

### 롤백의 남은 전제

- `PREVIOUS_SHA`가 비어 있는 최초 성공 배포 상태에서는 수동 롤백을 수행할 수 없다. 서로 다른 두 개의 정상 배포가 성공한 뒤에 이전 SHA가 기록된다.
- 애플리케이션 이미지 롤백은 Flyway DB 마이그레이션을 역으로 되돌리지 않는다. 운영 DB, named volume, 인증서 및 .env는 애플리케이션 이미지와 별도로 보존한다.
- 실제 EC2에서의 롤백 성공은 운영 배포 후의 실행 결과로만 확인할 수 있다. CI 단위 테스트 통과를 운영 롤백 리허설 완료로 간주하지 않는다.

운영 배포는 Sydney `ap-southeast-2`, 기존 `t3.micro` 사양과 기존 HTTPS 설정을 유지한다. `/etc/letsencrypt` 읽기 전용 마운트, certbot 갱신 훅, Nginx reload 절차를 임의로 제거하지 않는다. `--initialize-empty-db`는 이미 데이터가 존재하는 운영 DB에서 다시 실행하지 않는다.

## 12. 2026-12-02 PR #137 및 배포 인수인계

- PR #137의 보안·CI/CD·HTTPS 롤백 변경은 main 커밋 `b86aa25`에 반영됐다.
- main 기준 단위 테스트, Docker 운영 통합 및 t3.micro 제한 프로파일, Browser E2E, CodeQL 3개 언어, GHCR Backend/Frontend/RAG 이미지 게시가 성공했다.
- 실제 EC2 배포는 Actions의 `AWS_EC2_INSTANCE_ID` 빈 값 때문에 사전 검증에서 실패했다. AWS credentials와 SSM은 실행되지 않았으므로 현재 서버가 `b86aa25`로 배포됐다고 간주하지 않는다.
- GitHub Actions는 로컬/EC2 `.env` 파일을 읽지 않는다. Instance ID는 Repository variable `AWS_EC2_INSTANCE_ID` 또는 동명 secret, AWS 키는 Repository secrets에 등록한다.
- 배포 재시도 성공 후에만 EC2에서 `git rev-parse HEAD`, `docker compose ps`, HTTPS healthcheck, auth login, WebSocket auth 및 RAG 상태를 확인한다.
- 운영 DB·named volume·캐시·t3.micro 사양·SSL 인증서·운영 `.env`는 승인 없이 삭제하거나 초기화하지 않는다.


## 13. 2026-12-02 최종 main CI 및 AWS 배포 상태

- 최신 main 커밋: `50e1bfd3986b7418e654cb9fe15b5747aee82f6b`.
- Backend·Frontend·RAG, Docker Compose Production Integration, Flyway/Hibernate validate, Nginx/API/login, WebSocket Origin 101/403, named volume/DB 보존, t3.micro bounded RAG, Browser E2E, CodeQL 3개 언어 및 GHCR 이미지 게시가 성공했다.
- 최신 AWS Deploy run `46844449871`는 `EC2_INSTANCE_ID`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`가 GitHub Actions에 모두 빈 값으로 들어와 validation 단계에서 실패했다. AWS 인증 및 SSM 명령은 실행되지 않았고 EC2는 변경되지 않았다.
- `.env`가 로컬 PC나 EC2에 존재해도 GitHub Actions runner는 해당 파일을 읽지 않는다. GitHub Repository variable `AWS_EC2_INSTANCE_ID`와 Repository secrets `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`를 별도 등록한다.
- 등록 후 Deploy workflow에서 SSM final status `Success` 및 HTTPS/API/OAuth/Firebase/WebSocket/RAG smoke checks가 성공해야 운영 배포 완료로 처리한다.


## 영화 수집·보완 개발·운영 정책 (3-A·3-B)

기존 PR #141의 승인 게이트를 모든 환경에 공통 적용하면 로컬 자동 작업도 멈추는 문제가 있어 개발/운영 정책을 분리한다. 실제 운영 수집·예산 확정·스케줄러 활성화·배포는 별도 승인이 필요하며, 운영 .env와 Micro 제한은 변경하지 않는다.

### 환경 선택과 우회 방지

| 환경 | 프로필 / 정책 | 기본 동작 |
|---|---|---|
| IDE | 기본 local / development | 기존 자동 작업과 일일 예산 0 기록 유지 |
| 로컬 Compose | local / development 고정 | DEV 전용 변수 사용. 기존 운영 승인 변수에 의해 로컬 작업이 꺼지지 않음 |
| 운영 Compose | production / approved 고정 | 기존 승인 게이트·양수 일일 예산·실행당 상한 필수. Micro 작업 플래그는 계속 비활성 |
| 알 수 없는 활성 프로필 | approved가 코드 기본값 | 개발 정책으로 자동 전환하지 않음 |

IDE의 기본 local 프로필은 application.properties의 spring.profiles.default로 지정한다. 명시적인 다른 활성 프로필이 있으면 기본 local은 적용되지 않는다. 운영 Compose는 SPRING_PROFILES_ACTIVE=production 및 MOMO_MAINTENANCE_POLICY=approved를 환경파일 보간 없이 고정하므로 공유 .env의 개발 설정으로 덮어쓸 수 없다. 운영에서 정책값이 누락되어도 production 프로필 파일과 코드 기본값이 approved를 선택한다. production이 포함된 프로필에서 development 정책을 지정하거나, local이 아닌 환경에서 development를 요청하면 기동 시 거부한다. production과 local 동시 활성화 및 잘못된 정책명도 거부한다.

### 개발 호환성

개발은 MOMO_DEV_MAINTENANCE_* 변수로만 선택적으로 제한한다. 실제 로컬 .env를 바꾸거나 가짜 API 예산을 넣을 필요가 없다. 기존 카탈로그 수집·상세 보완·포스터 재시도 플래그는 그대로 따른다.

- 기본 실행량: 카탈로그 1페이지(100건), 상세 1건, 포스터 5건으로 기존 스케줄 실행 단위 유지.
- 개발 시간 제한 0: 새 30초 제한을 적용하지 않음. 기존 개별 HTTP timeout은 유지.
- 개발 실행당 호출 상한 0: 새 실행당 제한 없음. 기존 공급자 일일 예산이 양수이면 그 한도는 계속 적용.
- 개발 포스터 실패 상한 0: 기존 실패 간격·재시도 동작 유지. 양수로 설정한 경우만 실패 상한 적용.
- 개발 배치의 API 예산은 기존 호출자가 지정한 PREFETCH/USER_SEARCH 구분을 유지하며, 일일 예산 0은 기존처럼 호출량만 기록한다.
- 개발에서도 명시적으로 양수 시간·호출·실패 상한을 지정할 수 있다. 동시 배치 중복 방지, cursor·claim/token 안전성은 공통 코드로 재사용한다.

### 운영 승인 조건과 설정

운영은 MOMO_MAINTENANCE_ENABLED=false가 기본이며, 필요한 공급자의 기존 일일 예산과 실행당 호출 상한이 모두 양수여야 시작한다. 실제 quota는 이 코드가 추정하거나 확정하지 않는다. 기존 한국 날짜·원자적 예약·독립 트랜잭션·90:10 예산 정책을 유지하고 운영 배치는 PREFETCH만 사용하여 사용자 10% 몫을 소비하지 않는다. 일반 사용자 요청은 유지보수 비활성/실행 상한 0 때문에 차단되지 않는다.

| 설정 suffix | 운영 MOMO_MAINTENANCE_* 기본값 | 개발 MOMO_DEV_MAINTENANCE_* 기본값 |
|---|---:|---:|
| ENABLED | false | true |
| MAX_DURATION_MS | 30000 | 0 |
| CATALOG_MAX_PAGES | 1 | 1 |
| METADATA_MAX_ITEMS | 1 | 1 |
| POSTER_MAX_ITEMS | 5 | 5 |
| POSTER_MAX_FAILURES | 3 | 0 |
| MAX_KOBIS_CALLS / MAX_KMDB_CALLS / MAX_TMDB_CALLS | 각각 0: 작업 시작 금지 | 각각 0: 기존 동작 유지 |

카탈로그는 KOBIS, 상세 보완은 KOBIS/KMDb/TMDb, 포스터는 KMDb/TMDb 예산이 필요하다. 운영 포스터 실패 상한 0을 무제한으로 해석하지 않고 해당 복구 실행을 차단한다. 운영 시간 제한 0도 승인 조건을 우회하지 못한다. 실제 공급자 quota·오늘 누적 사용량·사용자 요청 여유를 확인한 뒤 양수 값을 승인받는다.

재시도마다 실행당 상한과 일일 예산을 확인하되 DB 잠금 재시도는 같은 HTTP 시도의 예약 과정이므로 실행당 HTTP 수를 추가로 세지 않는다. 예약/시도 기준의 보수적인 한도이며 성공 호출 횟수나 공급자 공식 quota, 금액 절대 상한을 대신하지 않는다. 이미지 다운로드 HTTP는 별도다.

### 중단·재개와 작업 수명

시간 제한을 설정한 실행은 협력적으로 중단한다. 새 페이지/영화/API를 시작하기 전 및 예산 예약 완료 후 확인하지만 진행 중인 HTTP·DB 저장을 강제로 취소하지 않으므로 실제 종료가 기존 timeout/저장 단위만큼 늦을 수 있다. 미완료 상세 보완은 저장 직전에도 확인한다. 실행당 호출 상한에 도달한 정상적인 탐색 종료(`CallLimitReached`)는 새 API 요청/새 작업 등록을 막되, 이미 매칭 검증을 통과한 상세정보·모호하지 않은 포스터 후보는 기존 저장 경로로 반영한다. 저장 직전 deadline·인터럽트·명시 취소를 다시 확인하며, 이들 중단 또는 일일 예산 차단은 정상 탐색 종료로 취급하지 않는다. 차단되어 실행하지 못한 줄거리 조회는 시도 완료로 기록하지 않는다. KOBIS 상세 성공의 실제 보완 값과 시도 시각이 함께 반영되어 같은 선두 영화의 무한 재선정을 막는다. 공급자 응답에 새 값/유효 후보가 없으면 정보 완성을 보장하지 않는다.

카탈로그 성공 페이지에서만 커서가 전진하고 실패·중단은 같은 페이지에서 재개한다. 부분 저장 후 재처리는 기존 영화 코드별 보완 저장으로 중복 INSERT를 방지한다. 상한은 한 스케줄 실행 단위이며 운영 누적 호출은 DB 일일 예산으로 제한한다.

포스터 비동기 작업은 같은 실행의 호출 상한·deadline을 공유한다. 이전 배치의 제출·대기·실행 작업이 끝나기 전 동일 작업의 새 배치를 만들지 않는다. 작업 종료 후 새 실행은 허용하되 이전 실행의 소비 카운터를 초기화하지 않는다. scope 종료 후 ThreadLocal은 정리한다. 예산/시간 중단·큐 등록 실패는 자신의 claim만 반환하고 수집 실패로 누적하지 않는다.

운영 FAILED 한도는 누적 실패 기준이며 매 실행·재시작으로 초기화하지 않는다. 한도 도달 행은 조회 단계에서 제외한다. 오래된 PROCESSING은 기존 10분 기준·조건부 claim으로 회수하고 이전 token의 늦은 결과를 거부한다. 성공 시 기존 실패 카운터 초기화를 유지한다. 한도 도달 작업을 SQL로 일괄 초기화하지 않는다.

프로세스 재시작 시 메모리 실행 카운터는 사라지지만 DB cursor·포스터 상태/token·실패 수·일일 예산은 유지된다. 새 테이블이나 Flyway 변경은 없다.

### 승인 후 운영 실행

1. 코드 반영·배포를 별도 승인받는다. 로컬 호환성 보완 자체는 운영 실행 승인이 아니다.
2. 공급자 quota·사용량·사용자 여유를 확인하여 필요한 일일/실행당 예산을 승인받는다.
3. 로컬/운영 Compose는 각 환경의 설정을 Backend에 명시적으로 전달한다. 운영에는 DEV 변수를 주입하지 않는다.
4. Micro의 상세 보완·포스터 재시도는 운영 `/opt/momo/.env`의 승인 플래그로 선택한다(기본 false). 카탈로그·포스터 마이그레이션·박스오피스 스케줄러는 Micro에서 계속 false로 고정한다. 임시 override만으로 설정하면 다음 표준 배포에 유지되지 않는다.
5. 실제 예약 증가량·cursor·claim/실패·파일과 메모리·Swap·OOM·응답 지연을 확인한다.
6. 설정은 실시간 재로딩되지 않는다. 중단은 승인된 설정 변경·Backend 재생성 절차를 따르며 DB/Volume 삭제 없이 cursor와 claim 회수로 복구한다.

### 승인된 저빈도 지속 갱신을 다음 배포에도 유지하기

표준 `deploy.sh`는 루트 `.env`를 deploy+micro(+https) Compose에 전달한다. 아래 **비밀정보가 아닌 운영 키만** `/opt/momo/.env`에 중복 없이 설정한다. 실제 `.env`는 Git에 등록하거나 출력하지 않는다. 별도 override 파일을 배포 목록에 추가하거나 deploy.sh/CI를 변경할 필요가 없다.

```dotenv
MOMO_MAINTENANCE_ENABLED=true
MOMO_MAINTENANCE_MAX_DURATION_MS=30000
MOMO_MAINTENANCE_METADATA_MAX_ITEMS=1
MOMO_MAINTENANCE_POSTER_MAX_ITEMS=2
MOMO_MAINTENANCE_POSTER_MAX_FAILURES=3
MOMO_MAINTENANCE_MAX_KOBIS_CALLS=2
MOMO_MAINTENANCE_MAX_KMDB_CALLS=5
MOMO_MAINTENANCE_MAX_TMDB_CALLS=5
MOMO_CATALOG_ENRICHMENT_ENABLED=true
MOMO_CATALOG_ENRICHMENT_DELAY_MS=600000
MOMO_POSTER_RETRY_ENABLED=true
MOMO_POSTER_RETRY_DELAY_MS=900000
```

이는 2026-12-04 승인한 상세 1편/10분·포스터 2편/15분을 영속화하는 값이다. 공급자별 일일 예산 1,000·90:10과 RAG=false는 기존 운영 설정을 보존한다. 간격은 기존 fixedDelay이며 매일 호출량/성공 건수를 보장하지 않는다. 초기 기동에서도 기존 스케줄러가 실행될 수 있다. 실패 상한·실행당 예산·일일 예산·30초 제한은 계속 적용되며 FAILED 초기화나 추가 카탈로그 수집은 하지 않는다.

운영 적용 순서:

1. Session Manager에서 `sudo -iu ubuntu`, `cd /opt/momo` 후 기존 비밀파일을 출력하지 않는 편집기로 위 키만 반영한다. 이 시점에는 컨테이너를 재생성하지 않는다. 기존 실행 override의 낮은 빈도 설정을 유지한다.
2. PR 병합 후 기존 main CI/SSM 자동 배포를 사용한다. 별도 임시 override 없이 표준 Compose가 같은 값을 해석한다. 이 PR 자체는 배포를 실행하지 않는다.
3. 배포 완료 후 커밋/이미지 일치, 세 컨테이너 healthy, Backend 환경의 위 비밀정보 아닌 키와 RAG=false·카탈로그=false, CPU/RAM 제한, OOM/비정상 재시작을 확인한다. `docker inspect` 전체나 `docker compose config` 전체를 출력하지 않는다.
4. 기존 스케줄러 로그와 실제 예약 카운터 증가를 제한 관측한다. 공급자 오류·일일 예산 소진·남은 데이터 미매칭을 구분한다. 화면 전수 방문/영화별 수동 ensure 반복은 하지 않는다.
5. 중단은 같은 `.env`에서 `MOMO_CATALOG_ENRICHMENT_ENABLED=false`, `MOMO_POSTER_RETRY_ENABLED=false`, `MOMO_MAINTENANCE_ENABLED=false`로 바꾸고 기존 표준 Compose의 Backend만 재생성한다. DB/Volume·cursor·실패 횟수는 보존한다. 과거 override 파일을 다시 사용하면 설정을 덮어쓸 수 있으므로 표준 Compose만 사용한다.

기본값이 없는 기존 `.env`는 두 작업이 비활성인 기존 동작을 유지한다. 로컬 IDE/일반 Docker 설정과 Micro의 CPU/RAM/JVM/MySQL 제한은 변경하지 않는다. 실제 운영 적용/다음 자동 배포 후 지속 여부는 Session Manager 관측 결과로 최종 판정한다.

Micro와 향후 Small은 동일 approved 정책을 재사용하며 처리량만 승인된 설정으로 조정한다. 실제 데이터 확보·복구 완료 및 운영 MySQL 실연동은 별도 검증 대상이다.

## 배포환경 통합 정상화 확인 및 초기 실행 제안 (2026-12-04)

### 해결한 코드·테스트 문제

- 기준 main: `977b21fa`(PR #141 병합). `MovieGenreRequestTest.catalogBatchStillCollectsOnePagePerTickAndPersistsGenreMetadata`의 expected 2 / actual 1을 단독 재현했다. 테스트가 필수 MovieMaintenance 실행 범위 없이 서비스를 직접 호출하여 cursor가 전진하지 않은 것이 원인이다. 운영 코드를 우회하지 않고 테스트에 tick별 1페이지 범위를 제공했다. 범위 없음/페이지 상한 도달 시 미실행, 2회 실행의 cursor·장르 저장·포스터 작업 등록 검증은 유지·보강했다.
- 전체 리뷰 화면은 본문 조회 후 통계·포스터 Promise.all을 기다려 loading을 해제했다. 본문을 먼저 표시하고 통계와 포스터를 독립 갱신한다. PENDING/PROCESSING만 기존 상태 API로 최대 4회(2.5/5/10/10초) 재조회하며 성공·실패 상태에서는 멈춘다. 대기 종료를 수집 실패로 변경하지 않고 수집 요청도 반복하지 않는다. 페이지 이탈 시 요청·타이머를 취소하고 늦은 응답을 무시한다.
- 검증: Backend 관련 4개 클래스 45 PASS / 0 FAIL, Frontend ReviewPagination 22 PASS / 0 FAIL. 기존 실패 및 신규 지연 재현 후 수정했다. 운영 Java 코드·API 계약·로컬/운영 정책·90:10 예산·Micro 설정은 수정하지 않았다. 전체 회귀는 PR GitHub CI에서 수행한다.

### 실제 운영 읽기 전용 확인

현재 `/opt/momo` HEAD 및 실행 Backend 이미지 태그는 `b028f7d`이다. 최신 main/PR #141이 운영에 반영되었다고 간주하지 않는다. 이번 작업은 운영 설정 변경·배포·수집을 하지 않았다.

| 항목 | 확인 결과 |
|---|---|
| Frontend / Backend / MySQL | 모두 healthy |
| Backend OOMKilled / RestartCount | false / 0 |
| 컨테이너 사용 메모리 | Frontend 약 7.6MiB / 48MiB, Backend 약 279MiB / 416MiB, MySQL 약 33MiB / 224MiB |
| 호스트 | 가용 메모리 약 227MiB, Swap 사용 약 404/1024MiB, 디스크 여유 약 11GiB |
| 영화 | 57건; 개봉일 누락 33, 포스터 URL 누락 38, overview 누락 53 |
| 포스터 캐시 | SUCCESS 19 / FAILED 20 / PROCESSING 15; PROCESSING 15건은 10분 경과 |
| FAILED retry_count | 1~28; 기본 운영 실패 상한 3 이상인 기존 행은 자동 복구에서 제외됨 |
| 수집 cursor | movie_catalog_sync_state 0건: 승인 후 초기 커서부터 시작 |
| 리뷰 | 1건; 홈페이지·리뷰 목록·요약 API 각 1회 HTTP 200 확인 |
| RAG | 비활성 유지 |

메모리·응답시간은 단일 관측이며 부하 안정성/성능 개선 실측이 아니다. 운영 리뷰 목록 및 요약 요청은 각각 약 0.85/0.75초였으나 호스트→Sydney 왕복 지연을 포함한다. 브라우저 렌더링 지연 개선은 Mock 회귀 테스트로 검증했고 실제 개선 화면은 배포 후 확인한다.

장르 토큰별 중복 집계(동일 영화가 여러 장르에 포함됨): 드라마 13, 액션 5, 애니메이션 5, 서부극 5, 코미디 2, 멜로/로맨스 2, 미스터리 2, 공포 2, SF 1, 다큐멘터리 1, 판타지 1, 성인물 1, 기타 14. 스릴러·어드벤처·가족·전쟁·사극은 0, 장르 공란 13건이다. 기존 전체 장르 수집 커서를 재사용하며 특정 장르만 별도 수집하는 코드를 만들지 않는다. 1페이지 수집으로 모든 장르와 홈/전체보기 데이터가 충분해진다고 보장하지 않는다.

### 공급자 공식 정책과 서버 누적 사용량

- [KOBIS 공식 이용약관 제4조](https://www.kobis.or.kr/kobisopenapi/homepg/board/findProvisionInfo.do)는 이용 가능 횟수 제한이 가능하다고 명시하지만 공개 약관·FAQ에서 현재 해당 키의 고정 일일 숫자를 확정할 수 없었다. 비공식 자료의 3,000회를 이 계정의 공식 한도로 단정하지 않는다.
- [한국영상자료원 공식 API 신청 안내](https://www.koreafilm.or.kr/service/faq?type=08)에서 신청 경로는 확인했지만 공개 문서에서 현재 키의 일일 quota 숫자는 확인되지 않았다. KMDb API 상세 안내 페이지는 이번 조회 도구에서 열리지 않았다. 임의로 1,000회라고 확정하지 않는다.
- [TMDb 공식 Rate Limiting](https://developer.themoviedb.org/docs/rate-limiting)은 과거 10초당 40회 제한 폐지, 현재 약 초당 40회 수준의 변경 가능한 보호 한도와 429 준수를 안내한다. 고정 일일 quota라고 해석하지 않는다.
- 키를 공유하는 다른 PC/서비스 사용량은 운영 DB에 합산되지 않는다. 아래 수치는 공급자 실제 성공 횟수나 키 전체 사용량이 아니라 운영 DB 예약 카운터다. 이번 작업의 실제 영화 API 요청은 0회다.

| 공급자 | 12/04 KST PREFETCH | USER_SEARCH | DB 전체 기간 예약 합계 |
|---|---:|---:|---:|
| KOBIS | 0 | 5 | 23 |
| KMDb | 30 | 0 | 227 |
| TMDb | 33 | 0 | 225 |

기존 운영 자체 일일 예산 설정은 공급자 모두 0이었다. 아래는 공식 quota가 아니라 이 사용량을 반영한 **사용자 승인 대기 중 MOMO 자체 초기 예산 제안**이며 실제 적용하지 않았다. 공개 한도 미확정 자체를 이유로 새 안전장치를 구현하지 않는다. 기존 429/인증/예산/시간 오류가 발생하면 반복 강행하지 않고 중단한다.

### 한 번에 승인할 소량 실행안

| 설정 | 제안값·의미 |
|---|---|
| MOMO_KOBIS_DAILY_BUDGET / MOMO_KMDB_DAILY_BUDGET / MOMO_TMDB_DAILY_BUDGET | 각각 100: 자체 일일 예약 상한. PREFETCH 90 / 사용자 10을 분리 보존 |
| 기존 사용량 반영 PREFETCH 잔여 | KOBIS 90 / KMDb 60 / TMDb 57. 실행 직전 최신 카운터로 다시 계산 |
| MOMO_MAINTENANCE_ENABLED | 승인된 관찰 시간에만 true |
| MOMO_MAINTENANCE_MAX_DURATION_MS | 30000 유지 |
| MOMO_MAINTENANCE_CATALOG_MAX_PAGES | 1 |
| MOMO_MAINTENANCE_METADATA_MAX_ITEMS | 1 |
| MOMO_MAINTENANCE_POSTER_MAX_ITEMS | 2 |
| MOMO_MAINTENANCE_POSTER_MAX_FAILURES | 3 유지, 기존 누적 실패값 초기화 없음 |
| MOMO_MAINTENANCE_MAX_KOBIS_CALLS | 실행당 2 |
| MOMO_MAINTENANCE_MAX_KMDB_CALLS / MAX_TMDB_CALLS | 각각 실행당 5 |

이 일일 예산은 초기 실험의 추가 호출 허용량 자체가 아니다. 각 작업을 **하나씩 활성화하여 첫 실행만 관찰**하고 중단한다. 기존 fixedDelay 설정(카탈로그/메타데이터/포스터)을 승인된 임시 실행 설정에서 각각 3,600,000ms로 늘려 다음 자동 실행까지 여유를 둔다. 다음 실행 전에 비활성으로 되돌리는 절차가 필요하며, 단발 실행 API나 새 스케줄러를 추가하지 않는다. 기존 환경 설정 우선순위와 실제 적용값은 승인 후 기동 시 확인한다. 기본 5초/60초/15초 주기로 계속 켜 놓는 안은 승인 대상이 아니다.

1. CI 통과 및 별도 승인 배포로 먼저 최신 안전장치를 운영에 반영한다.
2. 카탈로그만 1 tick: KOBIS 목록 1페이지 최대 100개 후보. 기존 코드가 포스터를 PENDING으로 등록하고 별도 재시도 작업에 맡기는 구조를 유지한다.
3. 상세 보완만 1 tick: 영화 1건. 필요한 공급자별 시도는 실행 상한에서 중단될 수 있으므로 완료를 보장하지 않는다.
4. 포스터 재시도만 1 tick: 최대 2건. 기존 claim/token, 오래된 PROCESSING 회수, FAILED 상한을 그대로 사용한다.
5. 각 단계의 작업·비동기 완료 및 예약 증가량을 확인하고 비활성화한다. 3개 첫 tick의 유지보수 외부 API 시도 상한 합계는 KOBIS 최대 4(재시도를 포함하여 목록 실행 2+상세 실행 2), KMDb/TMDb 각각 최대 10(상세 5+포스터 5)이다. 캐시·중단·누락 후보로 실제 값은 적을 수 있다. 일반 사용자 트래픽 및 포스터 이미지 파일 다운로드는 이 숫자에 포함되지 않는다.
6. 마지막 작업 종료 후 장르별 건수·필드 누락·포스터 상태·cursor와 메모리/Swap/OOM을 읽기 전용 비교한다. 후속 페이지/복구는 그 결과로 규모를 결정하며 전체 수집 완료로 판정하지 않는다.

기존 3회 이상 FAILED의 복구 필요성, 외부 원본에 없는 개봉일/포스터, 전체 장르의 충분한 데이터 확보, OAuth/Firebase/WebSocket 운영 종합 비교는 여전히 완료 판정 전이다. 기존 PASS 검증을 반복하지 않았고 이번 변경만으로 풀스택 전체 정상화를 선언하지 않는다. 실제 운영 데이터·Volume·Flyway·Atlas·RAG·AWS/CI 인프라는 변경하지 않았다.
