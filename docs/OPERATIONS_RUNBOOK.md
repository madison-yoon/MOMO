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


## 12. 영화 수집·상세 보완·포스터 복구의 제한 실행 (3-A·3-B)

이 절은 구현된 안전장치의 사용 방법이다. 실제 운영 수집, 예산 확정, 스케줄러 활성화 및 배포는 별도 승인이 필요하다. 현재 Micro Compose의 기존 비활성 플래그와 리소스 제한은 변경하지 않는다.

### 실행 승인 및 상한

`momo.maintenance.enabled` 기본값은 false다. 활성화하더라도 해당 작업이 사용하는 공급자의 기존 일일 예산과 실행당 호출 상한이 모두 양수여야 시작한다. 카탈로그는 KOBIS, 상세 보완은 KOBIS/KMDb/TMDb, 포스터는 KMDb/TMDb가 필요하다. 공급자 quota와 오늘의 사용량을 확인한 뒤 기존 90:10 정책에서 사용자 몫이 소진되지 않도록 승인값을 정한다. 예제의 0은 실제 예산 결정값이 아니다.

| 환경변수 | 기본값 | 의미 |
|---|---:|---|
| MOMO_MAINTENANCE_ENABLED | false | 자동 보완 승인 게이트 |
| MOMO_MAINTENANCE_MAX_DURATION_MS | 30000 | 배치 시작부터 새 작업·새 API 요청을 시작할 수 있는 시간 |
| MOMO_MAINTENANCE_CATALOG_MAX_PAGES | 1 | 카탈로그 1회 실행당 최대 페이지 시도 수; 기존 페이지 크기는 100 유지 |
| MOMO_MAINTENANCE_METADATA_MAX_ITEMS | 1 | 상세 보완 1회 실행당 최대 영화 수 |
| MOMO_MAINTENANCE_POSTER_MAX_ITEMS | 5 | 포스터 복구 1회 실행당 최대 claim 시도 수 |
| MOMO_MAINTENANCE_POSTER_MAX_FAILURES | 3 | FAILED 누적 실패 횟수가 이 값 이상이면 자동 재시도 제외 |
| MOMO_MAINTENANCE_MAX_KOBIS_CALLS / MAX_KMDB_CALLS / MAX_TMDB_CALLS | 각각 0 | 공급자별 실행당 요청 시도 상한. 0이면 필요한 작업은 시작하지 않음 |

기존 `MOMO_KOBIS_DAILY_BUDGET`, `MOMO_KMDB_DAILY_BUDGET`, `MOMO_TMDB_DAILY_BUDGET`도 승인된 양수 값이 필요하다. 이 세 일일 예산은 기존 한국 날짜·DB 원자적 예약·90:10 구분을 유지한다. 보완 실행 안의 호출은 호출자가 USER_SEARCH를 지정해도 PREFETCH로 예약하여 사용자 10% 몫을 사용하지 않는다. 일반 사용자 요청의 기존 예약 방식과 일일 예산 0의 기록 정책은 변경하지 않는다.

HTTP 재시도마다 실행당 상한과 일일 예약을 다시 확인한다. DB 잠금 재시도는 같은 HTTP 시도의 예약 과정이므로 실행당 HTTP 수를 추가로 세지 않는다. 예약/시도 기준의 보수적인 상한이며 성공 HTTP 횟수와 같다고 보장하지 않는다. 공급자 공식 quota나 금액의 절대 상한을 대신하지 않으며 이미지 다운로드 HTTP는 별도다.

### 중단·재개 및 비동기 작업

시간 상한은 협력적 중단이다. 새 페이지/영화/외부 API를 시작하기 전에 검사하며 이미 진행 중인 HTTP를 강제로 취소하거나 트랜잭션 중간을 끊지 않는다. 따라서 실제 종료는 기존 HTTP timeout 및 현재 저장 단위 완료만큼 늦을 수 있다. 예산 중단 후 상세 보완의 미완료 시도 상태가 저장되지 않도록 상세 저장 직전에도 확인한다.

카탈로그는 기존 페이지 커서·잠금·영화 코드별 보완 저장을 재사용한다. 성공 페이지에서만 커서가 전진하고, 실패/중단 시 같은 페이지를 재개한다. 일부 영화가 독립 트랜잭션으로 저장된 뒤 중단되어도 재처리는 기존 중복 방지 저장 로직을 이용한다. 한 실행의 상한이 끝난 뒤 다음 스케줄 실행은 새 상한을 사용하며, 누적 호출은 DB 일일 예산이 제한한다. 초기 1회 수집을 원하면 완료 후 다시 비활성화해야 하며, 상한을 전체 수집 완료로 표시하지 않는다.

포스터 비동기 작업에는 같은 실행 객체를 전달하여 호출 상한과 deadline을 공유한다. 해당 작업의 이전 배치가 아직 제출 중이거나 대기/실행 중이면 새 배치를 중복 생성하지 않는다. 예산/시간 중단과 큐 등록 실패는 자신의 claim token만 반환하고 수집 FAILED 횟수로 누적하지 않는다. 실제 수집 실패는 기존 실패 카운터를 증가시킨다.

실패 상한은 누적 FAILED 자동 재시도 제한이며 매 실행이나 서버 재시작으로 초기화하지 않는다. 실패 한도 도달 행은 조회 단계에서 제외하여 다른 복구 대상을 가리지 않는다. 오래된 PROCESSING은 기존 10분 기준과 조건부 claim으로 회수하며 이전 token의 늦은 결과는 거부한다. 성공 시 기존 로직대로 실패 카운터가 초기화된다. 한도에 도달한 영화를 무조건 재시도하거나 카운터를 SQL로 지우지 말고 원인·원본 정보 변경을 검토해 별도 승인한다.

프로세스 재시작 시 메모리의 실행 카운터는 사라지지만 DB의 페이지 커서·포스터 상태/토큰·누적 실패·일일 예산은 유지된다. 중단 당시 PROCESSING은 기존 회수 유예 후 재개한다. 실행 상태용 새 테이블이나 Flyway 변경은 없다.

### 승인 후 운영 적용 순서

1. 운영 코드 반영과 이미지 배포를 별도로 승인받는다. 이 구현 작업에서는 실행하지 않는다.
2. 공급자 quota, 오늘 누적 예약량 및 사용자 요청 여유를 확인해 필요한 일일/실행당 예산을 승인받는다. 부족하거나 0인 상태에서는 시작하지 않는다.
3. 로컬/운영 Compose가 유지보수 변수 9개를 Backend에 명시적으로 전달한다. 기존 `.env`에 변수가 없어도 enabled=false, 공급자별 실행 상한=0으로 기동한다. 설정은 Spring의 `momo.maintenance.*`로 매핑된다. Micro/HTTPS의 기존 리소스·마운트·비활성 작업 플래그는 유지한다. 작업 활성화가 승인되면 기존 플래그만 별도 마지막 override로 선택적으로 변경한다.
4. 카탈로그/상세 보완/포스터 복구 중 필요한 기존 플래그 하나만 활성화하고 소량 실행한다. 여러 스케줄러를 일괄 활성화하지 않는다. Micro와 Small은 같은 코드를 사용하되 실행량 설정은 각각 검증 후 정한다.
5. 실제 호출 예약 증가량, 커서·claim·실패 상태, 정상 파일, Backend 메모리·Swap·OOM·응답 지연을 확인한 뒤 다음 실행 여부를 판단한다.
6. 중단은 승인된 설정 변경·Backend 재생성 절차를 따른다. 설정은 실시간 재로딩되지 않으며 새 정지 HTTP API는 추가하지 않았다. 긴급 재시작 시에도 DB/Volume 삭제 없이 기존 커서와 claim 회수로 복구한다.

기존 Micro 작업 플래그를 위한 최소 override 예시는 아래와 같다. 유지보수 승인/상한 변수는 기본 Compose가 이미 전달하므로 여기서 중복하지 않는다. 필요한 실제 예산은 비밀정보 없이 별도 승인 기록으로 관리하며 운영 .env는 Git에 넣지 않는다. 기존 deploy+micro+https Compose 뒤에 마지막으로 병합해야 작업 플래그를 바꿀 수 있다. 기본값은 모두 작업 비활성이다.

```yaml
services:
  backend:
    environment:
      MOMO_CATALOG_SYNC_ENABLED: ${MOMO_CATALOG_SYNC_ENABLED:-false}
      MOMO_CATALOG_ENRICHMENT_ENABLED: ${MOMO_CATALOG_ENRICHMENT_ENABLED:-false}
      MOMO_POSTER_RETRY_ENABLED: ${MOMO_POSTER_RETRY_ENABLED:-false}
```

상태 조회는 기존 catalog status/budget 및 보호된 운영 로그를 사용한다. 이번 변경은 운영 데이터 확보·복구 완료를 의미하지 않는다.
