#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation}"
bash ./gradlew :scanner-core:test :sample-kotlin:assembleDebug :sample-java:assembleDebug :sample-kotlin:assembleRelease publishAllPublicationsToDistributionRepository
