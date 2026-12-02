# Flyway 기반 DB 관리

## 신규 DB와 기존 DB

Hibernate는 `validate`, Flyway는 `validate-on-migrate=true`, `clean-disabled=true`,
`out-of-order=false`를 사용한다. 서비스 실행으로 기존 DB를 자동 baseline하지 않는다.
`update/create`로 부족한 테이블을 보완하거나 기존 V 파일의 checksum을 바꾸지 않는다.

완전히 빈 MySQL 8.x DB에서는 Flyway `migrate`(Spring Boot 기동 시 자동 실행)가
다음 SQL을 순서대로 실행한다.

1. `B20261130__create_momo_schema.sql`: Entity 16개 중 채팅을 제외한 기반 테이블 14개.
2. 기존 `V20261201__baseline_existing_schema_and_harden_required_columns.sql`:
   회원 OAuth 식별자·email·고유키, 리뷰 색인 상태, 영화 row_version 보강.
3. 기존 `V20261202__persist_chat_messages_and_images.sql`: 채팅 메시지·이미지 및 소유 FK.
4. Hibernate가 최종 16개 Entity의 스키마를 검증한다.

`B20261130`의 버전은 기존 수동 baseline 기준과 같고 첫 V보다 작다. 따라서 신규 DB에서도
기존 두 V의 동작을 건너뛰지 않는다. B SQL은 Entity의 컬럼/관계/인덱스와 저장소의 이전 스키마
fixture를 근거로 작성했다. 외부 ID mapping·favorite snapshot·reviews.movie_code에는
Entity에 없는 movies FK를 추가하지 않는다. 채팅의 소유자 삭제 CASCADE는 기존 V가 관리한다.
프로필·OAuth, RAG 상태, 캐시·카탈로그·API 예산·리뷰/댓글/반응·토큰 모두 포함한다.

**Baseline Migration과 baseline 명령은 다르다.** B 파일은 새 DB에 실제 DDL을 실행한다.
Flyway `baseline` 명령은 기존 DB에 이력 표식만 기록하고 테이블을 만들지 않는다.
이력이 있는 DB는 B 파일을 실행하지 않고 미적용 V만 적용한다.
[Flyway 공식 Baseline Migration 문서](https://documentation.red-gate.com/fd/baseline-migrations-273973336.html)

이력 없는 비어 있지 않은 DB는 기본 `baseline-on-migrate=false`에서 기동을 거부한다.
전환하려면 별도 승인된 작업으로 백업·복원 연습, 대상 DB 식별, 전체 Entity 스키마와 수동 SQL
적용 상태, 중복/NULL/문자열 길이·collation을 확인한 뒤 **명시적 baseline 20261130**을 수행한다.
그 후 기존 두 V 및 Hibernate validate를 검증한다. B 파일은 기존 DB의 누락 테이블을
수선하지 않는다. 단순히 users/reviews/movies 3개가 있다고 전체 JPA 호환을 보장하지 않는다.

운영 배포의 기존 MySQL/Micro 설정과 baseline 사전검사·배포 스크립트는 변경하지 않는다.
운영 Compose의 기존 `baseline-on-migrate` 기본값이 true인 점은 별도 운영 절차에 속한다.
IDE용 `.env.example`은 false이며 로컬 Compose는 false를 강제한다.
기존 실제 `.env`에 true가 남아 있다면 IDE 실행 전에 false 설정을 확인한다.
운영 신규 설치는 명시적인 `deploy.sh <SHA> --initialize-empty-db <DB명>` 옵션을 사용한다.
지정 DB가 서비스의 MYSQL_DATABASE와 같고 테이블·뷰·루틴·이벤트가 모두 없어야 하며,
성공 배포 이력이나 Backend 컨테이너가 있으면 거부한다. 초기화 실행에서만 자동 baseline을
끄고 기존 Micro 제한 안에서 B+V, Hibernate validate, 사후검사와 healthcheck를 수행한다.
기존 단일 SHA 배포 명령과 기존 DB 사전검사는 유지한다. 새 상시 컨테이너는 없다.

초기화 옵션의 재실행은 성공 이력 또는 기존 객체가 있으면 거부한다. 성공 이후에는 일반
배포 명령으로 업데이트한다. 실패한 부분 스키마는 삭제/repair/baseline하지 않고 중단한다.
Volume을 보존하고 실패 이력·적용 SQL을 확인한 뒤 백업 복원/명시적 복구를 별도 승인받는다.
B 파일 추가나 신규 설치 옵션이 기존 DB의 누락 테이블 수선·데이터 이전을 대신하지 않는다.

## 환경별 데이터 경계

| 환경 | DB 연결 / 영속성 | 스키마 관리 | Atlas 대응 |
|---|---|---|---|
| IDE | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`의 호스트 MySQL. 기존 데이터 유지 | 신규 빈 DB는 B+V, 기존 DB는 검사 후 명시적 baseline 또는 기존 이력의 V, Hibernate validate | `MONGODB_DB` / `MONGODB_COLLECTION` / `ATLAS_INDEX_NAME` |
| 로컬 Docker | `mysql:3306/${DOCKER_MYSQL_DATABASE:-momo_docker}`, 프로젝트별 `momo-local-mysql-data` Volume | B+V 자동 migrate, validate, 자동 baseline 금지 | `MONGODB_DB` / `DOCKER_MONGODB_COLLECTION` / `DOCKER_ATLAS_INDEX_NAME` |
| AWS 운영 | 기존 private mysql:3306, `momo-mysql-data` Volume. Micro 자원 제한 유지 | 기존 배포 사전검사·전환 정책 및 V, validate | `PROD_MONGODB_DB` / `PROD_MONGODB_COLLECTION` / `PROD_ATLAS_INDEX_NAME` |
| CI | 기존 H2 단위/저장소 테스트와 별도 Docker MySQL fixture | 기존 CI의 격리 fixture/update 후 validate 정책 유지. 이번 작업에서 workflow 수정 없음 | Stub/Mock만 사용 |

MySQL마다 같은 reviewId가 존재할 수 있다. 각 원본 DB에 독립 Atlas 컬렉션과 실제 존재하는
인덱스를 대응시킨다. 운영 컬렉션/인덱스는 미확정이며 누락 시 개발 대상으로 fallback하지 않는다.
서로 다른 MySQL이 같은 Atlas 컬렉션에 쓰면 안 된다. MIN_SCORE 0.78 기본값과 명시적 0.68
우선순위는 유지하며 모델·청킹·LangGraph·호출 예산 정책을 바꾸지 않는다.

## 로컬 Docker 설정

실제 `.env`는 사용자가 다음 전용 값을 준비한다. 예제는 실제 인증값이 아니다.

| 변수 | 형식 / 목적 |
|---|---|
| `DOCKER_MYSQL_DATABASE` | MySQL schema 식별자, 기본 `momo_docker` |
| `DOCKER_DB_USERNAME` | Docker 전용 일반 사용자 이름. root 사용 금지 |
| `DOCKER_DB_PASSWORD` | 해당 사용자의 별도 비밀번호, 비어 있으면 설정 검사 실패 |
| `DOCKER_MYSQL_ROOT_PASSWORD` | 신규 로컬 MySQL 관리 비밀번호, 비어 있으면 설정 검사 실패 |

기존 `DB_*`와 `MYSQL_*` 값은 IDE/운영용으로 보존한다. 로컬 `DOCKER_DB_URL`은 폐기했으며
설정해도 사용하지 않는다. Backend URL은 mysql 서비스에 고정해 오래된 `.env`의 호스트 DB
주소로 연결되는 것을 방지한다. Backend와 mysql 계정/스키마는 같은 DOCKER 변수로 연결한다.
mysql healthcheck는 앱 계정으로 TCP 접속과 SELECT 1을 확인하고 Backend는 healthy를 기다린다.
mysql은 `momo-local-data` internal 네트워크만, Backend는 앱·DB 네트워크 양쪽에 연결된다.
Frontend/RAG에는 DB 네트워크를 연결하지 않으며 MySQL 호스트 포트를 공개하지 않는다.

운영 Compose도 기본 프로젝트 이름이 momo이므로 **로컬은 고유 프로젝트 이름을 명시**한다.
운영/다른 checkout과 같은 Docker project나 외부 Volume을 공유하지 않는다.

```powershell
docker compose -p momo-local --env-file .env -f docker-compose.yml config --quiet
# 환경별 Atlas 대응과 신규 로컬 DB 대상 확인 후, MySQL만 먼저 준비 가능
docker compose -p momo-local --env-file .env -f docker-compose.yml up -d --wait mysql
```

MySQL 이미지의 MYSQL_* 초기화는 빈 Volume에서만 적용된다. 기존 Volume의 계정/비밀번호를
`.env`만 바꿔서 회전시키지 않는다. 일반 stop/start 또는 down/up은 데이터를 보존한다.
`down -v`, `volume prune`, Flyway clean은 사용하지 않는다. 기존 IDE 데이터를 자동 복사하지
않으며 Docker용 DB는 새 데이터로 시작한다. 실제 초기화/마이그레이션 실행은 Backend가 담당한다.

## 격리된 회귀 검증

`FlywayMySqlIntegrationTest`는 명시적 opt-in과 `momo_stage4_<12자리 hex>` URL만 허용한다.
기존 DB/`.env`로 기본 실행되지 않는다. 전용 MySQL 컨테이너·네트워크·Volume을 먼저 만든 뒤,
검증 JVM도 `--network container:<검증 MySQL ID>`로 같은 격리 네트워크 안에서 실행하면
호스트 포트 공개 없이 `127.0.0.1:3306`으로 접속할 수 있다. 비밀번호는 검증 전용 가짜 값만 사용한다.

```powershell
# 이미 생성한 검증 DB만 지정. 아래 명령은 해당 DB에 접근 가능한 격리 JVM에서 실행한다.
# 컨테이너에서 MySQL 네트워크를 공유하는 경우 <포트>는 3306이다.
$env:MOMO_FLYWAY_MYSQL_ISOLATED='true'
$env:MOMO_FLYWAY_MYSQL_URL='jdbc:mysql://127.0.0.1:<포트>/momo_stage4_<12자리hex>?useSSL=false&allowPublicKeyRetrieval=true'
$env:MOMO_FLYWAY_MYSQL_PASSWORD='<검증용 가짜 root 비밀번호>'
cd momo-backend
.\gradlew.bat --no-daemon test --tests '*FlywayMySqlIntegrationTest'
```

테스트는 빈 DB B+V 실행/중복 방지, DB 전용 Spring Boot 컨텍스트의 실제 Hibernate validate,
Entity 인덱스·고유키·NOT NULL·FK·기본값, V20261201에서 다음 버전 업그레이드와 가상 행 보존,
기존 최소 fixture의 미관리 DB 거부 및 명시적 baseline 후 V 적용을 검사한다.
기존 최소 fixture는 테이블 3개의 일부 컬럼만 포함하므로 실제 운영 이전 스키마 전체나
그 스키마의 Hibernate validate를 입증하지 않는다. 운영 DB의 백업 복원 rehearsal은 별도다.
컨테이너 재시작/재생성 및 Volume 데이터 보존은 검증 도구에서 확인한다.
