# Opens a shell in a container with the look of MXD Engine's terminal. Changes nothing in it.
if command -v bash >/dev/null; then
  export MXD_RC
  exec bash -c 'exec bash --rcfile <(printf %s "$MXD_RC") -i'
fi
unset MXD_RC
d=$(printf '\033[38;2;31;107;74m') g=$(printf '\033[1;38;2;0;255;156m') c=$(printf '\033[38;2;0;229;255m') r=$(printf '\033[0m')
export PS1="
$d╭─$g$MXD_NAME $c\\w
$d╰─\\[$g\\]❯❯\\[$r\\] "
exec sh
