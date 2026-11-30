FROM ghcr.io/astral-sh/uv:0.12.5 AS uv
FROM python:3.11-slim
COPY --from=uv /uv /usr/local/bin/uv
WORKDIR /app
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy
COPY pyproject.toml uv.lock ./
RUN --mount=type=cache,target=/root/.cache/uv uv sync --frozen --no-dev --no-install-project
COPY src ./src
RUN --mount=type=cache,target=/root/.cache/uv uv sync --frozen --no-dev --no-editable \
    && useradd --system --uid 10001 --no-create-home catalog
USER 10001
ENV AIRC_LIBRARY_DIR=/library AIRC_HOST=0.0.0.0 AIRC_PORT=8080
EXPOSE 8080
CMD ["/app/.venv/bin/airc-catalog"]
