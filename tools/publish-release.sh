#!/usr/bin/env bash
# Publish the current release APK to GitHub Releases.
#
# The version comes from app/version.properties (the same file read by
# app/build.gradle.kts), and the APK is taken from the release build output.
# Nothing is committed, pushed, or deleted; an existing tag/release aborts.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd -P)"

die() {
  echo "Error: $*" >&2
  exit 1
}

info() {
  echo "==> $*"
}

find_apksigner() {
  if command -v apksigner >/dev/null 2>&1; then
    command -v apksigner
    return 0
  fi

  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [[ -z "$sdk" && -f "$PROJECT_ROOT/local.properties" ]]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$PROJECT_ROOT/local.properties" | head -1)"
  fi
  [[ -n "$sdk" && -d "$sdk/build-tools" ]] || return 1

  local candidate
  candidate="$(ls -1d "$sdk"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)apksigner"
  [[ -x "$candidate" ]] || return 1
  printf '%s\n' "$candidate"
}

usage() {
  cat <<'EOF'
Usage: tools/publish-release.sh

Publishes the current release APK to GitHub Releases.

The version is read from app/version.properties. The APK is read from the
release build output (app/build/outputs/apk/release/) and is uploaded as
<app-name>-v<version>.apk under the tag v<version>.

The script never commits, pushes, deletes a release, or reuses an existing
tag. Build a signed release APK first:

  ./gradlew :app:assembleRelease

Then run:

  ./tools/publish-release.sh
EOF
}

case "${1:-}" in
  -h|--help) usage; exit 0 ;;
  "") ;;
  *) die "Unknown argument: $1 (use --help)" ;;
esac

TMP_DIR=""
cleanup() {
  if [[ -n "$TMP_DIR" && -d "$TMP_DIR" ]]; then
    rm -rf "$TMP_DIR"
  fi
}
trap cleanup EXIT
trap 'echo "Error: command failed at line $LINENO: $BASH_COMMAND" >&2' ERR

cd "$PROJECT_ROOT"

info "Checking prerequisites..."
command -v gh >/dev/null 2>&1 \
  || die "GitHub CLI (gh) is not installed. Install it from https://cli.github.com/"
command -v git >/dev/null 2>&1 || die "git is not installed."

gh auth status --hostname github.com >/dev/null 2>&1 \
  || die "Not authenticated with GitHub. Run: gh auth login"

info "Verifying Git repository..."
GIT_ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" \
  || die "Not inside a Git repository: $PROJECT_ROOT"
[[ "$(cd "$GIT_ROOT" && pwd -P)" == "$PROJECT_ROOT" ]] \
  || die "Project root ($PROJECT_ROOT) is not the Git repository root ($GIT_ROOT)."

REMOTE_URL="$(git remote get-url origin 2>/dev/null)" \
  || die "No 'origin' remote. Add it with: git remote add origin https://github.com/OWNER/REPO.git"

case "$REMOTE_URL" in
  git@github.com:*) REPO="${REMOTE_URL#git@github.com:}" ;;
  ssh://git@github.com/*) REPO="${REMOTE_URL#ssh://git@github.com/}" ;;
  https://github.com/*) REPO="${REMOTE_URL#https://github.com/}" ;;
  http://github.com/*) REPO="${REMOTE_URL#http://github.com/}" ;;
  git://github.com/*) REPO="${REMOTE_URL#git://github.com/}" ;;
  *) die "origin is not a GitHub repository URL: $REMOTE_URL" ;;
esac
REPO="${REPO%.git}"
REPO="${REPO%/}"
#echo "REPO: $REPO"
[[ "$REPO" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] \
  || die "Could not determine owner/repository from origin: $REMOTE_URL"

#(set -x; gh repo view "$REPO")

REPO_INFO="$(gh repo view "$REPO" \
  --json nameWithOwner,visibility,viewerPermission \
  -q '[.nameWithOwner, .visibility, .viewerPermission] | join(" ")' 2>/dev/null)" \
  || die "GitHub repository $REPO is not accessible. Check the origin URL and your access."
#echo "REPO_INFO: [$REPO_INFO]"
read -r REPO_FULL VISIBILITY PERMISSION <<<"$REPO_INFO" \
  || die "Could not read repository information for $REPO."
[[ -n "${REPO_FULL:-}" && -n "${VISIBILITY:-}" && -n "${PERMISSION:-}" ]] \
  || die "Could not read repository information for $REPO."

[[ "$PERMISSION" =~ ^(ADMIN|MAINTAIN|WRITE)$ ]] \
  || die "Your GitHub account does not have write access to $REPO_FULL (permission: $PERMISSION)."
[[ "$VISIBILITY" == "PUBLIC" ]] \
  || echo "Warning: $REPO_FULL is $VISIBILITY; this script targets public repositories."
echo "Repository: $REPO_FULL ($VISIBILITY)"

if [[ -n "$(git status --porcelain 2>/dev/null)" ]]; then
  echo "Warning: the working tree has uncommitted changes. The release tag will"
  echo "         point at the last commit, which may not match this APK."
fi

info "Reading application version..."
VERSION_FILE="$PROJECT_ROOT/app/version.properties"
[[ -f "$VERSION_FILE" ]] \
  || die "Missing $VERSION_FILE. Run ./tools/set-version.sh first."
# app/build.gradle.kts reads this same value and derives versionCode from it.
VERSION="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*//p' "$VERSION_FILE" \
  | head -1 | tr -d '[:space:]')"
[[ "$VERSION" =~ ^[0-9]{4}\.[0-9]{2}\.[0-9]{2}$ ]] \
  || die "Invalid versionName '$VERSION' in $VERSION_FILE (expected YYYY.MM.DD)."
VERSION_CODE="${VERSION//./}"
[[ "$VERSION_CODE" =~ ^[0-9]+$ ]] || die "Could not derive versionCode from '$VERSION'."
TAG="v$VERSION"
echo "Application version: $VERSION (versionCode $VERSION_CODE, tag $TAG)"

info "Locating APK..."
APP_MODULE=""
while IFS= read -r module; do
  candidate="$PROJECT_ROOT/$module/build/outputs/apk/release"
  if [[ -d "$candidate" ]]; then
    APP_MODULE="$module"
    APK_DIR="$candidate"
    break
  fi
done < <(sed -n 's/^[[:space:]]*include[[:space:]]*([[:space:]]*":\([^"]*\)".*/\1/p' \
  "$PROJECT_ROOT/settings.gradle.kts")

if [[ -z "$APP_MODULE" ]]; then
  APP_MODULE="app"
  APK_DIR="$PROJECT_ROOT/$APP_MODULE/build/outputs/apk/release"
fi

APK=""
if [[ -s "$APK_DIR/app-release.apk" ]]; then
  APK="$APK_DIR/app-release.apk"
elif [[ -s "$APK_DIR/app-release-unsigned.apk" ]]; then
  APK="$APK_DIR/app-release-unsigned.apk"
else
  APK="$(find "$APK_DIR" -maxdepth 1 -type f -name '*.apk' 2>/dev/null | sort | head -1 || true)"
fi
[[ -n "$APK" && -s "$APK" ]] \
  || die "No release APK found in $APK_DIR. Build it with: ./gradlew :$APP_MODULE:assembleRelease"
echo "APK: $APK"

APKSIGNER="$(find_apksigner || true)"
if [[ -n "$APKSIGNER" ]] && "$APKSIGNER" --version >/dev/null 2>&1; then
  if "$APKSIGNER" verify "$APK" >/dev/null 2>&1; then
    echo "Signature: verified"
  else
    die "The release APK is not signed ($APK); Android will refuse to install it.
Configure release signing (see README) and rebuild with:
  ./gradlew :$APP_MODULE:assembleRelease
This script will not publish an uninstallable APK."
  fi
elif [[ "$APK" == *unsigned* ]]; then
  die "The release APK appears unsigned ($APK); Android will refuse to install it.
Configure release signing (see README) and rebuild with:
  ./gradlew :$APP_MODULE:assembleRelease
This script will not publish an uninstallable APK."
else
  echo "Warning: could not verify the APK signature (apksigner unavailable)."
fi

if [[ "$APK" -ot "$VERSION_FILE" ]]; then
  echo "Warning: the APK is older than $VERSION_FILE; rebuild it before publishing."
fi

APP_NAME="$(sed -n 's/^[[:space:]]*rootProject\.name[[:space:]]*=[[:space:]]*"\(.*\)"[[:space:]]*$/\1/p' \
  "$PROJECT_ROOT/settings.gradle.kts" 2>/dev/null | head -1 || true)"
APP_NAME="${APP_NAME:-${REPO##*/}}"
SAFE_APP_NAME="$(printf '%s' "$APP_NAME" | tr ' ' '-' | tr -cd 'A-Za-z0-9._-')"
[[ -n "$SAFE_APP_NAME" ]] || SAFE_APP_NAME="app"
APK_NAME="${SAFE_APP_NAME}-v${VERSION}.apk"

info "Preparing release artifact..."
TMP_ROOT="${TMPDIR:-/tmp}"
TMP_ROOT="${TMP_ROOT%/}"
TMP_DIR="$(mktemp -d "$TMP_ROOT/publish-release.XXXXXX")" \
  || die "Could not create a temporary directory."
TMP_APK="$TMP_DIR/$APK_NAME"
cp "$APK" "$TMP_APK"
[[ -s "$TMP_APK" ]] || die "Failed to prepare release artifact: $TMP_APK"

if command -v sha256sum >/dev/null 2>&1; then
  SHA256="$(sha256sum "$TMP_APK" | awk '{print $1}')"
else
  SHA256="$(shasum -a 256 "$TMP_APK" | awk '{print $1}')"
fi
[[ "$SHA256" =~ ^[0-9a-f]{64}$ ]] || die "Could not calculate the APK SHA-256 checksum."
echo "Artifact: $APK_NAME"
echo "SHA-256:  $SHA256"

info "Checking existing GitHub release..."
if gh release view "$TAG" --repo "$REPO_FULL" >/dev/null 2>&1; then
  die "GitHub Release $TAG already exists in $REPO_FULL. Refusing to overwrite it."
fi
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null 2>&1; then
  die "Git tag $TAG already exists locally. Refusing to reuse it."
fi
REMOTE_TAG="$(git ls-remote --tags origin "refs/tags/$TAG" 2>/dev/null || true)"
if [[ -n "$REMOTE_TAG" ]]; then
  die "Git tag $TAG already exists on origin. Refusing to reuse it."
fi

HEAD_SHA="$(git rev-parse HEAD 2>/dev/null)" \
  || die "Could not resolve the current commit. Make at least one commit first."

info "Creating GitHub Release..."
info "Uploading APK..."
if ! gh release create "$TAG" "$TMP_APK" \
  --repo "$REPO_FULL" \
  --target "$HEAD_SHA" \
  --title "v$VERSION" \
  --generate-notes; then
  die "Failed to create GitHub Release $TAG. Is the current commit pushed to origin?"
fi

RELEASE_URL="$(gh release view "$TAG" --repo "$REPO_FULL" --json url -q .url 2>/dev/null)" \
  || die "Release $TAG was created, but its URL could not be read."

echo
echo "Release successfully published!"
echo "  Application version: $VERSION"
echo "  Version code:        $VERSION_CODE"
echo "  Git tag:             $TAG"
echo "  APK:                 $APK_NAME"
echo "  SHA-256:             $SHA256"
echo "  Release URL:         $RELEASE_URL"
