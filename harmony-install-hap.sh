#!/usr/bin/env bash
# Build, debug-sign and install a HarmonyOS HAP without clearing app data.
set +x
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUTPUT_DIR="$ROOT/harmonyApp/entry/build/default/outputs/default"
HAP="$OUTPUT_DIR/entry-default-unsigned.hap"
SIGNED="$OUTPUT_DIR/entry-default-debug-signed.hap"
TARGET="${HDC_TARGET:-}"
BUILD=true
SCREEN_TIMEOUT_MS=""
RESTORE_SCREEN_TIMEOUT=false

usage() {
  cat <<'HELP'
Usage: ./harmony-install-hap.sh [--hap PATH] [--serial TARGET] [--keep-awake MINUTES]
       ./harmony-install-hap.sh [--serial TARGET] --restore-screen-timeout
Build the debug HAP, sign it, then install it with hdc install -r.
--hap PATH signs and installs an existing unsigned HAP, skipping the build.
--serial TARGET selects an HDC target. With multiple devices and a terminal,
the script prompts for a target. It does not launch the app.
--keep-awake MINUTES overrides the selected device's idle screen timeout
after installation and wakes its display.
--restore-screen-timeout restores the device timeout without signing or installing.

Required environment:
  HARMONY_KEYSTORE       Signing keystore file (.p12)
  HARMONY_CERT          Application certificate file (.cer)
  HARMONY_PROFILE       Debug provisioning profile (.p7b)
  HARMONY_STORE_PASSWORD  Required without an interactive terminal
                           Prompts privately when unset in a terminal
Optional environment:
  HARMONY_KEY_ALIAS     Auto-detected if the keystore has exactly one private key
  HARMONY_KEY_PASSWORD  Defaults to HARMONY_STORE_PASSWORD
  HARMONY_SIGN_ALG      Defaults to SHA256withECDSA
  HAP_SIGN_TOOL         Path to hap-sign-tool.jar, otherwise found in DEVECO_SDK_HOME
  HDC                   Path to hdc, otherwise found in PATH or DEVECO_SDK_HOME
  HDC_SERVER            Address of a running HDC server ([ip:]port)
  HDC_TARGET            Default device identifier
HELP
}

die() { printf 'error: %s\n' "$*" >&2; exit 1; }

while (($#)); do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --restore-screen-timeout) RESTORE_SCREEN_TIMEOUT=true; shift ;;
    --hap|--serial|--keep-awake)
      if (($# < 2)) || [[ -z "$2" || "$2" == --* ]]; then die "missing value for $1"; fi
      case "$1" in
        --hap) HAP="$2"; BUILD=false ;;
        --serial) TARGET="$2" ;;
        --keep-awake)
          if [[ ! "$2" =~ ^[1-9][0-9]{0,4}$ ]] || (( $2 > 35791 )); then
            die '--keep-awake requires 1 to 35791 minutes'
          fi
          SCREEN_TIMEOUT_MS=$(( $2 * 60000 )) ;;
      esac
      shift 2 ;;
    *) die "unknown option: $1" ;;
  esac
done

if [[ "$RESTORE_SCREEN_TIMEOUT" == true && ( "$BUILD" == false || -n "$SCREEN_TIMEOUT_MS" ) ]]; then
  die '--restore-screen-timeout cannot be combined with --hap or --keep-awake'
fi
SDK_TOOLS="${DEVECO_SDK_HOME:+${DEVECO_SDK_HOME%/}/default/openharmony/toolchains}"
HDC_BIN="${HDC:-hdc}"
if [[ -z "${HDC:-}" && -n "$SDK_TOOLS" && -x "$SDK_TOOLS/hdc" ]]; then HDC_BIN="$SDK_TOOLS/hdc"; fi
command -v "$HDC_BIN" >/dev/null || die 'hdc is unavailable'
HDC_ARGS=()
if [[ -n "${HDC_SERVER:-}" ]]; then HDC_ARGS=(-s "$HDC_SERVER"); fi

if [[ "$BUILD" == false ]]; then
  [[ -f "$HAP" && -r "$HAP" ]] || die "cannot read HAP: $HAP"
  HAP="$(cd -- "$(dirname -- "$HAP")" && pwd)/$(basename -- "$HAP")"
fi
targets="$("$HDC_BIN" "${HDC_ARGS[@]}" list targets)" || die 'could not list HDC targets'
DEVICES=()
while read -r serial _; do
  [[ -z "$serial" || "$serial" == '[Empty]' ]] || DEVICES+=("$serial")
done <<<"${targets//$'\r'/}"
if [[ -z "$TARGET" ]]; then
  case "${#DEVICES[@]}" in
    0) die 'no online HDC targets' ;;
    1) TARGET="${DEVICES[0]}" ;;
    *)
      [[ -t 0 ]] || die 'multiple targets; specify --serial or HDC_TARGET'
      for index in "${!DEVICES[@]}"; do printf '  %d. %s\n' "$((index + 1))" "${DEVICES[index]}"; done
      printf 'Device number: ' >&2
      read -r choice || die 'could not read device number'
      [[ "$choice" =~ ^[1-9][0-9]{0,3}$ ]] || die 'invalid device number'
      ((choice <= ${#DEVICES[@]})) || die 'invalid device number'
      TARGET="${DEVICES[choice - 1]}"
      ;;
  esac
fi
online=false
for serial in "${DEVICES[@]}"; do
  if [[ "$serial" == "$TARGET" ]]; then online=true; break; fi
done
[[ "$online" == true ]] || die "target is not online: $TARGET"

device_shell() {
  "$HDC_BIN" "${HDC_ARGS[@]}" -t "$TARGET" shell "$@"
}
if [[ "$RESTORE_SCREEN_TIMEOUT" == true ]]; then
  restore_output="$(device_shell power-shell timeout -r)" || die "could not restore screen timeout on $TARGET"
  [[ "${restore_output//$'\r'/}" == 'Restore screen off time' ]] || die "device did not confirm screen timeout restoration: $restore_output"
  printf '%s\n' "$restore_output"
  exit 0
fi

for name in HARMONY_KEYSTORE HARMONY_CERT HARMONY_PROFILE; do
  [[ -n "${!name:-}" && -f "${!name}" && -r "${!name}" ]] || die "set $name to a readable file"
done
SIGN_TOOL="${HAP_SIGN_TOOL:-${SDK_TOOLS:+$SDK_TOOLS/lib/hap-sign-tool.jar}}"
[[ -f "$SIGN_TOOL" && -r "$SIGN_TOOL" ]] || die 'set HAP_SIGN_TOOL or DEVECO_SDK_HOME'
JAVA="${JAVA_HOME:+${JAVA_HOME%/}/bin/}java"
KEYTOOL="${JAVA_HOME:+${JAVA_HOME%/}/bin/}keytool"
command -v "$JAVA" >/dev/null || die 'java is unavailable'

if [[ -z "${HARMONY_STORE_PASSWORD:-}" ]]; then
  [[ -t 0 ]] || die 'set HARMONY_STORE_PASSWORD'
  printf 'Keystore password: ' >&2
  read -r -s HARMONY_STORE_PASSWORD || die 'could not read keystore password'
  printf '\n' >&2
  [[ -n "$HARMONY_STORE_PASSWORD" ]] || die 'keystore password cannot be empty'
fi
export HARMONY_STORE_PASSWORD
KEY_PASSWORD="${HARMONY_KEY_PASSWORD:-$HARMONY_STORE_PASSWORD}"

ALIAS="${HARMONY_KEY_ALIAS:-}"
if [[ -z "$ALIAS" ]]; then
  command -v "$KEYTOOL" >/dev/null || die 'set HARMONY_KEY_ALIAS or provide keytool'
  entries="$("$KEYTOOL" -J-Duser.language=en -J-Duser.country=US -list -v \
    -keystore "$HARMONY_KEYSTORE" -storepass:env HARMONY_STORE_PASSWORD 2>/dev/null)" ||
    die 'could not open keystore; check the file and HARMONY_STORE_PASSWORD'
  mapfile -t aliases < <(awk '/^Alias name: / { alias = substr($0, 13) } /^Entry type: PrivateKeyEntry$/ { print alias }' <<<"$entries")
  ((${#aliases[@]} == 1)) || die 'set HARMONY_KEY_ALIAS to select a private key'
  ALIAS="${aliases[0]}"
fi

if [[ "$BUILD" == true ]]; then
  if ! command -v ohpm >/dev/null || ! command -v hvigorw >/dev/null; then
    die 'ohpm and hvigorw must be in PATH to build'
  fi
  # CPF LLVM is a host executable. Check its loader before Gradle starts a long link.
  if [[ "$(uname -s)" == Linux ]] && command -v ldd >/dev/null; then
    for linker in "${KONAN_DATA_DIR:-$HOME/.konan}"/dependencies/cpf-llvm-*/bin/ld.lld; do
      [[ -x "$linker" ]] || continue
      missing="$(ldd "$linker" 2>/dev/null | awk '/=> not found/ {print $1}')" || continue
      [[ -z "$missing" ]] || die "missing host libraries for $linker: ${missing//$'\n'/, }"
    done
  fi
  (
    unset HARMONY_STORE_PASSWORD HARMONY_KEY_PASSWORD
    cd "$ROOT"
    ./gradlew :androidApp:bundleRuntime :androidApp:prepareScrcpyServer :tvInputMethod:assembleDebug --no-daemon
    ./gradlew -p harmonyApp publishHarmonyLibraries prepareHarmonyRuntime --no-daemon
    python3 scripts/prepare-harmony-crypto.py
    cd harmonyApp
    ohpm install --all
    hvigorw assembleHap --mode module -p product=default -p buildMode=debug --no-daemon
  )
fi
[[ -f "$HAP" && -r "$HAP" ]] || die "cannot read unsigned HAP: $HAP"
[[ ! "$HAP" -ef "$SIGNED" && "$HAP" != "$SIGNED" ]] || die 'pass an unsigned HAP, not the signed output'

mkdir -p -- "$OUTPUT_DIR"
sign_dir="$(mktemp -d "$OUTPUT_DIR/.sign.XXXXXX")"
cleanup() {
  for entry in "$sign_dir/signed.hap" "$sign_dir/signer.log"; do
    [[ ! -f "$entry" ]] || unlink "$entry"
  done
  rmdir -- "$sign_dir"
}
trap cleanup EXIT
printf 'Signing HAP for %s\n' "$TARGET"
"$JAVA" -jar "$SIGN_TOOL" sign-app -mode localSign -keyAlias "$ALIAS" -keyPwd "$KEY_PASSWORD" \
  -appCertFile "$HARMONY_CERT" -profileFile "$HARMONY_PROFILE" -inFile "$HAP" \
  -signAlg "${HARMONY_SIGN_ALG:-SHA256withECDSA}" -keystoreFile "$HARMONY_KEYSTORE" \
  -keystorePwd "$HARMONY_STORE_PASSWORD" -outFile "$sign_dir/signed.hap" \
  >"$sign_dir/signer.log" 2>&1 || die 'HAP signing failed; check the key, certificate, profile and passwords'
[[ -s "$sign_dir/signed.hap" ]] || die 'signing completed without producing a HAP'
unset HARMONY_STORE_PASSWORD HARMONY_KEY_PASSWORD KEY_PASSWORD
mv -f -- "$sign_dir/signed.hap" "$SIGNED"

install_output="$("$HDC_BIN" "${HDC_ARGS[@]}" -t "$TARGET" install -r "$SIGNED")" || die "HDC install failed: $install_output"
printf '%s\n' "$install_output"
[[ "$install_output" == *'install bundle successfully'* ]] || die 'HDC did not confirm installation'
printf 'Installed on %s: %s\n' "$TARGET" "$SIGNED"
if [[ -n "$SCREEN_TIMEOUT_MS" ]]; then
  timeout_output="$(device_shell power-shell timeout -o "$SCREEN_TIMEOUT_MS")" ||
    die "HAP installed, but could not set the screen timeout on $TARGET"
  [[ "${timeout_output//$'\r'/}" == "Override screen off time to $SCREEN_TIMEOUT_MS" ]] ||
    die "HAP installed, but the device did not confirm the screen timeout: $timeout_output"
  printf '%s\n' "$timeout_output"
  wake_output="$(device_shell power-shell wakeup)" || die "screen timeout set, but could not wake $TARGET"
  [[ "${wake_output//$'\r'/}" == 'WakeupDevice is called' ]] || die "screen timeout set, but the device did not confirm wakeup: $wake_output"
  printf '%s\n' "$wake_output"
fi
