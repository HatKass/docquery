# Multi-arch images (linux/amd64 + linux/arm64) for the production stack and the Helm chart.
#
#   docker buildx create --use --name docquery-builder     # once (QEMU: docker run --privileged --rm tonistiigi/binfmt --install arm64)
#   docker buildx bake                                     # build both architectures (stays in the build cache)
#   REGISTRY=ghcr.io/<you> VERSION=0.9.0 docker buildx bake --push
#   docker buildx bake --set '*.platform=linux/arm64' --load   # one architecture into the local engine
#
# The Java and Node build stages run natively on the builder (FROM --platform=$BUILDPLATFORM): only the
# small runtime stages are emulated, so an arm64 build on an x86 laptop takes minutes, not an hour.

variable "REGISTRY" {
  default = "docquery"
}

variable "VERSION" {
  default = "local"
}

group "default" {
  targets = ["api-service", "ingestion-worker", "frontend"]
}

target "_common" {
  platforms = ["linux/amd64", "linux/arm64"]
  labels = {
    "org.opencontainers.image.source"  = "https://github.com/HatKass/docquery"
    "org.opencontainers.image.version" = VERSION
  }
}

target "api-service" {
  inherits = ["_common"]
  context  = "api-service"
  tags     = ["${REGISTRY}/api-service:${VERSION}"]
}

target "ingestion-worker" {
  inherits = ["_common"]
  context  = "ingestion-worker"
  tags     = ["${REGISTRY}/ingestion-worker:${VERSION}"]
}

target "frontend" {
  inherits = ["_common"]
  context  = "frontend"
  tags     = ["${REGISTRY}/frontend:${VERSION}"]
}
