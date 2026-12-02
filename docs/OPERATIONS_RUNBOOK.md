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


## 11. 2026-12-02 알려진 HTTPS 롤백 결함 및 인수인계

현재 운영 상태·이미지 SHA·최소 검증·미완료 작업은 [AWS 최초 운영 기록](AWS_DEPLOYMENT.md#11-2026-12-02-aws-최초-운영-및-인수인계-기록)을 기준으로 읽는다. 일반 배포 가이드의 자동 복구 설명을 현재 서버의 HTTPS 복구 보장으로 해석하지 않는다.

### 확인된 불일치와 코드상 위험

- 현재 실행은 HTTPS지만 `server/scripts/.deploy-state`의 `CURRENT_HTTPS_ENABLED=false`가 남아 있다. 수동 운영 수정 이후 성공 배포 기록이 갱신되지 않은 상태다.
- `deploy.sh`의 `restore_last_good()`는 이전 HTTPS 플래그로 Compose 파일 목록을 다시 구성한다. 상태가 false이면 HTTPS override를 제외하여 인증서 마운트·443 포트·HTTPS Healthcheck가 빠질 수 있다.
- 반면 `NGINX_CONFIG_FILE`은 현재 운영 `.env`의 HTTPS 설정을 계속 참조한다. 이 경우 인증서가 없는 컨테이너에 HTTPS Nginx 설정이 전달되어 복구 기동이 실패할 수 있다. 반대 방향의 HTTP/HTTPS 전환에서도 현재 파일·주소와 이전 모드가 함께 복구되는지 확인해야 한다.
- `PREVIOUS_SHA`가 비어 있어 현재 `rollback.sh`는 이전 성공 SHA로의 수동 롤백을 거부한다. 이전 성공 버전이 확보되지 않은 상태에서 자동 롤백 가능하다고 안내하지 않는다.
- 위 위험은 실제 상태 파일과 스크립트 분기 대조에 근거한다. 운영 장애를 유발하는 롤백 재현은 수행하지 않았고, 이번 PR에서는 스크립트나 상태 파일을 수정하지 않는다.

### 후속 조치 원칙

다음 배포 담당자는 배포 전 실제 실행 이미지, HTTPS 모드, Nginx 설정 경로, 인증서/webroot 마운트, 포트, Healthcheck를 함께 기록하고 복구 계획을 승인받는다. 상태 파일 플래그만 무조건 true로 덮어써 문제를 감추지 않는다. HTTPS 관련 상태와 설정을 일관되게 복구하도록 스크립트 개선 및 격리 검증이 필요하다.

승인된 서버 작업 시에는 기존 `docker-compose.deploy.yml` + `docker-compose.micro.yml` + `docker-compose.https.yml` 조합과 `.env`를 함께 유지한다. 인증서 `/etc/letsencrypt` 읽기 전용 마운트, 호스트 certbot 갱신 훅 및 Nginx reload 절차를 빠뜨리지 않는다. `--initialize-empty-db`는 이미 데이터가 있는 운영 DB에서 다시 실행하지 않는다. 운영 DB/Flyway/Volume은 애플리케이션 이미지 롤백과 별도로 보존한다.

Metaspace의 소스 기준은 `docker-compose.micro.yml`의 160m이며 컨테이너 416 MiB·Heap 128 MiB는 그대로다. 적용 후 짧은 관측에서 정상이어도 장기 안정성을 보장하지 않는다. 다음 배포는 본 PR 반영 이후 별도 승인 작업으로 진행하며, 이번 인수인계 PR 생성 자체는 운영 배포가 아니다.
