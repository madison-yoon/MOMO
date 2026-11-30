# React 18 / Create React App 빌드
FROM node:22-alpine AS build
WORKDIR /app

RUN corepack enable && corepack prepare yarn@1.22.22 --activate
COPY package.json yarn.lock ./
RUN yarn install --frozen-lockfile

COPY . .
# 운영은 빈 문자열을 전달해 현재 도메인의 /api 및 /ws를 사용한다.
ARG REACT_APP_API_BASE_URL=
ENV REACT_APP_API_BASE_URL=${REACT_APP_API_BASE_URL}
RUN yarn build

FROM nginx:1.30-alpine
COPY --from=build /app/build /usr/share/nginx/html
EXPOSE 80
