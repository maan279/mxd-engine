# The look of MXD Engine's terminal, for bash inside a container.
[ -r /etc/bash.bashrc ] && [ -z "$MXD_SHELL" ] && { MXD_SHELL=1; . /etc/bash.bashrc; }
[ -r ~/.bashrc ] && . ~/.bashrc
_mxd_prompt() {
  local code=$? mark='\[\e[38;2;0;255;156m\]❯\[\e[38;2;0;229;255m\]❯'
  [ $code -eq 0 ] || mark='\[\e[38;2;255;59;92m\]❯\[\e[38;2;255;46;136m\]❯'
  local dim='\[\e[0;38;2;31;107;74m\]' ink='\[\e[1;38;2;4;17;11m\]'
  PS1="\n$dim╭─\[\e[38;2;0;255;156m\]\[\e[48;2;0;255;156m\]$ink󰆧 \u@${MXD_NAME:-\h} \[\e[0;48;2;0;229;255;38;2;0;255;156m\]$ink 󰉋 \w \[\e[0;38;2;0;229;255m\]\n$dim╰─$mark\[\e[0m\] "
}
PROMPT_COMMAND=_mxd_prompt
alias ls='ls --color=auto' ll='ls -lah' grep='grep --color=auto'
export LS_COLORS='di=1;38;2;0;229;255:ln=38;2;180;92;255:ex=1;38;2;0;255;156'
