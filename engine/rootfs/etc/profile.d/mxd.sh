. /run/mxd/env 2>/dev/null
export EDITOR=nano
# Typing a tool that isn't here installs it, then runs it.
mxd_missing() {
  echo "[mxd] $1 is not installed yet, looking for it..." >&2
  if /usr/lib/mxd/install-tool "$1" >/tmp/install.log 2>&1; then
    hash -r; "$@"
  else
    echo "[mxd] No package provides '$1'. Details: /tmp/install.log" >&2; return 127
  fi
}
if [ -n "$BASH_VERSION" ]; then
  PS1='\[\e[1;36m\]mxd\[\e[0m\]:\w# '
  command_not_found_handle() { mxd_missing "$@"; }
fi
# Plain-output docker commands retry with PC emulation when an image has no ARM64 version.
docker() {
  case "$1" in
    pull|build) /usr/lib/mxd/mxd-agent fix-run docker "$@" ;;
    *) command docker "$@" ;;
  esac
}
