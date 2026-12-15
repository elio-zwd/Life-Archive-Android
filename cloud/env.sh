# 由 setup.sh 和 gradlew 在 Bash 中加载。
setup_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)/.life-archive-cloud"
export JAVA_HOME="$setup_root/jdk-17.0.21+9"
export ANDROID_HOME="$setup_root/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_USER_HOME="$setup_root/android-user"
export GRADLE_USER_HOME="$setup_root/gradle"
export npm_config_cache="$setup_root/npm-cache"
export LIFE_ARCHIVE_BROWSER=/usr/bin/chromium
export LIFE_ARCHIVE_EVIDENCE="$setup_root/evidence"
export TEMP="$setup_root/tmp"
export TMP="$TEMP"
mkdir -p "$TEMP" "$setup_root/java-home"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/19.0/bin:$ANDROID_HOME/platform-tools:$PATH"
# JVM 不自动读取 HTTPS_PROXY；使用平台代理与系统 CA，保留 TLS 验证。
life_archive_jvm_proxy=$(python3 - <<'PY'
import os
from urllib.parse import urlparse
p=urlparse(os.environ.get('HTTPS_PROXY',''))
if p.hostname:
 print(f'-Dhttps.proxyHost={p.hostname} -Dhttps.proxyPort={p.port or 80} -Dhttp.proxyHost={p.hostname} -Dhttp.proxyPort={p.port or 80} -Dhttp.nonProxyHosts=localhost|127.*|[::1]')
PY
)
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }$life_archive_jvm_proxy -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts -Duser.home=$setup_root/java-home"
unset life_archive_jvm_proxy
export CUBISM_SDK_DIR="$setup_root/CubismSdkForJava"
