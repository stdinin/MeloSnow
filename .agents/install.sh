#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# 1. Initialize pinned upstream MeloX submodule
git -C "$repo_root" submodule update --init --depth=1 -- upstream/melox

# 2. Ensure OpenJDK 17 is installed (matches CI and Gradle compileOptions)
find_java17() {
  for d in /usr/lib/jvm/java-17-openjdk-* /usr/lib/jvm/temurin-17-jdk-*; do
    if [ -x "$d/bin/java" ]; then
      printf '%s\n' "$d"
      return 0
    fi
  done
  return 1
}

JAVA17_HOME="$(find_java17 || true)"
if [ -z "$JAVA17_HOME" ]; then
  sudo apt-get update -qq
  sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-17-jdk
  JAVA17_HOME="$(find_java17)"
fi

# 3. Persist JDK 17 and Android SDK exports in ~/.bashrc for non-interactive shells
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
touch "$HOME/.bashrc"
sed -i '/case \$- in/,/esac/d' "$HOME/.bashrc" 2>/dev/null || true

append_line() {
  grep -qxF "$1" "$2" || printf '%s\n' "$1" >> "$2"
}

append_line "export JAVA_HOME=$JAVA17_HOME" "$HOME/.bashrc"
append_line "export ANDROID_HOME=$SDK_DIR" "$HOME/.bashrc"
append_line "export ANDROID_SDK_ROOT=$SDK_DIR" "$HOME/.bashrc"
append_line 'export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"' "$HOME/.bashrc"

export JAVA_HOME="$JAVA17_HOME"
export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

# 4. Install required Android SDK platform, Build Tools, NDK, and CMake
missing_pkgs=()
[ -d "$SDK_DIR/platforms/android-37.1" ] || missing_pkgs+=("platforms;android-37.1")
[ -d "$SDK_DIR/build-tools/37.0.0" ] || missing_pkgs+=("build-tools;37.0.0")
[ -d "$SDK_DIR/ndk/29.0.14206865" ] || missing_pkgs+=("ndk;29.0.14206865")
[ -d "$SDK_DIR/cmake/3.22.1" ] || missing_pkgs+=("cmake;3.22.1")

if [ "${#missing_pkgs[@]}" -gt 0 ]; then
  (yes || true) | sdkmanager --sdk_root="$SDK_DIR" --install "${missing_pkgs[@]}"
fi

# 5. Configure Gradle JVM heap (avoids 2 GB OOM) and Google Maven Central mirror
mkdir -p "$HOME/.gradle/init.d"
touch "$HOME/.gradle/gradle.properties"
append_line 'org.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8' "$HOME/.gradle/gradle.properties"

onnx_ver="$(sed -n 's/^val onnxRuntimeVersion = "\([^"]*\)"/\1/p' "$repo_root/upstream/melox/android/app/build.gradle.kts" | head -n 1)"
if [ -n "$onnx_ver" ]; then
  onnx_url="https://maven-central.storage-download.googleapis.com/maven2/com/microsoft/onnxruntime/onnxruntime-android/${onnx_ver}/onnxruntime-android-${onnx_ver}.aar"
  if grep -q '^meloxOnnxRuntimeUrl=' "$HOME/.gradle/gradle.properties"; then
    sed -i "s|^meloxOnnxRuntimeUrl=.*|meloxOnnxRuntimeUrl=${onnx_url}|" "$HOME/.gradle/gradle.properties"
  else
    printf 'meloxOnnxRuntimeUrl=%s\n' "$onnx_url" >> "$HOME/.gradle/gradle.properties"
  fi
fi

cat <<'EOF' > "$HOME/.gradle/init.d/maven-central-mirror.gradle"
def mirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2/"
def rewriteRepos = { repos ->
    repos.all { repo ->
        if (repo instanceof org.gradle.api.artifacts.repositories.MavenArtifactRepository) {
            def u = repo.url?.toString() ?: ""
            if (u.startsWith("https://repo.maven.apache.org/maven2") || u.startsWith("https://repo1.maven.org/maven2")) {
                repo.setUrl(mirrorUrl)
            }
        }
    }
}
gradle.beforeSettings { settings ->
    rewriteRepos(settings.pluginManagement.repositories)
    rewriteRepos(settings.dependencyResolutionManagement.repositories)
}
gradle.allprojects { project ->
    rewriteRepos(project.buildscript.repositories)
    rewriteRepos(project.repositories)
}
EOF
