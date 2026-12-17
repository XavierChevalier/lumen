#!/usr/bin/env bash
# Checks a release APK before it is published: it is Lumen, at the expected
# version, signed with the release key (app/release-cert.sha256). An APK signed
# with any other key cannot update the installed app, so it must never ship.
set -euo pipefail

readonly APPLICATION_ID="app.lumen.assistant"

usage() {
  echo "Usage: $(basename "$0") <apk> <version>   e.g. lumen-0.2.0.apk 0.2.0" >&2
}

build_tool() {
  local name="$1" sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [[ -z "${sdk}" ]]; then
    echo "ANDROID_HOME is not set" >&2
    return 1
  fi
  find "${sdk}/build-tools" -maxdepth 2 -name "${name}" | sort -V | tail -n 1
}

main() {
  if [[ $# -ne 2 ]]; then
    usage
    exit 2
  fi
  local apk="$1" version="$2"
  local repo_root
  repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

  local badging
  badging="$("$(build_tool aapt2)" dump badging "${apk}" | sed -n '/^package:/p')"
  if [[ "${badging}" != *"name='${APPLICATION_ID}'"* ]]; then
    echo "not ${APPLICATION_ID}: ${badging}" >&2
    exit 1
  fi
  if [[ "${badging}" != *"versionName='${version}'"* ]]; then
    echo "expected version ${version}: ${badging}" >&2
    exit 1
  fi

  # apksigner words the line differently from one build-tools version to the
  # next ("Signer #1 certificate SHA-256 digest: …", "V2 Signer: certificate
  # SHA-256 digest: …"): take every signer it lists, all must be the release key.
  local expected certs actual
  expected="$(tr -d '[:space:]' <"${repo_root}/app/release-cert.sha256")"
  certs="$("$(build_tool apksigner)" verify --print-certs "${apk}" 2>&1)"
  actual="$(sed -n 's/^.*certificate SHA-256 digest: //p' <<<"${certs}" | sort -u)"
  if [[ "${actual}" != "${expected}" ]]; then
    echo "signed with ${actual:-no certificate}, expected the release key ${expected}" >&2
    echo "apksigner said:" >&2
    echo "${certs}" >&2
    exit 1
  fi

  echo "${badging}"
  echo "signed with the release key ${actual}"
}

main "$@"
