FROM python:3.13-slim
RUN apt-get -o Acquire::Retries=8 update && apt-get -o Acquire::Retries=8 install -y --no-install-recommends tmux git curl procps && rm -rf /var/lib/apt/lists/*
# Downloads are kept between tries, so a phone's shaky connection doesn't start this over.
ENV UV_HTTP_TIMEOUT=120 UV_HTTP_RETRIES=10 UV_CONCURRENT_DOWNLOADS=4 UV_LINK_MODE=copy
RUN --mount=type=cache,target=/root/.cache \
    for i in 1 2 3 4 5; do \
      pip install --retries 10 uv && uv pip install --system claude-agent-sdk langgraph langgraph-checkpoint-postgres \
        "psycopg[binary]" langchain-openai mcp neo4j && exit 0; sleep 5; \
    done; exit 1
WORKDIR /work
COPY check.py /opt/check.py
ENV LANG=C.UTF-8 COLORTERM=truecolor MXD_NAME=workbench
COPY tmux.conf /etc/tmux.conf
COPY shell.sh /etc/mxd-shell.sh
RUN echo ". /etc/mxd-shell.sh" >> /etc/bash.bashrc
# Keeps a tmux session open to come back to: docker compose exec agent tmux attach
CMD ["sh", "-c", "tmux new-session -d -s main; exec sleep infinity"]
