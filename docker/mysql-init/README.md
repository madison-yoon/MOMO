# Docker 테스트 DB 초기 스키마 입력 위치

2026-12-01 로컬 MySQL 8.4.11에서 **전체 스키마 전용 DDL**을 `001_schema.sql`로 추출했습니다. 15개 테이블·113개 컬럼이며 실제 행 데이터는 포함하지 않습니다.
JPA 14개 테이블과 코드에서 현재 참조가 발견되지 않은 기존 `box_offices` 테이블을 함께 보존했습니다.
`movie_cache.content_json`만 사용자 승인으로 TEXT → MEDIUMTEXT로 변경했습니다. JPA의 MEDIUMTEXT 선언에 맞춰 Docker의 Hibernate validate를 통과시키기 위한 초기 DDL 보정이며, 기존 로컬 DB와 Java Entity는 변경하지 않았습니다. 나머지 스키마와 제약조건은 보존했습니다.
데이터 INSERT, 개인정보, 계정 비밀번호, DB 덤프를 이 폴더에 넣지 않습니다.
데이터 없는 DDL을 검토했고 기존 Docker 초기화·validate 검증에 사용했습니다. 6단계 보완에서 사용자가 이 파일의 Git 공유를 승인하여 001_schema.sql만 제외 예외로 지정했습니다. 다른 SQL은 계속 제외하며 실제 Git Add·Commit·Push는 7단계까지 보류합니다.

MySQL 공식 이미지가 이 폴더의 SQL을 실행하는 시점은 **새 Named Volume 최초 초기화 때뿐**입니다.
Compose가 생성하는 `DOCKER_MYSQL_DATABASE` 안에 테이블을 만들도록 하고, 호스트 DB 이름이나 다른 DB를 대상으로 하는 USE/CREATE DATABASE 구문을 그대로 가져오지 않습니다.
이미 초기화된 Volume에는 SQL을 추가해도 자동 적용되지 않습니다. 기존 Volume을 임의 삭제하지 말고 별도 승인 후 테스트 DB에만 적용합니다.

`momo-backend/docs/sql/`의 OAuth/RAG SQL은 기존 테이블 대상 보완 스크립트이며 전체 초기 스키마가 아닙니다.
이 스크립트들을 무조건 이어 붙이거나 자동 실행하지 않습니다. 전체 DDL에 반영된 컬럼/제약을 확인하고 필요한 보완만 판단합니다.
현재 14개 JPA 테이블의 존재는 MySQL healthcheck로, 컬럼 및 자료형은 Hibernate validate로 검사합니다.
검사 통과는 UNIQUE/FK/인덱스 전체가 운영 스키마와 같다는 보장이 아니므로 승인된 기준 DDL 검토가 필요합니다.
