# 빌드 컨텍스트: momo-frontend/ — 기존 Yarn 잠금파일로 React를 빌드합니다.
FROM node:24-alpine AS build
WORKDIR /app

COPY package.json yarn.lock ./
RUN corepack enable \
    && corepack prepare yarn@1.22.22 --activate \
    && yarn install --frozen-lockfile

# 실제 .env와 인증 파일은 .dockerignore로 제외합니다.
COPY . .

# 브라우저에서 접근할 공개 origin만 전달합니다. /api 및 비밀값을 넣지 않습니다.
# 다음 Compose 단계에서 Nginx의 공개 주소로 지정하며 현재 기본 주소는 유지합니다.
ARG REACT_APP_API_BASE_URL=http://localhost:8111
ENV REACT_APP_API_BASE_URL=${REACT_APP_API_BASE_URL}
RUN yarn build

# 실행 이미지에는 Node·소스·빌드 도구 없이 정적 결과물만 포함합니다.
# SPA·API·WebSocket 프록시 설정은 다음 단계에서 추가합니다.
FROM nginx:1.30-alpine AS runtime
COPY --from=build /app/build /usr/share/nginx/html
EXPOSE 80
