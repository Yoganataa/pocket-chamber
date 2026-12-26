# Interactive prompt loaded from ~/.bashrc for integrated Bash terminals.
# Set POCKET_NO_PROMPT=1 before this script is sourced to keep a custom PS1.
if [ -n "${POCKET_NO_PROMPT:-}" ]; then
  return 0
fi

__terminal_prompt_update() {
  if [ -n "${POCKET_NO_PROMPT:-}" ]; then
    return 0
  fi
  local dir="${PWD##*/}"
  local branch=''

  if [ "$PWD" = "$HOME" ]; then
    dir='~'
  elif [ -z "$dir" ]; then
    dir='/'
  fi

  local repo="${PWD%/}"
  [ -n "$repo" ] || repo='/'
  while [ "$repo" != '/' ] && [ ! -e "$repo/.git" ]; do
    repo="${repo%/*}"
    [ -n "$repo" ] || repo='/'
  done

  if [ -e "$repo/.git" ] && command -v git >/dev/null 2>&1; then
    branch=$(GIT_OPTIONAL_LOCKS=0 git symbolic-ref --quiet --short HEAD 2>/dev/null) || branch=''
    if [ -z "$branch" ]; then
      branch=$(GIT_OPTIONAL_LOCKS=0 git rev-parse --short --verify HEAD 2>/dev/null) || branch=''
    fi
  fi

  # Folder and branch names cannot inject terminal control sequences.
  dir="${dir//[[:cntrl:]]/?}"
  branch="${branch//[[:cntrl:]]/?}"

  # Keep the prompt inside the terminal width, reserving five columns for readline.
  local width="${COLUMNS:-45}"
  case "$width" in
    ''|*[!0-9]*) width=45 ;;
  esac
  local limit=$((width - 5))
  [ "$limit" -ge 4 ] || limit=4
  local raw_dir_len=${#dir}
  local dir_len=$raw_dir_len
  local branch_len=${#branch}
  local available
  if [ -n "$branch" ]; then
    available=$((limit - 4))
    if [ "$available" -lt 8 ]; then
      branch=''
    else
      while [ $((dir_len + branch_len)) -gt "$available" ]; do
        if [ "$dir_len" -ge "$branch_len" ] && [ "$dir_len" -gt 8 ]; then
          dir_len=$((dir_len - 1))
        elif [ "$branch_len" -gt 8 ]; then
          branch_len=$((branch_len - 1))
        elif [ "$dir_len" -gt 1 ]; then
          dir_len=$((dir_len - 1))
        else
          branch=''
          break
        fi
      done
    fi
  fi
  if [ -z "$branch" ]; then
    available=$((limit - 3))
    [ "$available" -ge 1 ] || available=1
    dir_len=$raw_dir_len
    [ "$dir_len" -gt "$available" ] && dir_len=$available
  fi

  if [ "${#dir}" -gt "$dir_len" ]; then
    if [ "$dir_len" -le 2 ]; then
      dir="${dir:0:$dir_len}"
    else
      dir="${dir:0:$((dir_len - 2))}.."
    fi
  fi
  if [ -n "$branch" ] && [ "${#branch}" -gt "$branch_len" ]; then
    if [ "$branch_len" -le 2 ]; then
      branch="${branch:0:$branch_len}"
    else
      branch="${branch:0:$((branch_len - 2))}.."
    fi
  fi

  __terminal_prompt_dir="$dir"
  __terminal_prompt_branch="$branch"
  if [ -n "$branch" ]; then
    PS1='\[\e[1m\]${__terminal_prompt_dir}\[\e[0m\] \[\e[3m\]${__terminal_prompt_branch}\[\e[0m\] > '
  else
    PS1='\[\e[1m\]${__terminal_prompt_dir}\[\e[0m\] > '
  fi
}

if [[ $- == *i* ]]; then
  case ";${PROMPT_COMMAND:-};" in
    *";__terminal_prompt_update;"*) ;;
    *) PROMPT_COMMAND="__terminal_prompt_update${PROMPT_COMMAND:+; $PROMPT_COMMAND}" ;;
  esac
  __terminal_prompt_update
fi
