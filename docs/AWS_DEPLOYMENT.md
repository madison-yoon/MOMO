# MOMO AWS EC2 배포 가이드

## 1. 목표 구성

- AWS 리전: 시드니(ap-southeast-2)
- OS: Ubuntu Server 24.04 LTS, x86_64
- EC2 선택: **t3.micro(2 vCPU / 1 GiB) 고정**, gp3 30 GiB. 다른 인스턴스 유형으로 변경하지 않는다.
- t3.micro micro 프로파일은 Spring Boot·MySQL·Nginx와 선택적 FastAPI RAG를 함께 실행할 수 있도록 메모리·CPU·동시성 상한을 둔다.
- 이 배포 목표에서는 standard 프로파일을 사용하지 않는다. t3.micro 자원 한도 안에서만 운영한다.
- 외부 공개: Nginx 컨테이너만 호스트 TCP 80을 공개 (HTTPS 사용 시 443 추가)
- 데이터: MySQL, 포스터, 채팅 이미지를 각각 Docker named volume에 보존
- 도메인이 준비되기 전에는 공인 IPv4 + HTTP를 사용한다. 도메인 연결 전에는 HTTPS와 소셜 OAuth 운영 콜백을 완료할 수 없다.

### Free Tier와 메모리 적합성

AWS Free Tier는 계정 생성일과 플랜에 따라 달라진다. 2025-07-15 이전 생성 계정의 기존 12개월 EC2 혜택은 계정 생성 후 12개월까지만 유효하며, 2026-12-01 현재 해당 구간에 새로 진입할 수 있는 계정은 없다. 2025-07-15 이후 신규 고객은 Free Plan 또는 Paid Plan을 선택하며, Free Plan은 생성 후 6개월 또는 크레딧 소진 시점 중 먼저 도달한 때 종료된다. 이 프로젝트의 인스턴스 유형은 t3.micro로 고정한다. 무료 적용 여부는 AWS 계정의 실제 플랜·크레딧 잔액·Free Tier 사용 가능량과 EC2 생성 화면의 Free tier eligible 표시를 확인한다. Free Plan 종료 후 계속 사용할 경우 Paid Plan 전환이 필요할 수 있다.

| 프로파일 | 인스턴스 메모리 | Compose | RAG | 용도 |
|---|---:|---|---|---|
| micro | 1 GiB급 | docker-compose.micro.yml 적용 | 선택 활성화(192 MiB 제한) | t3.micro 저동시성 운영 |

micro 프로파일의 컨테이너 메모리 상한은 MySQL 224 MiB, Spring Boot 416 MiB, Nginx 48 MiB, RAG 192 MiB로 합계 880 MiB다. 이론상 상한 기준 호스트 OS와 Docker에 144 MiB가 남지만, 메모리 상한은 예약량이 아니며 실제 RAM 사용량과 Linux 캐시·Docker 데몬 사용량에 따라 여유는 달라진다. 1 GiB Swap은 비상 버퍼이며 RAM을 대체하지 않는다.

저메모리 안정화를 위해 MySQL buffer pool 48 MiB·Performance Schema 비활성화·최대 연결 12개, Spring HikariCP 최대 연결 3개·Tomcat 최대 스레드 24개·백그라운드 executor 각 1개, RAG worker thread 2개로 제한한다. JVM heap은 128 MiB, metaspace는 160 MiB 상한이며 Serial GC와 단일 활성 프로세서를 사용한다. Metaspace는 2026-12-02 운영 OOM 후 120 MiB에서 조정했으며 컨테이너 상한 416 MiB는 유지한다. RAG는 192 MiB 메모리와 0.35 vCPU 상한을 사용하고 MySQL·백엔드도 CPU 상한을 적용한다. t3.micro에서는 전체 카탈로그 동기화·메타데이터 대량 보강·포스터 재시도/마이그레이션·박스오피스 주기 수집 스케줄러를 비활성화해 기동 직후 대량 외부 API 호출을 막는다. 기존 MySQL 데이터와 사용자 요청 기반 기능은 유지되지만 자동 카탈로그 갱신은 수행하지 않는다.

실제 RAG는 OpenAI API와 MongoDB Atlas를 사용하는 `RAG_ENGINE=atlas` 구성을 권장한다. 모델 가중치를 EC2에 올리는 구조가 아니므로 외부 서비스 연결과 낮은 동시성으로 t3.micro의 메모리 사용을 줄인다. 이 자원 구성은 단일·저동시성 운영용이며 다수 동시 질의, 대량 재색인, 지속 부하를 보장하지 않는다. 실제 Atlas/OpenAI 자격증명과 네트워크 연결은 CI에서 검증하지 않는다.

t3.micro는 1 GiB이므로 micro 모드에서만 실행한다. 1 GiB Swap은 OOM 위험을 낮추는 비상 버퍼이며 실제 RAM을 대체하지 않는다. Swap 사용률이 지속해서 높으면 서비스 지연·디스크 I/O가 증가한다. 이 경우 기능 및 동시성 설정을 재검토하고 사용자에게 먼저 보고하며, 인스턴스 유형은 변경하지 않는다. T3의 Unlimited 모드는 CPU 크레딧 초과 요금이 발생할 수 있으므로 EC2 생성 시 Credit specification을 확인한다. 계정과 비용 조건을 확인하지 않은 상태에서는 무료라고 단정하지 않는다.

t3 계열을 선택할 경우 EC2 생성 화면의 Credit specification은 비용 상한을 우선해 Standard로 지정한다. T3는 기본적으로 Unlimited로 시작하며, 장시간 기준 CPU 사용률을 초과하면 잉여 CPU 크레딧 요금이 추가될 수 있다. Standard에서는 크레딧이 소진되면 CPU 성능이 제한되지만 예기치 않은 Unlimited 잉여 크레딧 비용은 방지할 수 있다.
 
공인 IPv4는 별도 비용 항목이다. AWS VPC 가격표 기준 사용 중·유휴 퍼블릭 IPv4 모두 시간당 USD 0.005이며 30일 계속 사용하면 약 USD 3.60이다. 계정에 적용되는 EC2 Free Tier/크레딧의 공인 IPv4 포함량이 남아 있는지 Billing 화면에서 확인한다. Free Tier 사용량이 끝났다면 EC2 인스턴스 시간이 무료여도 공인 IPv4 비용은 발생할 수 있다. EBS는 provision한 용량 기준으로 과금되며, 구형 Free Tier는 EBS 30GB 범위가 있지만 신규 고객 플랜은 크레딧 적용 방식이다. 30GiB gp3를 만들기 전에 남은 Free Tier/크레딧과 월 예상 비용을 확인하고, 종료한 EC2에 연결이 끊긴 EBS 볼륨이나 스냅샷이 남아 있지 않은지도 점검한다.

RDS, NAT Gateway, Load Balancer는 초기 구성에서 사용하지 않는다. MySQL은 internal 전용 Docker 네트워크에 두고 MySQL 포트(3306), Spring Boot(8111), RAG(8000)는 호스트 포트로 공개하지 않는다. Backend만 애플리케이션망과 DB망 양쪽에 연결한다.

## 2. EC2 보안 그룹

인바운드 규칙은 다음 두 개만 만든다.

| 유형 | 포트 | 소스 |
| --- | ---: | --- |
| SSH | 22 | 내 현재 공인 IP(/32) |
| HTTP | 80 | 0.0.0.0/0 |

HTTPS를 도메인 연결 후 활성화할 때만 TCP 443을 추가한다. 3306, 8111, 8000은 추가하지 않는다.

## 3. 서버 초기 준비

Ubuntu 24.04에서 Docker 공식 apt repository를 사용해 설치한다.

```bash
sudo apt-get update
sudo apt-get install -y ca-certificates curl git
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | sudo tee /etc/apt/sources.list.d/docker.list > /dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"
```

그룹 권한 반영을 위해 SSH 세션을 종료하고 다시 접속한다. 이후 `docker info`와 `docker compose version`으로 확인한다.

저장소를 서버의 /opt/momo 경로에 clone하고 해당 디렉터리에서 작업한다.

```bash
sudo mkdir -p /opt/momo
sudo chown "$USER":"$USER" /opt/momo
git clone https://github.com/madison-yoon/MOMO.git /opt/momo
cd /opt/momo
cp .env.example .env
chmod 600 .env
```

운영 환경 파일은 저장소 루트의 .env에만 둔다. 실제 비밀번호와 토큰은 편집기로 서버에서 직접 입력하고 출력하거나 공유하지 않는다. 값은 공백이나 따옴표 없이 `KEY=value` 형식으로 입력한다. DB_PASSWORD, MYSQL_ROOT_PASSWORD, SERVICE_TOKEN은 `openssl rand -hex 32`로 생성할 수 있고, 신규 JWT_SECRET은 Base64 문자열을 요구하므로 `openssl rand -base64 48`로 생성한다. 이미 운영 토큰이 있다면 JWT_SECRET을 바꾸지 않는다.

## 4. 운영 환경변수

.env.example을 .env로 복사하고 아래 값을 실제 운영 환경에 맞게 설정한다.

필수:
- DB_USERNAME: MySQL 애플리케이션 계정 이름(root 금지; MySQL 초기화 시 생성되는 전용 계정 사용)
- DB_PASSWORD: 강력하고 고유한 MySQL 애플리케이션 비밀번호
- MYSQL_ROOT_PASSWORD: 별도의 강력한 MySQL root 비밀번호
- MYSQL_DATABASE: 기본 momo_db
- JWT_SECRET: 기존 로그인 토큰과 호환되어야 하는 경우 기존 키를 유지한다. 신규 운영이면 충분히 강한 랜덤 키를 생성한다.
- SERVICE_TOKEN: RAG 서비스 간 공유 토큰
- FIREBASE_CREDENTIALS_HOST_PATH: 서버의 Firebase 서비스 계정 JSON 파일 경로

EC2 메모리 프로파일:
- 인스턴스 프로파일: MOMO_EC2_PROFILE=micro
- RAG를 사용하지 않을 때: RAG_ENABLED=false
- 실제 Atlas/OpenAI RAG를 켤 때: RAG_ENABLED=true, RAG_ENGINE=atlas, RAG_MAX_WORKER_THREADS=2
- RAG 활성 시 배포 스크립트가 Compose의 rag 프로파일을 켜고 FastAPI healthcheck가 통과해야 백엔드 배포를 진행한다.

micro 프로파일은 활성 Swap이 최소 512 MiB 이상이어야 배포를 허용하며, RAG_ENABLED=true인 경우에는 1 GiB 이상을 필수로 검사한다. 기본 설정 스크립트는 기존 EBS 루트 볼륨에 1 GiB swapfile을 만든다. Docker 그룹 권한 적용을 위해 재접속한 뒤 다음을 실행한다.

```bash
cd /opt/momo
sudo bash server/scripts/configure-swap.sh
free -h
swapon --show
```

HTTP/IP 초기 운영:
- WEB_PORT=80
- MOMO_PUBLIC_URL=http://<EC2_PUBLIC_IPV4>
- MOMO_CORS_ALLOWED_ORIGINS=http://<EC2_PUBLIC_IPV4>
- MOMO_HTTPS_ENABLED=false
- NGINX_CONFIG_FILE=./nginx/default.conf
- SPRING_JPA_HIBERNATE_DDL_AUTO=validate
- SPRING_FLYWAY_ENABLED=true
- SPRING_FLYWAY_BASELINE_ON_MIGRATE=true: 기존 무이력 DB의 승인된 최초 전환 설정. 신규 설치 옵션은 false를 강제하며, 일반적인 이력 DB는 false 권장
- SPRING_FLYWAY_BASELINE_VERSION=20261130
- FIREBASE_CREDENTIALS_HOST_PATH=./momo-backend/config/firebase-service-account.json

Firebase JSON 파일은 서버의 임시 경로로 전송한 뒤 컨테이너 실행 사용자(UID 10001)가 읽을 수 있도록 소유권과 권한을 지정한다.

```bash
sudo mkdir -p /opt/momo/momo-backend/config
sudo install -o 10001 -g 10001 -m 0400 /tmp/firebase-service-account.json /opt/momo/momo-backend/config/firebase-service-account.json
sudo rm -f /tmp/firebase-service-account.json
```

Git에 커밋하거나 채팅에 붙여넣지 않는다.

실제 RAG를 켜려면 .env에서 다음 값을 설정한다. 운영 컬렉션·인덱스는 아직 미확정이므로 팀이 원본 운영 MySQL과 대응을 확정하고 준비하기 전에는 RAG_ENABLED=false를 유지한다. 아래 빈 대상은 확정 후 채운다.

```dotenv
MOMO_EC2_PROFILE=micro
RAG_ENABLED=true
RAG_ENGINE=atlas
RAG_MAX_WORKER_THREADS=2
RAG_QUERY_ENABLED=true
RAG_REINDEX_ENABLED=false
OPENAI_API_KEY=<OpenAI API 키>
MONGODB_URI=<MongoDB Atlas 연결 문자열>
PROD_MONGODB_DB=momo_rag
PROD_MONGODB_COLLECTION=
PROD_ATLAS_INDEX_NAME=
DAILY_EMBEDDING_REQUESTS=100
DAILY_LLM_REQUESTS=40
```

`SERVICE_TOKEN`은 기존처럼 백엔드와 FastAPI가 공유하는 값으로 유지한다. MongoDB Atlas에는 `PROD_MONGODB_DB`, `PROD_MONGODB_COLLECTION`, `PROD_ATLAS_INDEX_NAME`, `EMBEDDING_DIMENSIONS=1536`에 맞는 컬렉션·벡터 인덱스가 준비되어 있어야 한다. 키와 연결 문자열은 Git·채팅에 올리지 않는다.

RAG를 끄면 배포 스크립트가 기존 RAG 컨테이너를 정리한다. 켜면 RAG를 먼저 기동하고 /health readiness가 통과해야 배포를 계속한다. Atlas 모드의 readiness는 MongoDB ping을 확인하며 OpenAI 유료 요청은 보내지 않는다. 실제 질문·색인 시 OpenAI 및 Atlas 사용료가 별도로 발생할 수 있다. 기본 API 예산은 일일 embedding 100회·LLM 40회로 낮춰 두었으며 이는 청구 금액 보증이나 AWS 비용 제한이 아니다.

카카오/네이버/Google OAuth redirect URI는 도메인 및 HTTPS를 설정한 뒤 각 제공자 콘솔과 .env를 동일하게 갱신한다. 공인 IP HTTP 환경에서는 소셜 로그인이 제공자 정책에 의해 거절될 수 있다.

## 5. GitHub Actions CI/CD 및 이미지 레지스트리

배포는 `madison-yoon/MOMO` 저장소의 GitHub Actions가 수행한다.

1. PR에서는 Backend Gradle, Python RAG, Frontend, Docker Compose 통합·마이크로 프로파일 검증만 실행한다. PR과 feature 브랜치에서는 GHCR에 이미지를 게시하거나 AWS 배포를 실행하지 않는다.
2. `main`에 push되면 Backend/RAG/Frontend 및 Docker Compose·micro 프로파일 검증을 수행한다.
3. 모든 검증이 성공한 뒤 별도 `publish-images` Job이 GHCR에 Backend, Frontend, RAG 이미지를 한 번만 게시한다. 이 Job에만 `packages:write` 권한을 부여하며 PR 검증 Job에는 패키지 게시 권한을 주지 않는다.
4. 이미지 태그는 해당 main 커밋의 40자리 SHA로 고정한다.
   - `ghcr.io/madison-yoon/momo-backend:<SHA>`
   - `ghcr.io/madison-yoon/momo-frontend:<SHA>`
   - `ghcr.io/madison-yoon/momo-rag:<SHA>`
5. GHCR 게시 Job까지 포함한 CI workflow가 성공으로 완료된 후 Deploy workflow가 같은 SHA를 AWS Systems Manager(SSM)로 EC2에 전달한다. 따라서 이미지 게시가 끝나기 전에 배포가 시작되지 않는다.
6. EC2는 `/opt/momo` 저장소를 해당 SHA로 전환하고 기존 `server/scripts/deploy.sh`를 실행한다. 스크립트의 MySQL 사전검사, Flyway, Hibernate validate, Compose healthcheck, Nginx/API smoke test 및 실패 시 이전 성공 SHA 복구를 유지한다.
7. GitHub Actions는 SSM 명령이 접수된 것으로 성공 처리하지 않는다. SSM 최종 상태가 `Success`여야 배포 Job이 성공한다.

### GitHub Actions Secrets

GitHub 저장소 Settings → Secrets and variables → Actions → Repository secrets에 아래 값을 등록한다.

| Secret 이름 | 값 |
|---|---|
| `AWS_ACCESS_KEY_ID` | 팀에서 공동으로 사용하는 IAM Access Key ID |
| `AWS_SECRET_ACCESS_KEY` | 해당 IAM Secret Access Key |
| `AWS_EC2_INSTANCE_ID` | 시드니 리전 EC2 인스턴스 ID |

`AWS_EC2_INSTANCE_ID`는 EC2 콘솔의 Instance ID 전체를 입력한다. 형식은 `i-` 뒤에 소문자 16진수 8자리 또는 17자리이며, 인스턴스 Name, 퍼블릭 IP, ARN, URL을 넣으면 안 된다. 배포 workflow는 누락·형식 오류를 SSM 호출 전에 명확한 오류로 중단한다.
 
AWS 리전은 워크플로에 `ap-southeast-2`로 고정되어 있다. Access Key는 AWS 계정 루트 키가 아니라 배포에 필요한 권한을 부여한 IAM 사용자 키를 사용한다. 키 값은 저장소 파일, 코드, 일반 Variables에 넣지 않는다.

### IAM 권한과 EC2 사전 조건

Access Key의 IAM 사용자에는 아래 권한이 필요하다. 리소스 ARN의 `ACCOUNT_ID`와 `INSTANCE_ID`는 팀원 AWS 계정의 실제 값으로 바꾼다.

- `ssm:SendCommand`: `AWS-RunShellScript` 문서 및 지정 EC2 인스턴스 대상
- `ssm:GetCommandInvocation`: 실행 결과 조회

EC2에는 SSM Agent가 설치·온라인 상태여야 하며, EC2 Instance Profile에 `AmazonSSMManagedInstanceCore` 권한이 연결되어야 한다. 보안 그룹에 SSH 인바운드 규칙을 추가하지 않아도 SSM 연결은 가능하다. 단, 인스턴스에서 SSM 서비스로 나가는 HTTPS 통신이 가능해야 한다.

EC2 최초 구성은 다음 조건을 충족해야 한다.

- 저장소가 `/opt/momo`에 clone되어 있고 해당 디렉터리 소유자가 Docker 실행 권한을 가진 운영 사용자여야 한다.
- 운영 `.env`, Firebase 서비스 계정 JSON, Swap 및 Docker Compose가 사전에 준비되어 있어야 한다.
- 운영 `.env`와 인증 파일은 Git 추적 대상이 아니어야 한다. 배포 시 Git checkout/reset을 수행해도 유지되어야 한다.
- EC2가 비공개 GHCR 패키지를 pull한다면 EC2에 `read:packages` 권한이 있는 GHCR 인증을 미리 구성한다. AWS Access Key는 GHCR 인증을 대체하지 않는다. 공개 패키지는 별도 로그인 없이 pull할 수 있다.

### 운영·장애 대응

- 일반 배포는 main push로 자동 실행한다. 커밋 SHA를 .env에 직접 기록하거나 수동으로 이미지 태그를 변경하지 않는다.
- 수동 긴급 배포는 EC2에서 `bash server/scripts/deploy.sh <40자리-main-commit-sha>`를 사용한다.
- 애플리케이션 롤백은 `bash server/scripts/rollback.sh`를 사용한다.
- 배포 동시 실행은 GitHub Actions concurrency와 서버 배포 잠금으로 직렬화한다.
- 데이터베이스 마이그레이션은 자동 down-migration이 아니다. 애플리케이션 롤백이 DB 변경까지 되돌린다고 가정하지 않는다.


## 6. 기존 로컬 DB 이전 및 Flyway

운영 DB는 새 MySQL 컨테이너의 momo-mysql-data 볼륨에 저장한다. DB 볼륨은 컨테이너 재생성 후에도 유지되지만 백업을 대체하지 않는다.

기존 데이터를 이전하는 경우에만 아래 덤프/복원 절차를 수행한다. 완전 신규 설치는 이 절차 아래의 명시적 신규 설치 옵션을 사용한다.

1. 로컬 MySQL에서 현재 서비스가 사용하는 momo_db를 확인하고 백업을 만든다. 기존 DB에는 users, reviews, movies 등 MOMO 핵심 테이블이 존재해야 한다.
2. 로컬 MySQL에서 일관된 시점으로 덤프한다.

```bash
mysqldump --single-transaction --routines --triggers --events --hex-blob --default-character-set=utf8mb4 --databases momo_db > momo_db.sql
```

3. momo_db.sql을 SSH/SCP로 EC2에 전송한다.
4. EC2에서 .env를 완성한 후 MySQL만 시작한다.

```bash
docker compose --env-file .env -f docker-compose.deploy.yml up -d --wait mysql
```

5. SQL 덤프를 root 계정으로 가져온다.

```bash
docker compose --env-file .env -f docker-compose.deploy.yml exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot' < momo_db.sql
```

6. Flyway baseline 전에 기존 DB의 핵심 테이블을 검사한다.

```bash
docker compose --env-file .env -f docker-compose.deploy.yml exec -T mysql sh /usr/local/bin/mysql-baseline-check.sh
```

일반 배포는 기존 MOMO의 users, reviews, movies 테이블이 없으면 중단한다. 기존 DB에는 자동 DDL이나 초기화 옵션을 사용하지 않는다.

**기존 DB를 복원하지 않는 완전 신규 설치**는 덤프 복원 단계를 건너뛰고 다음 명시적 옵션을 사용한다.

```bash
bash server/scripts/deploy.sh <40자리-main-commit-sha> --initialize-empty-db <MYSQL_DATABASE와_같은_DB명>
```

성공 배포 이력과 Backend 컨테이너가 없어야 하며, MySQL 서비스의 DB명과 지정값이 같고 테이블·뷰·루틴·이벤트가 모두 비어 있어야 한다. 초기화는 자동 baseline=false에서 B20261130 + 기존 V 두 개를 실행하며 Hibernate validate와 기존 사후검사를 통과해야 성공한다. Micro 자원 제한과 기존 배포 잠금을 그대로 사용한다.

성공 이후 같은 초기화 옵션을 다시 실행하면 거부한다. 이후에는 아래 일반 배포 명령만 사용한다. 실패 시 Volume을 삭제하지 않고 부분 스키마·Migration 이력을 확인한 뒤 복구를 승인받는다. 초기화 옵션은 기존 DB 업데이트/수선 도구가 아니다.

Linux에서 설정 파일 권한을 확인한다(`server/mysql/conf.d/*.cnf`는 0644 등 다른 사용자의 쓰기 권한이 없어야 한다). Windows bind mount가 0777로 보이면 MySQL이 Micro 설정을 무시할 수 있다. 이 경우 Linux 파일시스템에 올바른 권한으로 배치하며 RAM/CPU 제한을 늘려 우회하지 않는다.

7. 검증된 main 커밋 SHA로 배포 스크립트를 실행한다. Spring Boot가 기동할 때 Flyway가 먼저 버전 마이그레이션을 수행하고, Hibernate validate가 뒤이어 전체 엔티티 스키마를 검사한다.

```bash
bash server/scripts/deploy.sh <40자리-main-commit-sha>
```

8. 배포 후 필수 컬럼·자료형·고유 제약조건을 전용 DB 계정으로 다시 검사한다.

```bash
docker compose --env-file .env -f docker-compose.deploy.yml exec -T mysql sh /usr/local/bin/mysql-schema-check.sh
```

Flyway는 기존 비어 있지 않은 MOMO DB를 20261130 baseline으로 등록하고 V20261201 이후 마이그레이션을 적용한다. 과거 수동 SQL 파일은 변경 이력과 참고 자료로 남겨두며 운영에서 다시 실행하지 않는다. 이후 DB 구조 변경은 새 버전의 Flyway SQL 파일로만 추가한다. 운영에서 Hibernate update/create는 사용하지 않는다.

운영 Compose는 EC2 호스트 MySQL이나 외부 DB를 직접 참조하지 않고 MySQL 8.4 컨테이너를 사용한다. 기존 데이터를 보존하려면 반드시 덤프를 새 컨테이너에 복원해야 한다. DB 볼륨은 `docker compose down -v`로 삭제하지 않는다.

## 7. 배포 및 검증

배포할 main 커밋 SHA를 확인한 뒤 다음을 실행한다.

bash server/scripts/deploy.sh <40자리-main-commit-sha>

배포 스크립트는 SHA 이미지 pull, Compose healthcheck, 홈페이지와 인증 조회 API 스모크 테스트를 수행한다. 성공한 SHA를 로컬 상태 파일에 기록하며, 이전 성공 버전이 있으면 실패 시 복구한다.

최초 배포 전에는 이전 SHA가 없으므로 애플리케이션 healthcheck 실패 시 서비스 컨테이너를 중지하고 named volume은 보존한다. 최초 배포 성공 전후로 DB 백업을 별도로 확보한다.

## 8. 배포 후 점검

- http://<EC2_PUBLIC_IPV4>/ 접속 및 React 새로고침
- 일반 회원가입/로그인 및 로그아웃
- 영화 목록/검색/상세, 포스터 로딩
- 메모 CRUD, 채팅 이미지 업로드, WebSocket 채팅
- RAG를 활성화한 경우 실제 Atlas/OpenAI 질의
- EC2 재부팅 후 모든 컨테이너 자동 기동
- MySQL 및 업로드 데이터가 named volume에 남아 있는지 확인
- 보안 그룹에서 3306, 8000, 8111이 외부에 열리지 않았는지 확인

## 9. 데이터 보존 범위

운영 데이터는 기능별로 다음 저장 위치를 사용한다.

| 데이터 | 운영 저장 위치 | 컨테이너 재생성·재시작 |
|---|---|---|
| 회원·영화·리뷰·댓글·좋아요·토큰 등 DB 데이터 | MySQL 8.4 named volume | 유지 |
| 공용 채팅 메시지 이력(최근 1,000개) | `chat_messages` 테이블 | 유지 |
| 채팅 이미지 소유자·MIME·첨부·삭제 상태 | `chat_images` 테이블 | 유지 |
| 채팅 이미지 파일 바이트 | `momo-chat-images` named volume | 유지 |
| 영화 포스터 파일 | `momo-posters` named volume | 유지 |
| RAG Stub 청크 | FastAPI 프로세스 메모리 | 소실; 실제 Atlas Engine 전환 필요 |

채팅 메시지와 이미지 메타데이터는 Flyway 마이그레이션 후 MySQL에 저장된다. 이미지 바이트는 named volume에 저장하고 DB 행에 UUID 파일명, 소유자, MIME, 첨부 상태를 연결한다. 삭제는 DB에 `deletion_pending`을 먼저 기록하고 파일 정리기가 삭제를 재시도한다. 회원 탈퇴 또는 프로세스가 중간에 종료된 경우 남은 UUID 형식의 고아 파일은 24시간 유예 후 정리한다.

## 10. 백업과 운영 주의사항

- MySQL은 정기적으로 논리 백업하고 EC2 인스턴스 외부의 안전한 위치에 복사한다.
- 포스터와 채팅 이미지 named volume도 별도로 백업한다.
- 저장소의 `server/scripts/backup.sh`는 DB 덤프와 두 파일 볼륨을 별도 압축하고 SHA-256 체크섬을 생성한다.
S3를 사용할 때는 EC2에 장기 액세스 키를 두지 않고 IAM 인스턴스 프로파일 역할을 사용한다.

1. 전용 S3 버킷을 만들고 Block Public Access 전체 활성화, 버전 관리, 기본 암호화, 객체 수명 주기 정책을 적용한다.
2. EC2 전용 IAM 역할을 만들고 인스턴스 프로파일로 연결한다. 코드나 `.env`에 Access Key/Secret Key를 저장하지 않는다.
3. 아래 정책에서 버킷 이름을 실제 값으로 바꾸고 해당 역할에만 연결한다. 권한 범위는 `momo/` 접두사로 제한한다.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "ListOnlyMomoBackupPrefix",
      "Effect": "Allow",
      "Action": ["s3:ListBucket"],
      "Resource": "arn:aws:s3:::YOUR_BACKUP_BUCKET",
      "Condition": {
        "StringLike": { "s3:prefix": ["momo", "momo/*"] }
      }
    },
    {
      "Sid": "ManageMomoBackupObjects",
      "Effect": "Allow",
      "Action": [
        "s3:PutObject",
        "s3:GetObject",
        "s3:AbortMultipartUpload"
      ],
      "Resource": "arn:aws:s3:::YOUR_BACKUP_BUCKET/momo/*"
    }
  ]
}
```

4. Ubuntu 24.04 x86_64에서는 AWS CLI v2 공식 설치 스크립트를 사용한다.

```bash
sudo apt-get update
sudo apt-get install -y unzip
curl -fsSL https://awscli.amazonaws.com/v2/install.sh | sudo bash -s -- --system
aws --version
```

AWS CLI v2 설치 문서는 [AWS 공식 안내](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html)를 따른다. 설치 후 인스턴스 프로파일이 연결됐는지 `aws sts get-caller-identity`로 확인한다. 로컬 자격 증명 파일이나 환경변수에 액세스 키를 만들지 않는다.

5. EC2의 `.env`에 `MOMO_BACKUP_S3_URI=s3://YOUR_BACKUP_BUCKET/momo`를 지정한다. 기본 SSE-S3 암호화를 사용하면 `MOMO_BACKUP_KMS_KEY_ID`는 비워 둔다.
6. 고객 관리형 KMS 키를 선택하면 위 S3 권한 외에 해당 키의 `kms:GenerateDataKey`, `kms:Encrypt`, `kms:Decrypt` 권한을 해당 키 ARN에만 부여하고 키 정책에서도 EC2 역할을 허용한다. `MOMO_BACKUP_KMS_KEY_ID`에는 키 ARN 또는 ID를 입력한다.
7. `MOMO_BACKUP_S3_URI`와 KMS 설정을 비워 두면 백업은 EC2 로컬에만 남으며 인스턴스 장애 복구 수단이 되지 않는다.

- systemd 백업 예약은 다음처럼 설치한다.
  ```bash
  sudo install -m 0644 server/systemd/momo-backup.service /etc/systemd/system/
  sudo install -m 0644 server/systemd/momo-backup.timer /etc/systemd/system/
  sudo systemctl daemon-reload
  sudo systemctl enable --now momo-backup.timer
  systemctl list-timers momo-backup.timer
  ```
- 최초 백업 이후에는 별도 복구 환경에서 DB와 파일 아카이브를 실제로 복원하는 리허설을 수행한다. 체크섬 검증만으로 복구 가능성이 증명되지는 않는다.

수동 백업은 다음 명령으로 실행하고, 상태·타이머를 확인한다.

```bash
sudo systemctl start momo-backup.service
sudo systemctl status momo-backup.service --no-pager
systemctl list-timers momo-backup.timer
```

복구는 기존 운영 DB와 업로드 파일을 백업 시점으로 덮어쓴다. 서비스 중단과 데이터 손실 영향을 검토한 뒤, DB·포스터·채팅 이미지 세 파일과 SHA-256 manifest가 같은 타임스탬프인지 확인한다. S3 백업을 복원할 때는 아래처럼 동일한 타임스탬프 폴더의 네 파일을 모두 EC2 로컬 백업 폴더로 내려받는다. `TIMESTAMP`는 실제 백업 폴더 이름으로 바꾼다.

```bash
TIMESTAMP=20261201T031500Z
BACKUP_DIR=/opt/momo/backups
S3_BACKUP_URI=s3://YOUR_BACKUP_BUCKET/momo/$TIMESTAMP
sudo mkdir -p "$BACKUP_DIR"
sudo chown "$USER":"$USER" "$BACKUP_DIR"
for FILE in \
  "momo-db-$TIMESTAMP.sql.gz" \
  "momo-posters-$TIMESTAMP.tar.gz" \
  "momo-chat-images-$TIMESTAMP.tar.gz" \
  "momo-checksums-$TIMESTAMP.sha256"; do
  aws s3 cp "$S3_BACKUP_URI/$FILE" "$BACKUP_DIR/$FILE" --only-show-errors
done
(cd "$BACKUP_DIR" && sha256sum --check "momo-checksums-$TIMESTAMP.sha256")
```

이후 아래와 같이 실행한다.

```bash
sudo MOMO_RESTORE_CONFIRM=YES bash /opt/momo/server/scripts/restore.sh \
  /opt/momo/backups/momo-db-<timestamp>.sql.gz \
  /opt/momo/backups/momo-posters-<timestamp>.tar.gz \
  /opt/momo/backups/momo-chat-images-<timestamp>.tar.gz
```

복구 스크립트는 frontend/backend를 중지하고 MySQL과 두 named volume을 복원한 뒤, backend의 Flyway·Hibernate 검증과 MySQL 필수 스키마 검사를 통과해야 frontend를 다시 노출한다. 복구 도중 오류가 발생하면 frontend/backend를 중지 상태로 두므로 로그와 DB 상태를 확인한 후 수동으로 재개한다.
- docker compose down -v는 DB와 파일 볼륨을 삭제하므로 운영에서 실행하지 않는다.
- EC2 한 대 구성은 단일 장애 지점이다. 중요한 데이터가 생기면 별도 백업 및 복구 리허설을 먼저 수행한다.
- 도메인 연결 후 A 레코드를 EC2 공인 IP에 연결하고 80/443을 설정한 뒤 HTTPS 구성을 적용한다.


## 11. 2026-12-02 AWS 최초 운영 및 인수인계 기록

이 절은 실제 운영 확인 결과다. 앞 절의 일반 배포 절차나 로컬·Docker 테스트 결과를 운영 실연동 성공으로 대체하지 않는다. 이번 PR은 로컬 `main`의 `13a59d5617597039e832ab7a104ea61995f2d5f7`을 기준으로 서버에서 적용한 네 설정 파일과 기존 운영 문서를 반영한다. 이 PR 작업에서는 AWS 재배포, 이미지 재빌드, 전체 테스트를 수행하지 않는다.

### 최초 배포 및 현재 구성

- 운영 주소: https://momo-movie.duckdns.org
- Sydney `t3.micro`와 기존 Micro 제한을 유지한다. MySQL 224 MiB, Backend 416 MiB, Nginx 48 MiB이며 운영 RAG는 `RAG_ENABLED=false`다.
- Docker Engine·Compose를 설치하고 Swap 1025 MiB를 구성했다. 유효 Swap은 1,049,596 KiB로 확인했으며 재부팅 후 유지하도록 설정했다.
- 신규 빈 운영 MySQL에 `deploy.sh <SHA> --initialize-empty-db <DB명>`의 B안으로 최초 배포했다. `B20261130` 및 기존 `V20261201`·`V20261202` 적용과 Hibernate `validate`를 확인했다. 운영 DB를 다시 초기화하지 않는다.
- MySQL·Backend·Frontend가 healthy다. DB·포스터·채팅 이미지 named volume과 Firebase 인증파일 읽기 전용 마운트를 유지한다. 컨테이너 healthy는 모든 사용자 기능 검증을 의미하지 않는다.

### DuckDNS·HTTPS·인증서 갱신

DuckDNS 도메인을 기존 Elastic IP에 연결하고 Let's Encrypt HTTP-01 webroot 인증서를 적용했다. TCP 80은 인증서 검증·HTTPS 리다이렉트에, 443은 실제 서비스에 사용한다. Backend·MySQL·RAG 포트를 추가 공개하지 않는다.

| 반영 파일 | 운영에서 확인한 변경과 목적 |
|---|---|
| `nginx/default.conf` | ACME 경로를 `location ^~ /.well-known/acme-challenge/`로 처리하여 기존 숨김 경로 차단 정규식보다 우선한다. |
| `nginx/https.conf.template` | HTTP 인증서 검증 경로에도 같은 우선순위를 적용한다. 나머지 HTTP→HTTPS, API·WebSocket·SPA 경로는 유지한다. |
| `docker-compose.https.yml` | HTTPS localhost:8443 Healthcheck로 덮어쓴다. 기존 HTTP Healthcheck가 리다이렉트를 따라 `127.0.0.1:443`에 접근하는 불일치를 피한다. |
| `docker-compose.micro.yml` | Backend Metaspace만 120→160 MiB로 변경한다. |

HTTPS Healthcheck의 `--no-check-certificate`는 컨테이너 내부 `127.0.0.1` 검사에만 사용한다. 도메인 인증서 신뢰·만료를 검증하는 검사가 아니며 외부 사용자의 TLS 검증을 끄지 않는다.

인증서 전체 디렉터리 `/etc/letsencrypt`를 같은 컨테이너 경로에 읽기 전용으로 마운트하고, 호스트 `/opt/momo/server/certbot-webroot`도 `/var/www/certbot`에 읽기 전용으로 연결한다. `live`의 심볼릭 링크가 가리키는 `archive`도 필요하므로 개별 PEM만 대체 마운트하지 않는다. `nginx/https.conf`는 템플릿에서 생성하는 운영 산출물이며 이 PR에 포함하지 않는다.

`certbot.timer`의 enabled·active 상태와 webroot 갱신 설정을 확인했다. 서버 전용 `/etc/letsencrypt/renewal-hooks/deploy/momo-nginx.sh`는 대상 인증서의 갱신 후 실제 개인키 파일에 Nginx UID 101의 읽기 ACL을 적용하고, `nginx -t` 성공 후 `momo-frontend-1`을 reload한다. 이 훅과 timer는 호스트 설정이므로 이 PR의 네 파일만으로 새 서버에 자동 설치되지 않는다. 인증서·개인키·DuckDNS 토큰은 Git에 넣지 않는다. 실제 다음 만료 주기의 자동 갱신 성공은 아직 미검증이다.

### Nginx same-origin과 WebSocket Origin 정책

현재 Docker·AWS 운영은 브라우저가 Nginx 단일 공개 주소로 접속하므로 HTTP API CORS 허용 목록은 비워 둔다. IDE에서 React 개발 서버와 Backend를 직접 실행할 때만 `MOMO_CORS_ALLOWED_ORIGINS`에 React 개발 Origin을 지정한다.

WebSocket은 handshake에 브라우저 `Origin`이 포함되므로 API CORS와 별도 허용 목록을 사용한다. Docker Compose는 `MOMO_WEBSOCKET_ALLOWED_ORIGINS`를 `MOMO_PUBLIC_URL`에서 파생한다. AWS에서는 `MOMO_PUBLIC_URL=https://<도메인>`을 지정하면 해당 HTTPS Origin만 허용한다. 이를 통해 API CORS를 열지 않으면서 동일 출처 Nginx WebSocket Upgrade를 허용한다.

### OAuth·CORS 운영 수정 및 검증 경계

운영 `.env`의 CORS 도메인 오타와 과거 IP/HTTP Callback 세 개만 수정하고 Backend만 재생성했다. 로컬 `.env`와 인증정보는 변경하지 않았다.

```dotenv
MOMO_PUBLIC_URL=https://momo-movie.duckdns.org
MOMO_CORS_ALLOWED_ORIGINS=https://momo-movie.duckdns.org
KAKAO_REDIRECT_URI=https://momo-movie.duckdns.org/oauth/kakao
NAVER_REDIRECT_URI=https://momo-movie.duckdns.org/oauth/naver
GOOGLE_REDIRECT_URI=https://momo-movie.duckdns.org/oauth/google
```

각 공급자 콘솔에도 해당 Callback을 정확히 등록해야 한다. 네이버 서비스 URL과 각 콘솔의 웹 도메인·동의/테스트 사용자 설정도 실제 앱 정책에 맞게 확인한다.

실제 운영 `/api/auth/{kakao|naver|google}/authorize` 응답은 변경 전 모두 503이었고, 변경 후 모두 200이었다. 반환된 HTTPS Callback과 Secure·HttpOnly 쿠키를 확인했다. 원인은 기존 코드가 공인 IP의 HTTP Redirect URI를 거부한 것이며 인증 로직은 변경하지 않았다. **이 기록에서 확인한 것은 인증 URL 생성까지다. 운영 3사 실계정 로그인 왕복·최초 가입·재로그인 완료는 별도 미검증으로 남긴다.** 이전 로컬/Docker OAuth 성공을 운영 로그인 완료로 인용하지 않는다.

### Metaspace OOM 및 최소 조정

기존 로그에 `java.lang.OutOfMemoryError: Metaspace` 종료가 3회 있었다. `OOMKilled=false`는 Linux 컨테이너 OOM kill이 없었다는 뜻으로, JVM 내부 Metaspace OOM을 부정하지 않는다. 120 MiB 상한에 의한 할당 실패는 확인했으나, 클래스 증가의 상세 원인이나 누수 여부까지 규명한 것은 아니다.

`JAVA_TOOL_OPTIONS`의 `-XX:MaxMetaspaceSize=120m`만 `160m`으로 바꿨다. Heap 최대 128 MiB, 초기 Heap 48 MiB, Code Cache 16 MiB, Direct Memory 16 MiB, 스레드 스택·GC·CPU·HikariCP·Tomcat 및 Backend 416 MiB 제한은 유지했다. 주요 네 영역의 상한 합계는 320 MiB이며 나머지 약 96 MiB도 스택·기타 네이티브 메모리 등에 필요하다. 이 산술값만으로 메모리 안전성을 보장하지 않는다.

Backend만 기존 deploy+micro+https Compose 조합으로 재생성했다. 최소 영화 API 확인 후 healthy, 메모리 371.5/416 MiB, 재시작 0회, 해당 컨테이너 로그 OOM 0건이었다. 이는 짧은 관측 결과이며 장기·동시 부하 안정성은 미검증이다. 재발 시 원인을 구분하고 승인된 복구안인 120m 복원 및 Backend 단독 재생성을 검토한다. 이전 120m도 OOM이 있었으므로 이를 근본 해결로 표현하지 않는다.

영화 추천 API와 라라랜드 상세(`20167904`)는 모두 200이었다. 추천은 빈 목록이며, DB 영화 50건 중 기존 추천 조건(박스오피스 이력·개봉일·순위 등)에 맞는 행이 0건인 것을 확인했다. DB/캐시 삭제나 대량 외부 수집은 하지 않았다. 전체 영화 화면의 성능·품질을 검증한 결과는 아니다.

### 실제 이미지와 배포 상태 기록 불일치

| 항목 | 인수인계 시 확인값 |
|---|---|
| 로컬 소스 기준 | `13a59d5617597039e832ab7a104ea61995f2d5f7` (PR #134 반영) |
| EC2 Git HEAD | `037bba54080245c7decfa3d91a14fa254f672a7e` + 서버 설정 수정 |
| 실행 Backend·Frontend 이미지 태그 및 revision | 모두 `037bba54080245c7decfa3d91a14fa254f672a7e` |
| FastAPI | 비활성화; 실행 이미지 없음 |
| `server/scripts/.deploy-state` | `CURRENT_SHA=037bba54080245c7decfa3d91a14fa254f672a7e`, `CURRENT_HTTPS_ENABLED=false`, `PREVIOUS_SHA` 비어 있음 |
| 실제 HTTPS | 활성, 인증서 마운트 적용 |

실행 이미지 SHA와 상태 파일의 SHA 자체는 일치하지만, 로컬 최신 소스/운영 설정과 상태 파일이 같은 배포를 나타내지 않는다. 수동 HTTPS·OAuth·JVM 조정은 성공 배포 상태 기록에 반영되지 않았다. 이번 PR에서는 운영 Git·상태 파일·이미지·컨테이너를 갱신하지 않는다. 다음 승인 배포 전에 실제 이미지·모드·Compose·소스 기준을 함께 대조하고, 기존 서버의 변경이 checkout/reset으로 유실되지 않도록 본 PR 반영 여부를 확인한다.

### 현재 상태와 후속 확인 경계 (2026-12-02)

| 항목 | 최신 상태 |
|---|---|
| HTTPS 롤백 결함 | PR #137에서 실행 중 Frontend 컨테이너의 443/HTTP 포트 바인딩을 기준으로 롤백 모드를 판별하도록 수정했다. 443·HTTP·컨테이너 미존재 회귀 테스트와 CI가 통과했다. 실제 운영 EC2 롤백 리허설은 아직 수행하지 않았다. |
| API 중복 호출·리뷰 화면 성능 | 목록 화면은 페이지 단위 요약·포스터 일괄 조회를 사용한다. 리뷰 상세의 반응 수와 현재 회원 반응을 하나의 SQL/API 요청으로 통합했고 최종 main CI가 통과했다. 운영 트래픽 성능 측정은 미실시다. |
| CodeQL 보안 경고 9건 | Access Token 메모리 보관, Refresh Token HttpOnly 쿠키, OAuth 저장 데이터 축소, 프로필 식별자 Web Storage 제거, 재발급 CSRF 검증을 적용했다. main의 Java·JavaScript/TypeScript·Python CodeQL 분석은 통과했다. 기존 알림 9건의 자동 종료 건수는 GitHub Security 화면에서 마지막 확인이 필요하며 임의 dismiss하지 않는다. |
| 이미지 게시·SSM 자동 배포 | 중복 `.github/workflows/docker-publish.yml` 경로를 제거하고 `ci.yml`의 단일 `publish-images` Job으로 통합했다. 최신 main `50e1bfd`의 Backend·Frontend·RAG 이미지 게시까지 성공했다. AWS 배포는 Repository variable/Secrets 세 값이 Actions에 빈 값으로 들어와 사전 검증에서 실패했고 AWS 인증·SSM은 시작되지 않았다. |
| OAuth 3사 | Kakao/Naver/Google authorize Callback URL 응답 200까지 확인한 기록이 있다. 각 공급자 실계정의 로그인·최초 가입·재로그인은 공급자 콘솔과 운영 자격증명을 이용한 최종 검증이 남아 있다. |
| Firebase | 서비스 계정 파일 경로·읽기 전용 마운트·이미지 형식/크기 검증 및 코드 테스트는 존재한다. 운영 Firebase Storage 실제 업로드·조회·삭제는 운영 자격증명으로 별도 확인해야 한다. |
| WebSocket | Docker/Nginx 통합 테스트에서 허용 Origin Upgrade 101, 외부 Origin 거부 403을 검증했다. 운영 로그인 Access Token으로 실제 채팅 송수신·재연결을 끝까지 확인하는 절차는 남아 있다. |
| Atlas·RAG | Stub/Mock Atlas 테스트와 t3.micro 제한 프로파일 검증은 통과했다. 운영 Atlas URI·DB·Collection·Vector Index 및 OpenAI 키/예산 검증 전에는 `RAG_ENABLED=false`를 유지한다. 운영 색인·질의는 미실행이다. |
| 운영 지속성 | Metaspace 160 MiB 조정 후 단기 t3.micro 테스트가 통과했다. 장기 메모리 추이, 재부팅/장애 복구, 실제 백업 복원, 다음 SSL 만료 주기의 자동 갱신 실적은 장기 운영 증거가 필요하다. |

GitHub Actions 배포는 저장소 로컬 또는 EC2 내부의 `.env`를 자동으로 읽지 않는다. 최신 Deploy run `46844449871`에서 `AWS_EC2_INSTANCE_ID`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`가 모두 빈 값으로 확인됐다. EC2 인스턴스 ID는 Repository variable `AWS_EC2_INSTANCE_ID`(또는 동명 Repository secret)로 제공하고, AWS 키는 Repository secrets로 제공해야 한다. 값은 채팅·문서·Git에 기록하지 않는다.

인수인계 후에도 DB·캐시·Volume 삭제, Flyway clean/repair 및 무단 원본 데이터 변경으로 문제를 우회하지 않는다. 실제 `.env`, 인증 JSON, 인증서 개인키, AWS 자격증명 및 PEM은 이 문서와 PR에서 제외한다.


### 이번 인수인계 PR의 최소 검증

- 운영 서버의 네 파일과 로컬 반영 파일의 SHA-256 일치를 확인했다.
- 가상 환경변수만 사용한 `docker compose --env-file <임시파일> -f docker-compose.deploy.yml -f docker-compose.micro.yml -f docker-compose.https.yml config --format json`으로 병합 설정을 확인했다. 416 MiB·Heap 128 MiB·Metaspace 160 MiB, HTTPS Healthcheck, 인증서 읽기 전용 마운트와 80/443 포트가 유지된다.
- 운영 HTTPS 설정이 도메인 치환한 템플릿과 일치하며 `docker exec momo-frontend-1 nginx -t`가 성공했다. reload·재배포는 수행하지 않았다.
- `git diff --check`, 추가 내용의 비밀정보 패턴·실제 로컬 비밀값 대조 및 실제 `.env` Git 제외를 확인한다. 전체 테스트·Docker 이미지 빌드·외부 실연동 검증은 이번 PR에서 재실행하지 않는다.

## 12. 2026-12-02 PR #137 병합 및 CI/CD 결과

- PR #137은 `b86aa253ced065554f7f02cf4d99fdd44c87b786`로 Squash Merge됐고, main에 반영됐다.
- PR 최신 SHA `8d3e1cb`의 Backend·Frontend·RAG·Docker Compose Production Integration/t3.micro·Browser E2E·3개 CodeQL 언어·Gemini Review가 모두 성공했다.
- main SHA `b86aa25`에서도 Backend·Frontend·RAG·Docker Compose Production Integration/t3.micro·Browser E2E·3개 CodeQL 및 GitHub Pages가 성공했다.
- 단일 GHCR 게시 Job에서 Backend, Frontend, RAG 이미지의 SHA 태그 push가 성공했다.
- AWS Deploy run `46841569205`는 `AWS_EC2_INSTANCE_ID` 값이 빈 상태로 전달되어 사전 검증에서 실패했다. AWS credentials 구성과 SSM SendCommand 단계는 skipped였으므로 이 실행은 EC2 운영 배포를 수행하지 않았다.
- 배포 workflow는 EC2 ID를 Repository variable 우선, 동명 Repository secret 차선으로 읽고, AWS 키가 비어 있으면 명확한 사유로 중단하도록 보강했다.
- Cloudflare Worker `momo` Preview는 별도 연동 체크에서 Failed / Not deployed를 반환했다. AWS 배포 파이프라인과 별개이며, Worker 필요 여부를 운영 확인하기 전에 DNS나 도메인 설정을 제거하지 않는다.

운영 배포 완료 표시는 Repository variable/secrets 설정 후 새 Deploy run에서 target validation → AWS credential configuration → SSM command ID → SSM final status `Success` → HTTPS/API/login/WebSocket/RAG smoke checks가 모두 확인된 경우에만 사용한다.


## 13. 2026-12-02 최종 main SHA 검증

최종 main SHA `50e1bfd3986b7418e654cb9fe15b5747aee82f6b`에서 다음 CI가 모두 성공했다: Backend Gradle, Frontend Test/Production Build, Python RAG, Docker Compose Production Integration (Flyway/Hibernate validate/Nginx/API/WebSocket/DB volumes/t3.micro RAG), Browser E2E, CodeQL Java/Kotlin·JavaScript/TypeScript·Python, GitHub Pages, GHCR Backend·Frontend·RAG 이미지 게시.

AWS Deploy run `46844449871`는 EC2 ID 및 AWS key 세 값이 GitHub Actions에 제공되지 않아 `Validate deployment target and commit`에서 중단됐다. AWS credentials 설정과 SSM SendCommand는 실행되지 않았으며 EC2에는 접속하지 않았다. 새 배포 완료를 위해 GitHub Settings → Secrets and variables → Actions에 Repository variable `AWS_EC2_INSTANCE_ID`, Repository secrets `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`를 등록한 후 Deploy workflow를 재실행한다.

CodeQL 3개 언어 분석은 성공했다. 다만 GitHub Security → Code scanning에 남아 있는 기존 9개 개별 알림이 모두 자동으로 Closed 상태인지 별도 UI 확인이 필요하다. 알림을 임의로 dismiss하지 않는다.
