#!/bin/bash

# Build and push multi-platform Docker images (AMD64 + ARM64)
# Usage: ./build-multiarch.sh [version]

set -e

# Default version if not provided
VERSION=${1:-v1.0.0}
DOCKER_USERNAME="xuaustin"

echo "🐳 Building multi-platform Docker images for version: $VERSION"
echo "   Platforms: linux/amd64, linux/arm64"
echo ""

# Create buildx builder if it doesn't exist
if ! docker buildx ls | grep -q multiarch; then
    echo "📦 Creating buildx builder..."
    docker buildx create --name multiarch --use
fi

# Use the multiarch builder
docker buildx use multiarch

# Docker Hub auth.
#
# A bare `docker login` always prompts, so it aborts under `set -e` on any
# non-TTY runner with "cannot perform an interactive login from a non-TTY
# device" -- before a single image is built. Checking first means an already
# authenticated machine builds straight through, and one that is not gets told
# what to run instead of a wall of buildx output ending in a 401.
echo "🔐 Checking Docker Hub auth..."
DOCKER_CFG="${DOCKER_CONFIG:-$HOME/.docker}/config.json"
HUB_URL="https://index.docker.io/v1/"

hub_authenticated() {
    [ -f "$DOCKER_CFG" ] || return 1
    # Credentials live in one of two places. With a credential helper
    # configured, config.json only names the helper and the secret is in the OS
    # keychain; without one, config.json carries a base64 "auth" string itself.
    # Checking only the first reports "not logged in" on a machine that is.
    local store
    store=$(sed -n 's/.*"credsStore"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$DOCKER_CFG" | head -1)
    if [ -n "$store" ]; then
        command -v "docker-credential-$store" > /dev/null 2>&1 || return 1
        echo "$HUB_URL" | "docker-credential-$store" get > /dev/null 2>&1
        return $?
    fi
    grep -q '"auth"[[:space:]]*:[[:space:]]*"[^"]\+"' "$DOCKER_CFG"
}

if hub_authenticated; then
    echo "   already authenticated"
elif [ -t 0 ]; then
    docker login
else
    echo "Error: not logged in to Docker Hub, and stdin is not a terminal." >&2
    echo "Run this first, then re-run the build:" >&2
    echo "    docker login -u ${DOCKER_USERNAME}" >&2
    exit 1
fi

# Build and push backend image
echo ""
echo "🏗️ Building backend image for linux/amd64 and linux/arm64..."
cd backend
docker buildx build \
  --platform linux/amd64,linux/arm64 \
  -t ${DOCKER_USERNAME}/finance-backend:${VERSION} \
  -t ${DOCKER_USERNAME}/finance-backend:latest \
  --push \
  .
cd ..

# Build and push frontend image
echo ""
echo "🏗️ Building frontend image for linux/amd64 and linux/arm64..."
cd frontend
docker buildx build \
  --platform linux/amd64,linux/arm64 \
  -t ${DOCKER_USERNAME}/finance-frontend:${VERSION} \
  -t ${DOCKER_USERNAME}/finance-frontend:latest \
  --push \
  .
cd ..

# Build and push backup image
echo ""
echo "🏗️ Building backup image for linux/amd64 and linux/arm64..."
cd backup
docker buildx build \
  --platform linux/amd64,linux/arm64 \
  -t ${DOCKER_USERNAME}/finance-backup:${VERSION} \
  -t ${DOCKER_USERNAME}/finance-backup:latest \
  --push \
  .
cd ..

# Build and push the public-entrance proxy image.
#
# It is only used with `docker compose --profile public`. Building it always
# keeps the tag in step with the other three: an image left behind at an older
# tag is the kind of thing nobody notices until the proxy is the one container
# running last month's config.
echo ""
echo "🏗️ Building proxy image for linux/amd64 and linux/arm64..."
cd deploy/proxy
docker buildx build \
  --platform linux/amd64,linux/arm64 \
  -t ${DOCKER_USERNAME}/finance-proxy:${VERSION} \
  -t ${DOCKER_USERNAME}/finance-proxy:latest \
  --push \
  .
cd ../..

echo ""
echo "✅ Multi-platform images built and pushed successfully!"
echo ""
echo "Backend images:"
echo "  - ${DOCKER_USERNAME}/finance-backend:${VERSION} (amd64 + arm64)"
echo "  - ${DOCKER_USERNAME}/finance-backend:latest (amd64 + arm64)"
echo ""
echo "Frontend images:"
echo "  - ${DOCKER_USERNAME}/finance-frontend:${VERSION} (amd64 + arm64)"
echo "  - ${DOCKER_USERNAME}/finance-frontend:latest (amd64 + arm64)"
echo ""
echo "Backup images:"
echo "  - ${DOCKER_USERNAME}/finance-backup:${VERSION} (amd64 + arm64)"
echo "  - ${DOCKER_USERNAME}/finance-backup:latest (amd64 + arm64)"
echo ""
echo "Proxy images (public entrance, --profile public only):"
echo "  - ${DOCKER_USERNAME}/finance-proxy:${VERSION} (amd64 + arm64)"
echo "  - ${DOCKER_USERNAME}/finance-proxy:latest (amd64 + arm64)"
echo ""
echo "🔍 To verify platforms:"
echo "   docker buildx imagetools inspect ${DOCKER_USERNAME}/finance-backend:latest"
echo "   docker buildx imagetools inspect ${DOCKER_USERNAME}/finance-frontend:latest"
echo "   docker buildx imagetools inspect ${DOCKER_USERNAME}/finance-backup:latest"
