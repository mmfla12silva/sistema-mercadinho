# Web/PWA de produção (OPS-02). Contexto de build: raiz do repositório (usa o workspace e os contratos).
#   docker build -f apps/web/Dockerfile -t mercadinho-web:<versao> .
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json tsconfig.base.json ./
COPY packages ./packages
COPY apps/web ./apps/web
# Só os workspaces necessários; o Mobile e o Desktop não entram na imagem.
RUN npm ci --workspace @mercadinho/web --include-workspace-root
RUN npm run build -w @mercadinho/web

FROM nginx:1.27-alpine
COPY apps/web/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/apps/web/dist /usr/share/nginx/html
EXPOSE 80
