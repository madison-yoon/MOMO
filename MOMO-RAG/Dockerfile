# 빌드 컨텍스트: MOMO-RAG/ — 기존 CI와 같은 Python 3.14 계열을 사용합니다.
FROM python:3.14-slim
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1
WORKDIR /app

# Windows .venv를 복사하지 않고 기존 고정 의존성을 Linux 환경에 새로 설치합니다.
COPY requirements.txt ./
RUN python -m pip install --no-cache-dir -r requirements.txt \
    && python -m pip check

# 실제 .env·API 키·로컬 캐시는 .dockerignore로 제외합니다.
COPY . .
EXPOSE 8000
# 메모리 기반 호출 예산·락 정책을 유지하도록 한 프로세스로 실행합니다.
# --reload는 사용하지 않으며 기존 진단 로그는 버퍼링 없이 출력합니다.
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
