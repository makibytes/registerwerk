#!/bin/sh
# Resolve from Google's public mirror of Maven Central first, with Central itself as the fallback.
#
# Maven Central rate-limits shared CI runner addresses ("429 Too Many Requests"), which fails a build before
# anything is compiled. For CI only: the workflows call this after actions/setup-java (whose settings.xml it
# replaces), and the Dockerfile calls it when MAVEN_CENTRAL_MIRROR is set.
#
#   central-mirror.sh <settings.xml to write>
#
# Dependencies: the mirror is an extra repository searched before Central, so what it lacks or cannot serve still
# comes from Central. The wrapper's download of Maven itself has no fallback, so the script prints the value for
# MVNW_REPOURL only when the mirror has the wrapper's Maven version, and nothing otherwise. That download is
# checked against distributionSha256Sum wherever it comes from.
set -eu
settings=$1
mirror=${MAVEN_CENTRAL_MIRROR:-https://maven-central.storage-download.googleapis.com/maven2}

mkdir -p "$(dirname "$settings")"
cat > "$settings" <<XML
<settings>
  <profiles>
    <profile>
      <id>central-mirror</id>
      <repositories>
        <repository><id>central-mirror</id><url>$mirror</url></repository>
      </repositories>
      <pluginRepositories>
        <pluginRepository><id>central-mirror</id><url>$mirror</url></pluginRepository>
      </pluginRepositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>central-mirror</activeProfile>
  </activeProfiles>
</settings>
XML

url=$mirror/$(sed -n 's|^distributionUrl=.*/maven2/||p' "$(dirname "$0")/wrapper/maven-wrapper.properties")
if command -v curl >/dev/null 2>&1; then
  curl -fsSI -o /dev/null "$url" 2>/dev/null && echo "$mirror"
else
  wget -q --spider "$url" 2>/dev/null && echo "$mirror"
fi
exit 0
