FROM kalilinux/kali-rolling
RUN apt-get -o Acquire::Retries=8 update && apt-get -o Acquire::Retries=8 install -y --no-install-recommends \
      tmux nmap curl git python3 netcat-traditional iputils-ping dnsutils nano ca-certificates && rm -rf /var/lib/apt/lists/*
CMD ["sh", "-c", "tmux new-session -d -s main; exec sleep infinity"]
