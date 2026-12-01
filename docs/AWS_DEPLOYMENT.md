# MOMO AWS EC2 배포 가이드

## 1. 목표 구성

- AWS 리전: 서울(ap-northeast-2)
- OS: Ubuntu Server 24.04 LTS, x86_64
- 권장 시작 사양: t3.medium(2 vCPU / 4 GiB RAM), gp3 30 GiB
- 외부 공개: Nginx 컨테이너의 TCP 80만 공개
- 컨테이너: Nginx/React, Spring Boot, FastAPI RAG, MySQL 8.4
- 데이터: MySQL, 포스터, 채팅 이미지를 각각 Docker named volume에 보존
- 도메인이 준비되기 전에는 공인 IPv4 + HTTP를 사용한다. 도메인 연결 전에는 HTTPS와 소셜 OAuth 운영 콜백을 완료할 수 없다.

RDS, NAT Gateway, Load Balancer는 초기 구성에서 사용하지 않는다. MySQL 포트(3306), Spring Boot(8111), RAG(8000)는 호스트 포트로 공개하지 않는다.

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

HTTP/IP 초기 운영:
- WEB_PORT=80
- MOMO_PUBLIC_URL=http://<EC2_PUBLIC_IPV4>
- MOMO_CORS_ALLOWED_ORIGINS=http://<EC2_PUBLIC_IPV4>
- MOMO_HTTPS_ENABLED=false
- NGINX_CONFIG_FILE=./nginx/default.conf
- SPRING_JPA_HIBERNATE_DDL_AUTO=validate
- FIREBASE_CREDENTIALS_HOST_PATH=./momo-backend/config/firebase-service-account.json

Firebase JSON 파일은 서버의 임시 경로로 전송한 뒤 컨테이너 실행 사용자(UID 10001)가 읽을 수 있도록 소유권과 권한을 지정한다.

```bash
sudo mkdir -p /opt/momo/momo-backend/config
sudo install -o 10001 -g 10001 -m 0400 /tmp/firebase-service-account.json /opt/momo/momo-backend/config/firebase-service-account.json
sudo rm -f /tmp/firebase-service-account.json
```

Git에 커밋하거나 채팅에 붙여넣지 않는다.

RAG를 실제 Atlas/OpenAI로 운영하려면 RAG_ENGINE=atlas, RAG_ENABLED=true, OPENAI_API_KEY와 MONGODB_URI를 설정하고 Atlas 벡터 인덱스 및 네트워크 접근을 확인한다. RAG를 아직 구성하지 않았다면 RAG_ENGINE=stub, RAG_ENABLED=false로 배포한다. SERVICE_TOKEN은 stub 모드에서도 Compose 필수값이다.

카카오/네이버/Google OAuth redirect URI는 도메인 및 HTTPS를 설정한 뒤 각 제공자 콘솔과 .env를 동일하게 갱신한다. 공인 IP HTTP 환경에서는 소셜 로그인이 제공자 정책에 의해 거절될 수 있다.

## 5. 이미지 레지스트리(GHCR)

PR #98 → #99 → #100 → #101은 순서대로 연결된 변경이다. 각 PR의 CI가 통과한 뒤 순서대로 병합해야 main에 이미지 게시 워크플로가 활성화된다. PR #100의 게시 워크플로는 main 브랜치의 MOMO Build and Test가 성공한 후 세 이미지를 SHA 태그로 게시한다.

GitHub Container Registry 패키지는 저장소 공개 여부와 별개로 비공개일 수 있다. EC2에서 이미지 pull 전에 패키지 3개(momo-backend, momo-frontend, momo-rag)의 공개 여부를 확인한다.
- 공개 패키지: 인증 없이 pull 가능
- 비공개 패키지: read:packages 권한만 가진 토큰으로 서버에서 docker login ghcr.io를 실행한다. 토큰은 .env, 셸 기록, Git, 채팅에 저장하지 않는다.

이미지 태그는 main 테스트가 성공한 커밋의 40자리 SHA를 사용한다. release 태그 대신 SHA 태그를 배포에 사용한다.

## 6. 기존 로컬 DB 이전

운영 DB는 새 MySQL 컨테이너의 momo-mysql-data 볼륨에 저장한다. DB 볼륨은 컨테이너 재생성 후에도 유지되지만, 볼륨은 백업을 대체하지 않는다.

1. 로컬 MySQL에서 현재 서비스가 사용하는 momo_db를 선택하고 다음 수동 스키마 변경이 적용됐는지 확인한다. users.provider, users.provider_id, reviews.index_status, reviews.index_error, reviews.indexed_at, movies.row_version. 이 컬럼들은 각각 OAuth, RAG 색인 상태, 영화 동시성 제어에 필요하다. 관련 SQL은 momo-backend/docs/sql 및 docs/sql에 있으며 운영 DB에서 무조건 재실행하지 않는다.
2. 로컬 MySQL에서 momo_db를 일관된 시점으로 덤프한다. 예: mysqldump --single-transaction --routines --triggers --events --hex-blob --default-character-set=utf8mb4 --databases momo_db > momo_db.sql
3. momo_db.sql을 SSH/SCP로 EC2에 전송한다.
4. EC2에서 .env를 완성한 후 MySQL 서비스만 먼저 시작한다: docker compose --env-file .env -f docker-compose.deploy.yml up -d mysql
5. DB가 healthy인지 확인하고 SQL 덤프를 root 계정으로 가져온다: docker compose --env-file .env -f docker-compose.deploy.yml exec -T mysql sh -c 'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD"' < momo_db.sql
6. import가 끝나면 테이블과 주요 레코드 수를 확인한다. 기존 데이터가 필요 없고 신규 DB로 시작하는 경우에도 스키마 생성/검증 절차를 먼저 확정해야 한다.
7. 애플리케이션을 올리기 전에 전용 DB 계정으로 필수 스키마 검사를 실행한다.

```bash
docker compose --env-file .env -f docker-compose.deploy.yml exec -T mysql sh /usr/local/bin/mysql-schema-check.sh
```

검사 스크립트는 users.provider/provider_id/email 자료형과 NULL 조건, OAuth 고유 인덱스, reviews의 RAG 상태 컬럼 3개, movies.row_version의 자료형·기본값을 확인한다. 하나라도 불일치하면 백엔드 배포를 중단한다. 관련 SQL은 자동 실행하지 않으며, 검사 실패 시 해당 SQL의 적용 여부를 백업과 대상 DB 확인 후 판단한다.

운영 Compose는 새 MySQL 8.4 컨테이너와 momo-mysql-data 영속 볼륨을 사용한다. EC2 호스트나 기존 외부 MySQL을 직접 참조하지 않는다. 기존 DB를 사용하려면 위 절차대로 새 컨테이너에 덤프를 복원한다.

운영 compose의 기본 ddl-auto는 validate이며 배포 스크립트가 다른 값으로 덮어쓰는 설정을 거부한다. Hibernate가 기존 엔티티와 DB 스키마의 일치 여부를 확인하지만 DDL을 변경하지 않는다. 기존 DB 스키마를 가져오지 않은 빈 DB에 앱을 시작하면 검사 단계에서 중단된다. Hibernate update를 운영에서 무검토로 켜는 방식은 사용하지 않는다.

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

현재 애플리케이션의 보존 범위는 기능별로 다르다.

| 데이터 | 현재 저장 위치 | 컨테이너 재생성·재시작 |
|---|---|---|
| 회원·영화·리뷰·댓글·좋아요·토큰 등 DB 데이터 | MySQL named volume | 유지 |
| 영화 포스터 파일 | `momo-posters` named volume | 파일 유지 |
| 채팅 이미지 파일 | `momo-chat-images` named volume | 파일 바이트는 유지 |
| 공용 채팅 메시지 이력(최대 1,000개) | Spring Boot 메모리 | 소실 |
| 채팅 이미지 ID·소유자·메시지 연결 메타데이터 | Spring Boot 메모리 | 소실 |
| RAG Stub 청크 | FastAPI 메모리 | 소실; 실제 Atlas Engine 전환 필요 |

채팅 메시지 및 이미지 메타데이터는 현재 DB에 저장되지 않는다. 백엔드 재시작 이후 기존 채팅 이력을 복구할 수 없고, 채팅 이미지 파일만 볼륨에 남아 고아 파일이 될 수 있다. 따라서 named volume 보존 검사는 파일 보존을 의미하며 채팅 이력 복구를 보장하지 않는다. 채팅 이력을 운영 데이터로 보존해야 한다면 채팅 메시지와 이미지 메타데이터를 DB로 이전하고, 기존 메모리 자료구조를 영속 저장소로 교체하는 별도 작업이 선행되어야 한다.

## 10. 백업과 운영 주의사항

- MySQL은 정기적으로 논리 백업하고 EC2 인스턴스 외부의 안전한 위치에 복사한다.
- 포스터와 채팅 이미지 named volume도 별도로 백업한다.
- docker compose down -v는 DB와 파일 볼륨을 삭제하므로 운영에서 실행하지 않는다.
- EC2 한 대 구성은 단일 장애 지점이다. 중요한 데이터가 생기면 별도 백업 및 복구 리허설을 먼저 수행한다.
- 도메인 연결 후 A 레코드를 EC2 공인 IP에 연결하고 80/443을 설정한 뒤 HTTPS 구성을 적용한다.
