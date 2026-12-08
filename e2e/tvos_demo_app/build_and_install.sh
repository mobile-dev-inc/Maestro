#!/usr/bin/env sh
set -eu

# Build and install MaestroTvosDemo onto either a booted tvOS Simulator or a physical Apple TV.
#
# Usage:
#   ./build_and_install.sh simulator [sim-udid]
#   ./build_and_install.sh device <udid> <apple-team-id> [bundle-id]

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT="$SCRIPT_DIR/MaestroTvosDemo.xcodeproj"
SCHEME="MaestroTvosDemo"
MODE="${1:-simulator}"

DERIVED_DATA="$(mktemp -d)"
trap 'rm -rf "$DERIVED_DATA"' EXIT

case "$MODE" in
	simulator)
		TARGET_SIM="${2:-booted}"
		xcodebuild build \
			-project "$PROJECT" \
			-scheme "$SCHEME" \
			-configuration Debug \
			-sdk appletvsimulator \
			-destination "generic/platform=tvOS Simulator" \
			-derivedDataPath "$DERIVED_DATA" \
			CODE_SIGNING_ALLOWED=NO \
			-quiet
		APP_PATH="$DERIVED_DATA/Build/Products/Debug-appletvsimulator/MaestroTvosDemo.app"
		xcrun simctl install "$TARGET_SIM" "$APP_PATH"
		echo "Installed $APP_PATH on simulator ($TARGET_SIM)"
		;;
	device)
		UDID="${2:-}"
		TEAM_ID="${3:-}"
		BUNDLE_ID="${4:-dev.mobile.maestro.tvos.demo}"
		if [ -z "$UDID" ] || [ -z "$TEAM_ID" ]; then
			echo "usage: $0 device <udid> <apple-team-id> [bundle-id]"
			exit 1
		fi
		xcodebuild build \
			-project "$PROJECT" \
			-scheme "$SCHEME" \
			-configuration Debug \
			-sdk appletvos \
			-destination "generic/platform=tvOS" \
			-derivedDataPath "$DERIVED_DATA" \
			DEVELOPMENT_TEAM="$TEAM_ID" \
			PRODUCT_BUNDLE_IDENTIFIER="$BUNDLE_ID" \
			-allowProvisioningUpdates \
			-quiet
		APP_PATH="$DERIVED_DATA/Build/Products/Debug-appletvos/MaestroTvosDemo.app"
		xcrun devicectl device install app --device "$UDID" "$APP_PATH"
		echo "Installed $APP_PATH ($BUNDLE_ID) on device $UDID"
		;;
	*)
		echo "usage: $0 <simulator [sim-udid] | device <udid> <apple-team-id> [bundle-id]>"
		exit 1
		;;
esac
