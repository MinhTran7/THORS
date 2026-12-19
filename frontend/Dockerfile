# Frontend THORS cho VPS (xem deploy/oracle/docker-compose.yml):
# build trang React rồi để Caddy phục vụ, cùng tên miền với API.

# --- Bước 1: build trang web ---
FROM node:22-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# --- Bước 2: Caddy + trang đã build (Caddyfile do docker-compose gắn vào) ---
FROM caddy:2
COPY --from=build /app/dist /srv
