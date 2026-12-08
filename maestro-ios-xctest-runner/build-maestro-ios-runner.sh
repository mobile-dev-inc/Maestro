#!/usr/bin/env bash
set -euo pipefail

# Run from the repo root, whatever the checkout is called and wherever this is called from.
cd "$(dirname "$0")/.."

DERIVED_DATA_PATH="${DERIVED_DATA_DIR:-driver-iPhoneSimulator}"
DESTINATION="${DESTINATION:-generic/platform=iOS Simulator}"

# Determine build output directory
if [[ "$DESTINATION" == *"iOS Simulator"* ]]; then
	BUILD_OUTPUT_DIR="Debug-iphonesimulator"
elif [[ "$DESTINATION" == *"tvOS Simulator"* ]]; then
	BUILD_OUTPUT_DIR="Debug-appletvsimulator"
elif [[ "$DESTINATION" == *"tvOS"* ]] || [[ "$DESTINATION" == *"appletvos"* ]] || [[ "$DESTINATION" == *"appletvOS"* ]]; then
	BUILD_OUTPUT_DIR="Debug-appletvos"
else
	BUILD_OUTPUT_DIR="Debug-iphoneos"
fi

if [[ "$DESTINATION" == *"iOS Simulator"* ]] || [[ "$DESTINATION" == *"tvOS Simulator"* ]]; then
  DEVELOPMENT_TEAM_OPT=""
else
  echo "Building device drivers for team: ${DEVELOPMENT_TEAM}..."
	DEVELOPMENT_TEAM_OPT="DEVELOPMENT_TEAM=${DEVELOPMENT_TEAM}"
fi

if [[ -z "${ARCHS:-}" ]]; then
  if [[ "$DESTINATION" == *"iOS Simulator"* ]] || [[ "$DESTINATION" == *"tvOS Simulator"* ]]; then
    ARCHS="x86_64 arm64" # Build for all standard simulator architectures
  else
    ARCHS="arm64" # Build only for arm64 on device builds
  fi
fi

if [[ "$DESTINATION" == *"tvOS Simulator"* ]] || [[ "$DESTINATION" == *"tvOS"* ]] || [[ "$DESTINATION" == *"appletvos"* ]] || [[ "$DESTINATION" == *"appletvOS"* ]]; then
  SCHEME="maestro-driver-tvos"
else
  SCHEME="maestro-driver-ios"
fi

echo "Building iOS/tvOS driver ($SCHEME) for arch: $ARCHS for $DESTINATION"

rm -rf "$PWD/$DERIVED_DATA_PATH"
mkdir -p "$PWD/$DERIVED_DATA_PATH"

xcodebuild clean build-for-testing \
  -project ./maestro-ios-xctest-runner/maestro-driver-ios.xcodeproj \
  -derivedDataPath "$PWD/$DERIVED_DATA_PATH" \
  -scheme "$SCHEME" \
  -destination "$DESTINATION" \
  ARCHS="$ARCHS" ${DEVELOPMENT_TEAM_OPT}

# Replace the checked-in driver only once the build has succeeded, so a failed
# build leaves the existing one in place.
rm -rf "./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH"
mkdir -p "./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH"
mkdir -p "./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/$BUILD_OUTPUT_DIR"

## Copy built apps and xctestrun file
RUNNER_APP="${SCHEME}UITests-Runner.app"
cp -r \
	"./$DERIVED_DATA_PATH/Build/Products/$BUILD_OUTPUT_DIR/$RUNNER_APP" \
	"./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/$RUNNER_APP"

cp -r \
	"./$DERIVED_DATA_PATH/Build/Products/$BUILD_OUTPUT_DIR/$SCHEME.app" \
	"./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/$SCHEME.app"

# Find and copy the .xctestrun file
XCTESTRUN_FILE=$(find "$PWD/$DERIVED_DATA_PATH/Build/Products" -name "*.xctestrun" | head -n 1)
XCTESTRUN_DEST="./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/$SCHEME-config.xctestrun"
cp "$XCTESTRUN_FILE" "$XCTESTRUN_DEST"

# Normalize machine-specific absolute paths in SourceFilesCommonPathPrefix so the
# committed xctestrun is reproducible across build environments.
sed -i.bak -e "s|$PWD/|__SRCROOT__/|g" "$XCTESTRUN_DEST"
rm -f "$XCTESTRUN_DEST.bak"

WORKING_DIR=$PWD

OUTPUT_DIR=./$DERIVED_DATA_PATH/Build/Products/$BUILD_OUTPUT_DIR
cd $OUTPUT_DIR
zip -r "$WORKING_DIR/maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/$BUILD_OUTPUT_DIR/${SCHEME}UITests-Runner.zip" "./$RUNNER_APP"
zip -r "$WORKING_DIR/maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/$BUILD_OUTPUT_DIR/$SCHEME.zip" "./$SCHEME.app"

# Clean up
cd $WORKING_DIR
rm -rf "./maestro-ios-driver/src/main/resources/$DERIVED_DATA_PATH/"*.app
rm -rf "$PWD/$DERIVED_DATA_PATH"