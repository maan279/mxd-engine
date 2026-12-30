. /run/berth/env 2>/dev/null
export EDITOR=nano
if [ -n "$BASH_VERSION" ]; then
  PS1='\[\e[1;36m\]berth\[\e[0m\]:\w# '
  # Typing a tool that isn't here installs it, then runs it.
  command_not_found_handle() {
    echo "[berth] $1 is not installed yet, looking for it..." >&2
    if /usr/lib/berth/install-tool "$1" >/tmp/install.log 2>&1; then
      hash -r; "$@"
    else
      echo "[berth] No package provides '$1'. Details: /tmp/install.log" >&2; return 127
    fi
  }
fi
# Plain-output docker commands retry with PC emulation when an image has no ARM64 version.
docker() {
  case "$1" in
    pull|build) /usr/lib/berth/berth-agent fix-run docker "$@" ;;
    *) command docker "$@" ;;
  esac
}
