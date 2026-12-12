#!/usr/bin/env zsh
# release.sh — Build a new BitStream release and publish it to GitHub

set -euo pipefail

# Read the current versionCode from build.gradle.kts and bump it by 1.
# versionName tracks the same number (as it has in every past release).
CURRENT_CODE=$(grep -oE 'versionCode = [0-9]+' app/build.gradle.kts | grep -oE '[0-9]+')
if [[ -z "${CURRENT_CODE:-}" ]]; then
  echo "ERROR: could not find 'versionCode = N' in app/build.gradle.kts" >&2
  exit 1
fi
VERSION_CODE=$((CURRENT_CODE + 1))
VERSION_NAME="${VERSION_CODE}"
APK_PATH="app/build/outputs/apk/release/app-release.apk"
TAG="v${VERSION_NAME}"

echo "==> Bumping version ${CURRENT_CODE} -> ${VERSION_CODE}"
echo "==> Updating version in build.gradle.kts..."
sed -i '' \
  -e "s/versionCode = [0-9]*/versionCode = ${VERSION_CODE}/" \
  -e "s/versionName = \"[^\"]*\"/versionName = \"${VERSION_NAME}\"/" \
  app/build.gradle.kts

echo "==> Building release APK..."
./gradlew clean assembleRelease --quiet

echo "==> Computing APK SHA-256..."
APK_SHA256=$(shasum -a 256 "${APK_PATH}" | awk '{print $1}')
echo "    sha256=${APK_SHA256}"

echo "==> Updating update.json..."
cat > update.json <<EOF
{
  "versionCode": ${VERSION_CODE},
  "versionName": "${VERSION_NAME}",
  "apkUrl": "https://github.com/caesiumstudio/bitstream/releases/latest/download/app-release.apk",
  "sha256": "${APK_SHA256}",
  "changelog": ""
}
EOF

echo "==> Committing version bump..."
git add app/build.gradle.kts update.json
git commit -m "Release ${TAG}"
git push origin main

echo "==> Creating GitHub release and uploading APK..."
gh release create "${TAG}" "${APK_PATH}#app-release.apk" \
  --title "BitStream ${VERSION_NAME}" \
  --notes "" \
  --latest

echo "==> Done. Release ${TAG} is live."
echo "    APK: https://github.com/caesiumstudio/bitstream/releases/latest/download/app-release.apk"
