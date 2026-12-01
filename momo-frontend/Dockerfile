# React 18 / Create React App build
FROM node:25-alpine AS build
WORKDIR /app

RUN corepack enable && corepack prepare yarn@1.22.22 --activate
COPY package.json yarn.lock ./
RUN yarn install --frozen-lockfile

COPY . .
# Production serves same-origin /api and /ws routes through Nginx.
ARG REACT_APP_API_BASE_URL=
ENV REACT_APP_API_BASE_URL=${REACT_APP_API_BASE_URL}
RUN yarn build

# Nginx runs as the unprivileged UID 101 and listens on 8080.
FROM nginxinc/nginx-unprivileged:1.30-alpine
COPY --from=build /app/build /usr/share/nginx/html
EXPOSE 8080
