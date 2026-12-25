#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out_dir="${1:-$repo_root/build/runtime-packages}"

source_url="https://packages-cf.termux.dev/apt/termux-main/pool/main/o/opencode/opencode_2.6.7_aarch64.deb"
source_sha256="f590c60e2d01f5841e2f6cfe334f51a142d3248d74a753d7878a235892d2e84e"
source_size="44878804"

lydell_name="lydell-node-pty-android-arm64-1.2.0-beta.12.tgz"
opencode_name="opencode-pty-android-arm64-0.6.1.tgz"
lydell_sha256="986e88f2b4be4a8460fc1f08e6492e251d81d2a8aebb77591a42900f486fc82c"
opencode_sha256="83a6a3e713ecc812cab1c27e67832b42326207ae7f81e74c86b9973453ec5c70"
lydell_integrity="sha512-/hCQ9Hw07JryFrj/EGpBmLi4DjqoixTbTjMlb0DuINRSO3MAfMX03sm5LBMMFebUgBzjN8FeeYV0s71ssDwNVw=="
opencode_integrity="sha512-5+KmttPUQb4uEJPu8+ap4DPjHFCqnhW4DHwQ7WCXraTIGm1j4EDLp5XWZZPgsjjBn9P5M6eNA+gJTpjq5ukKvA=="
mtime="1985-10-26 00:00:00 UTC"

for tool in ar curl gzip openssl sha256sum tar; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "error: required tool '$tool' is not installed" >&2
    exit 1
  fi
done

work_dir="$(mktemp -d)"
trap 'rm -rf "$work_dir"' EXIT
mkdir -p "$out_dir"
out_dir="$(cd "$out_dir" && pwd)"

sha256_of() {
  local file="$1"
  local value
  value="$(sha256sum "$file" | awk '{print $1}')"
  printf '%s' "$value"
}

integrity_of() {
  local file="$1"
  printf 'sha512-%s' "$(openssl dgst -sha512 -binary "$file" | base64 -w0)"
}

build_tarball() {
  local source_dir="$1"
  local output_file="$2"
  tar --format=ustar --sort=name --mtime="$mtime" --owner=0 --group=0 --numeric-owner \
    -C "$source_dir" -cf - package | gzip -n -9 > "$output_file"
}

echo "Downloading pinned Termux OpenCode package for opencode-pty..."
curl --fail --location --silent --show-error "$source_url" -o "$work_dir/opencode.deb"
if [[ "$(stat -c '%s' "$work_dir/opencode.deb")" != "$source_size" ]]; then
  echo "error: unexpected Termux OpenCode package size" >&2
  exit 1
fi
if [[ "$(sha256_of "$work_dir/opencode.deb")" != "$source_sha256" ]]; then
  echo "error: Termux OpenCode package SHA-256 mismatch" >&2
  exit 1
fi

if [[ "$(ar t "$work_dir/opencode.deb" | grep -cx 'data.tar.xz' || true)" != "1" ]]; then
  echo "error: Termux OpenCode package has no data.tar.xz member" >&2
  exit 1
fi
mkdir -p "$work_dir/extract"
ar p "$work_dir/opencode.deb" data.tar.xz > "$work_dir/extract/data.tar.xz"
tar -xJf "$work_dir/extract/data.tar.xz" -C "$work_dir/extract"

mapfile -t pty_binaries < <(
  find "$work_dir/extract/data/data/com.termux/files/usr/lib/opencode" \
    -maxdepth 1 -type f -name 'opencode-pty*' -print
)
if [[ "${#pty_binaries[@]}" != "1" ]]; then
  echo "error: expected exactly one opencode-pty binary in the Termux package" >&2
  exit 1
fi

mkdir -p "$work_dir/node-pty/package"
cp "$repo_root/tools/runtime-packages/node-pty-android/package.json" \
  "$repo_root/tools/runtime-packages/node-pty-android/index.js" \
  "$repo_root/tools/runtime-packages/node-pty-android/LICENSE" \
  "$repo_root/tools/runtime-packages/node-pty-android/README.md" \
  "$work_dir/node-pty/package/"

mkdir -p "$work_dir/opencode-pty/package/bin"
cp "$repo_root/tools/runtime-packages/opencode-pty-android/package.json" \
  "$repo_root/tools/runtime-packages/opencode-pty-android/LICENSE" \
  "$repo_root/tools/runtime-packages/opencode-pty-android/README.md" \
  "$work_dir/opencode-pty/package/"
cp "${pty_binaries[0]}" "$work_dir/opencode-pty/package/bin/opencode-pty"
chmod 0755 "$work_dir/opencode-pty/package/bin/opencode-pty"

build_tarball "$work_dir/node-pty" "$out_dir/$lydell_name"
build_tarball "$work_dir/opencode-pty" "$out_dir/$opencode_name"

if [[ "$(sha256_of "$out_dir/$lydell_name")" != "$lydell_sha256" ]]; then
  echo "error: $lydell_name checksum differs from the pinned lockfile artifact" >&2
  exit 1
fi
if [[ "$(sha256_of "$out_dir/$opencode_name")" != "$opencode_sha256" ]]; then
  echo "error: $opencode_name checksum differs from the pinned lockfile artifact" >&2
  exit 1
fi
if [[ "$(integrity_of "$out_dir/$lydell_name")" != "$lydell_integrity" ]]; then
  echo "error: $lydell_name integrity differs from the pinned lockfile entry" >&2
  exit 1
fi
if [[ "$(integrity_of "$out_dir/$opencode_name")" != "$opencode_integrity" ]]; then
  echo "error: $opencode_name integrity differs from the pinned lockfile entry" >&2
  exit 1
fi

printf '%s\n  sha256:    %s\n  integrity: %s\n' \
  "$lydell_name" "$(sha256_of "$out_dir/$lydell_name")" "$(integrity_of "$out_dir/$lydell_name")"
printf '%s\n  sha256:    %s\n  integrity: %s\n' \
  "$opencode_name" "$(sha256_of "$out_dir/$opencode_name")" "$(integrity_of "$out_dir/$opencode_name")"
printf 'Upload both tarballs to the runtime-deps-1 GitHub Release.\n'
