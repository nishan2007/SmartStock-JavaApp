#!/usr/bin/env bash
set -euo pipefail
umask 077

APP_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
MODE="server"
RESET_LOCAL_DB="no"
for arg in "$@"; do
  case "$arg" in
    server|client|remote-admin)
      MODE="$arg"
      ;;
    --reset-local-db)
      RESET_LOCAL_DB="yes"
      ;;
    --help|-h)
      cat <<'EOF'
SmartStock macOS installer

Usage:
  install.command [server|client|remote-admin] [--reset-local-db]

Default behavior is an in-place repair/upgrade:
  - installs missing runtime dependencies
  - starts PostgreSQL
  - creates/repairs SmartStock DB roles
  - creates the database if missing
  - reapplies schema/grants
  - rewrites SmartStock config and credentials files
  - rebuilds launchers

--reset-local-db is destructive. It drops and recreates the local SmartStock
database after confirmation.
EOF
      exit 0
      ;;
    *) printf 'Unknown installation option: %s\n' "$arg" >&2; exit 2 ;;
  esac
done
die() {
  printf '%s\n' "$1" >&2
  exit 1
}

# Read only values written by SmartStock. Never execute a credentials note.
setting() {
  [[ -f "$1" ]] || return 0
  awk -v name="$2" 'index($0,name "=")==1 {
    value=substr($0,length(name)+2); sub(/\r$/,"",value)
    if (value ~ /^\047.*\047$/ || value ~ /^".*"$/) value=substr(value,2,length(value)-2)
    print value;exit
  }' "$1"
}

ROOT="${HOME}/.smartstock"
PROFILE="${SMARTSTOCK_ENVIRONMENT:-$(setting "$ROOT/active-environment.properties" environment)}"
case "$(printf '%s' "$PROFILE" | tr '[:upper:]' '[:lower:]')" in
  prod|production) PROFILE=production ;;
  ''|dev|development|test|testing|staging) PROFILE=development ;;
  *) die "Choose the production or development SmartStock environment." ;;
esac
PROFILE_DIR="$ROOT/profiles/$PROFILE"
CONFIG_PATH="$PROFILE_DIR/database.properties"
CREDENTIALS_PATH="$PROFILE_DIR/database-credentials.txt"
PREVIOUS_CONFIG="$CONFIG_PATH"
PREVIOUS_NOTE="$CREDENTIALS_PATH"
if [[ "$PROFILE" == development ]]; then
  [[ -f "$PREVIOUS_CONFIG" ]] || PREVIOUS_CONFIG="$ROOT/database.properties"
  [[ -f "$PREVIOUS_NOTE" ]] || PREVIOUS_NOTE="$ROOT/database-credentials.txt"
fi
PREFIX="smartstock-$PROFILE-"
DB_NAME="${SMARTSTOCK_DB_NAME:-}"
DB_USER="${SMARTSTOCK_DB_USER:-}"
DB_PASSWORD="${SMARTSTOCK_DB_PASSWORD:-}"
unset SMARTSTOCK_DB_PASSWORD SMARTSTOCK_DB_USER SMARTSTOCK_DB_MODE SMARTSTOCK_DB_URL
DB_PORT="${SMARTSTOCK_DB_PORT:-}"
SYNC_INTERVAL="${SMARTSTOCK_SYNC_INTERVAL:-$(setting "$PREVIOUS_CONFIG" sync.interval.seconds)}"
SYNC_INTERVAL="${SYNC_INTERVAL:-60}"
[[ "$SYNC_INTERVAL" =~ ^[1-9][0-9]*$ ]] || die "Invalid synchronization interval."
BACKUP_SUFFIX="$(date +%Y%m%d-%H%M%S)-$$"

log() {
  printf '\n==> %s\n' "$1"
}

require_command() {
  command -v "$1" >/dev/null 2>&1
}

generate_password() {
  if require_command openssl; then
    openssl rand -base64 24 | tr -d '/+=' | cut -c 1-24
  else
    uuidgen | tr -d '-' | cut -c 1-24
  fi
}

looks_like_placeholder() {
  [[ "${1:-}" =~ ^SMARTSTOCK_[A-Z0-9_]+$ || "${1:-}" =~ ^\$\{SMARTSTOCK_[A-Z0-9_]+\}$ ]]
}

clean_placeholder() {
  local value="${1:-}"
  if looks_like_placeholder "$value"; then
    printf ''
  else
    printf '%s' "$value"
  fi
}

profile_secret() {
  local value
  value="$(security find-generic-password -w -s com.smartstock.database -a "${PREFIX}$1" 2>/dev/null || true)"
  if [[ -z "$value" && "$PROFILE" == development ]]; then
    value="$(security find-generic-password -w -s com.smartstock.database -a "$1" 2>/dev/null || true)"
  fi
  printf '%s' "$value"
}

load_or_create_credentials() {
  if [[ "$(setting "$PREVIOUS_CONFIG" mode)" == SERVER ]]; then
    DB_NAME="${DB_NAME:-$(setting "$PREVIOUS_CONFIG" database.name)}"
    DB_PORT="${DB_PORT:-$(setting "$PREVIOUS_CONFIG" server.port)}"
  fi
  DB_NAME="${DB_NAME:-$(setting "$PREVIOUS_NOTE" SMARTSTOCK_DB_NAME)}"
  DB_PORT="${DB_PORT:-$(setting "$PREVIOUS_NOTE" SMARTSTOCK_DB_PORT)}"
  DB_USER="$(clean_placeholder "$DB_USER")"
  DB_PASSWORD="$(clean_placeholder "$DB_PASSWORD")"
  DB_USER="${DB_USER:-$(profile_secret primary-db-user)}"
  DB_PASSWORD="${DB_PASSWORD:-$(profile_secret primary-db-password)}"
  DB_USER="${DB_USER:-$(setting "$PREVIOUS_NOTE" SMARTSTOCK_DB_USER)}"
  DB_PASSWORD="${DB_PASSWORD:-$(setting "$PREVIOUS_NOTE" SMARTSTOCK_DB_PASSWORD)}"
  DB_USER="$(clean_placeholder "$DB_USER")"
  DB_PASSWORD="$(clean_placeholder "$DB_PASSWORD")"
  if [[ "$PROFILE" == production ]]; then
    DB_NAME="${DB_NAME:-smartstock}"
    DB_USER="${DB_USER:-smartstock_server}"
  else
    DB_NAME="${DB_NAME:-smartstock_dev}"
    DB_USER="${DB_USER:-smartstock_dev_server}"
  fi
  DB_PORT="${DB_PORT:-5432}"
  [[ "$DB_NAME" =~ ^[A-Za-z0-9_-]+$ && "$DB_USER" =~ ^[A-Za-z0-9_-]+$ ]] || die "Invalid local database or role name."
  [[ "$DB_PORT" =~ ^[1-9][0-9]{0,4}$ && "$DB_PORT" -le 65535 ]] || die "Invalid PostgreSQL port."
  DB_PASSWORD="${DB_PASSWORD:-$(generate_password)}"
  [[ "$DB_PASSWORD" != *$'\n'* && "$DB_PASSWORD" != *$'\r'* ]] || die "The database password must fit on one line."
}

backup_existing_files() {
  mkdir -p "$PROFILE_DIR"
  chmod 700 "$PROFILE_DIR"
  if [[ -f "$CONFIG_PATH" ]]; then
    cp "$CONFIG_PATH" "${CONFIG_PATH}.bak.${BACKUP_SUFFIX}"
  fi
  if [[ -f "$CREDENTIALS_PATH" ]]; then
    cp "$CREDENTIALS_PATH" "${CREDENTIALS_PATH}.bak.${BACKUP_SUFFIX}"
  fi
}

install_homebrew_if_needed() {
  if require_command brew; then
    return
  fi
  log "Installing Homebrew"
  /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"
  if [[ -x /opt/homebrew/bin/brew ]]; then
    eval "$(/opt/homebrew/bin/brew shellenv)"
  elif [[ -x /usr/local/bin/brew ]]; then
    eval "$(/usr/local/bin/brew shellenv)"
  fi
}

install_dependencies() {
  install_homebrew_if_needed
  log "Installing Java, Maven, and PostgreSQL when missing"
  install_build_dependencies
  add_postgres_to_path
  require_command psql || brew install postgresql@18
  add_postgres_to_path
}

install_build_dependencies() {
  local jdk
  jdk="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
  if [[ ! -x "$jdk/bin/javac" ]]; then
    jdk="$(/usr/libexec/java_home -v '17+' -F 2>/dev/null || true)"
    if [[ -z "$jdk" || ! -x "$jdk/bin/javac" ]]; then
      brew install openjdk@17
      jdk="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
    fi
  fi
  export JAVA_HOME="$jdk"
  export PATH="$JAVA_HOME/bin:$PATH"
  JAVA_BIN="$JAVA_HOME/bin/java"
  require_command mvn || brew install maven
}

install_client_dependencies() {
  install_homebrew_if_needed
  log "Installing Java and Maven when missing"
  install_build_dependencies
}

postgres_formula() {
  brew services list 2>/dev/null | awk '/^postgresql(@[0-9]+)?[[:space:]]/ {print $1}' | sort -Vr | head -n 1
}

add_postgres_to_path() {
  local formula
  formula="$(postgres_formula || true)"
  if [[ -z "$formula" ]]; then
    formula="postgresql"
  fi
  if [[ -d "/opt/homebrew/opt/${formula}/bin" ]]; then
    export PATH="/opt/homebrew/opt/${formula}/bin:$PATH"
  elif [[ -d "/usr/local/opt/${formula}/bin" ]]; then
    export PATH="/usr/local/opt/${formula}/bin:$PATH"
  fi
}

start_postgres() {
  log "Starting PostgreSQL service"
  local formula
  formula="$(postgres_formula || true)"
  if [[ -z "$formula" ]]; then
    formula="postgresql"
  fi
  brew services start "$formula" || brew services restart "$formula"
  add_postgres_to_path
  psql --version
  for attempt in {1..20}; do
    if pg_isready -h 127.0.0.1 -p "$DB_PORT" -q; then return 0; fi
    sleep 1
  done
  die "PostgreSQL did not become ready on the configured local port."
}

reset_database_if_requested() {
  if [[ "$RESET_LOCAL_DB" != "yes" ]]; then
    return
  fi
  if [[ "${SMARTSTOCK_CONFIRM_RESET:-}" != "YES" ]]; then
    cat <<EOF

Refusing to reset the local database without confirmation.

This would permanently drop database '${DB_NAME}'.
To proceed, rerun with:

SMARTSTOCK_CONFIRM_RESET=YES SmartStock/installer/macos/install.command ${MODE} --reset-local-db

EOF
    exit 1
  fi

  log "Resetting local SmartStock database"
  local postgres_url="postgresql://127.0.0.1:${DB_PORT}/postgres"
  psql "$postgres_url" \
    -v ON_ERROR_STOP=1 \
    -v db_name="$DB_NAME" <<'SQL'
SELECT pg_terminate_backend(pid)
FROM pg_stat_activity
WHERE datname = :'db_name'
  AND pid <> pg_backend_pid();

SELECT format('DROP DATABASE IF EXISTS %I', :'db_name')\gexec
SQL
}

init_database() {
  log "Creating or repairing SmartStock local database and roles"
  local postgres_url="postgresql://127.0.0.1:${DB_PORT}/postgres"

  SMARTSTOCK_ROLE_PASSWORD="$DB_PASSWORD" psql -X "$postgres_url" \
    -v ON_ERROR_STOP=1 \
    -v db_name="$DB_NAME" \
    -v db_user="$DB_USER" <<'SQL'
\getenv db_password SMARTSTOCK_ROLE_PASSWORD
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'db_user', :'db_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'db_user')\gexec

SELECT format('ALTER ROLE %I WITH LOGIN PASSWORD %L', :'db_user', :'db_password')
WHERE EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'db_user')\gexec

SELECT 'CREATE ROLE service_role NOLOGIN'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'service_role')\gexec

SELECT 'CREATE ROLE authenticated NOLOGIN'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated')\gexec

SELECT 'CREATE ROLE anon NOLOGIN'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon')\gexec

SELECT format('CREATE DATABASE %I OWNER %I', :'db_name', :'db_user')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db_name')\gexec

SELECT format('GRANT ALL PRIVILEGES ON DATABASE %I TO %I', :'db_name', :'db_user')\gexec

SQL

  # The Java provisioner applies ordered migrations and stamps both fingerprints.
  printf '%s\n%s\n' "$DB_USER" "$DB_PASSWORD" | prepare_installation 127.0.0.1 "$DB_PORT" "$DB_NAME"
}

restrict_postgres_to_server() {
  log "Restricting PostgreSQL to the physical server"
  local postgres_url="postgresql://127.0.0.1:${DB_PORT}/postgres"
  local hba_file
  hba_file="$(psql -X "$postgres_url" -Atc 'show hba_file')"
  cp "$hba_file" "$hba_file.smartstock-service-only-backup-${BACKUP_SUFFIX}"
  psql -X "$postgres_url" -v ON_ERROR_STOP=1 <<'SQL'
DO $$
DECLARE role_name text;
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'smartstock_client') THEN
    ALTER ROLE smartstock_client NOLOGIN;
  END IF;
  FOR role_name IN SELECT rolname FROM pg_roles WHERE rolname LIKE 'smartstock_device_%' LOOP
    EXECUTE format('ALTER ROLE %I NOLOGIN', role_name);
  END LOOP;
END $$;
ALTER SYSTEM SET listen_addresses = 'localhost';
SQL
  perl -0pi -e "s/^([[:space:]]*host(?:ssl|nossl)?[[:space:]]+${DB_NAME}[[:space:]]+[^[:space:]]+[[:space:]]+samenet[[:space:]]+.*)$/# disabled by SmartStock HTTPS single cutover: \$1/mg" "$hba_file"
  perl -0pi -e "s/^([[:space:]]*host(?:ssl|nossl)?[[:space:]]+[^[:space:]]+[[:space:]]+smartstock_(?:client|device_)[^[:space:]]*[[:space:]]+.*)$/# disabled by SmartStock HTTPS single cutover: \$1/mg" "$hba_file"
  local formula
  formula="$(postgres_formula || true)"
  [[ -n "$formula" ]] || formula="postgresql"
  brew services restart "$formula"
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    pg_isready -h 127.0.0.1 -p "$DB_PORT" -q && break
    sleep 1
  done
  [[ "$(psql -X "$postgres_url" -Atc 'show listen_addresses')" == "localhost" ]]
}

prepare_installation() {
  "$JAVA_BIN" -cp "$APP_DIR/target/$jar_name:$APP_DIR/target/dependency/*" \
    "$APP_DIR/installer/macos/PrepareInstallation.java" "$MODE" "$PROFILE" "$1" "$2" "$3" "$SYNC_INTERVAL"
}

write_client_config() {
  log "Writing HTTPS device settings for $PROFILE"
  local lan_host="${SMARTSTOCK_LAN_SERVER_HOST:-}" lan_port="${SMARTSTOCK_LAN_API_PORT:-}"
  if [[ "$(setting "$PREVIOUS_CONFIG" mode)" == "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" ]]; then
    lan_host="${lan_host:-$(setting "$PREVIOUS_CONFIG" server.host)}"
    lan_port="${lan_port:-$(setting "$PREVIOUS_CONFIG" server.port)}"
  fi
  if [[ "$MODE" == remote-admin ]]; then
    [[ -n "$lan_host" ]] || die "Set SMARTSTOCK_LAN_SERVER_HOST to the Remote Admin gateway hostname."
    lan_port="${lan_port:-443}"
  else
    lan_host="${lan_host:-127.0.0.1}"
    if [[ -z "$lan_port" || "$lan_port" == 5432 ]]; then lan_port=8443; fi
  fi
  prepare_installation "$lan_host" "$lan_port" ""
  for key in primary-db-user primary-db-password cloud-db-user cloud-db-password; do
    security delete-generic-password -s com.smartstock.database -a "${PREFIX}$key" >/dev/null 2>&1 || true
    if [[ "$PROFILE" == development ]]; then
      security delete-generic-password -s com.smartstock.database -a "$key" >/dev/null 2>&1 || true
    fi
  done
  rm -f "$CREDENTIALS_PATH"
}

write_credentials_note() {
  log "Writing database credentials note"
  local server_host
  server_host="$(scutil --get LocalHostName 2>/dev/null || hostname -s || true)"
  if [[ -n "$server_host" && "$server_host" != *.local ]]; then
    server_host="${server_host}.local"
  fi
  if [[ -z "$server_host" ]]; then
    server_host="<SERVER-HOSTNAME-OR-IP>"
  fi
  cat > "$CREDENTIALS_PATH" <<EOF
# SmartStock local database credentials
# Keep this file private. It is used by the installer if you rerun setup.

SMARTSTOCK_DB_NAME='${DB_NAME}'
SMARTSTOCK_DB_PORT='${DB_PORT}'

# The dedicated server password is stored in macOS Keychain, not in this file.
SMARTSTOCK_DB_USER='${DB_USER}'
SMARTSTOCK_SERVER_JDBC_URL='jdbc:postgresql://127.0.0.1:${DB_PORT}/${DB_NAME}'

# Registers use the pinned SmartStock HTTPS service and receive no database credentials.
SMARTSTOCK_LAN_API_URL='https://${server_host}:8443'
EOF
  chmod 600 "$CREDENTIALS_PATH"
}

build_app() {
  log "Running LAN cutover/security checks and building SmartStock"
  cd "$APP_DIR"
  "${APP_DIR}/tools/lan-api-cutover-check.sh"
  "${APP_DIR}/tools/security-check.sh"
  (
    unset SMARTSTOCK_ENVIRONMENT
    test_home="$(mktemp -d "${TMPDIR:-/tmp}/smartstock-install-tests.XXXXXX")"
    trap 'rm -rf "$test_home"' EXIT
    mvn -q "-DargLine=-Duser.home=\"$test_home\"" clean package
  )
  local jars=("$APP_DIR"/target/inventory-management-*.jar)
  [[ "${#jars[@]}" == 1 && -f "${jars[0]}" ]] || die "Expected one built SmartStock JAR."
  jar_name="$(basename "${jars[0]}")"
}

write_launchers() {
  log "Writing launchers"
  mkdir -p "${APP_DIR}/target"
  local jar_path="$APP_DIR/target/$jar_name"
  if [[ "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" == "SERVER" ]]; then
    cat > "${APP_DIR}/target/run-smartstock-server.command" <<EOF
#!/usr/bin/env bash
cd "${APP_DIR}"
exec "${JAVA_BIN}" -jar "target/${jar_name}" --server
EOF
    chmod +x "${APP_DIR}/target/run-smartstock-server.command"
  else
    rm -f "${APP_DIR}/target/run-smartstock-server.command"
  fi

  local device_flag=--client
  [[ "$MODE" != remote-admin ]] || device_flag=--remote-admin
  cat > "${APP_DIR}/target/run-smartstock-client.command" <<EOF
#!/usr/bin/env bash
cd "${APP_DIR}"
exec "${JAVA_BIN}" -jar "target/${jar_name}" ${device_flag}
EOF
  chmod +x "${APP_DIR}/target/run-smartstock-client.command"

  if [[ "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" != "SERVER" ]]; then
    return
  fi

  local service_dir="${HOME}/.smartstock/sync-service"
  local service_app_dir="${service_dir}/app"
  mkdir -p "${service_app_dir}/dependency"
  rm -f "${service_app_dir}"/inventory-management-*.jar
  cp "$jar_path" "${service_app_dir}/"
  if [[ -d "${APP_DIR}/target/dependency" ]]; then
    rm -rf "${service_app_dir}/dependency"
    cp -R "${APP_DIR}/target/dependency" "${service_app_dir}/dependency"
  fi
  cat > "${service_dir}/run-smartstock-sync-service.command" <<EOF
#!/usr/bin/env bash
cd "${service_app_dir}"
exec "${JAVA_BIN}" "-Duser.home=${HOME}" -Djava.awt.headless=true -Dapple.awt.UIElement=true -jar "${jar_name}" --sync-service
EOF
  chmod +x "${service_dir}/run-smartstock-sync-service.command"
}

install_sync_launch_agent() {
  if [[ "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" != "SERVER" ]]; then
    return
  fi
  log "Installing SmartStock Server Service (LAN API and background sync)"
  mkdir -p "${HOME}/Library/LaunchAgents" "${HOME}/.smartstock"
  local plist="${HOME}/Library/LaunchAgents/com.smartstock.sync.plist"
  cat > "$plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>com.smartstock.sync</string>
  <key>ProgramArguments</key>
  <array>
    <string>${HOME}/.smartstock/sync-service/run-smartstock-sync-service.command</string>
  </array>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>StandardOutPath</key>
  <string>${HOME}/.smartstock/sync-service.log</string>
  <key>StandardErrorPath</key>
  <string>${HOME}/.smartstock/sync-service.err.log</string>
  <key>WorkingDirectory</key>
  <string>${HOME}/.smartstock/sync-service/app</string>
</dict>
</plist>
EOF
  launchctl bootout "gui/$(id -u)" "$plist" >/dev/null 2>&1 || true
  launchctl bootstrap "gui/$(id -u)" "$plist"
  launchctl kickstart -k "gui/$(id -u)/com.smartstock.sync"
}

install_backup_launch_agent() {
  if [[ "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" != "SERVER" ]]; then
    return
  fi
  log "Installing encrypted SmartStock database backups"
  local backup_dir="${PROFILE_DIR}/backups"
  local backup_script="${HOME}/.smartstock/run-smartstock-backup.command"
  local plist="${HOME}/Library/LaunchAgents/com.smartstock.backup.plist"
  mkdir -p "$backup_dir" "${HOME}/Library/LaunchAgents"
  chmod 700 "$backup_dir"
  if ! security find-generic-password -w -s com.smartstock.database -a backup-encryption-key >/dev/null 2>&1; then
    security add-generic-password -U -s com.smartstock.database -a backup-encryption-key -w "$(generate_password)$(generate_password)" >/dev/null
  fi
  cat > "$backup_script" <<EOF
#!/usr/bin/env bash
set -euo pipefail
export PATH="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:\$PATH"
BACKUP_DIR="${backup_dir}"
mkdir -p "\$BACKUP_DIR"
chmod 700 "\$BACKUP_DIR"
DB_USER="\$(security find-generic-password -w -s com.smartstock.database -a "${PREFIX}primary-db-user")"
DB_PASSWORD="\$(security find-generic-password -w -s com.smartstock.database -a "${PREFIX}primary-db-password")"
STAMP="\$(date +%Y%m%d-%H%M%S)-\$\$"
TARGET="\$BACKUP_DIR/smartstock-\$STAMP.dump.enc"
PARTIAL="\$TARGET.partial"
trap 'rm -f "\$PARTIAL"' EXIT
PGPASSWORD="\$DB_PASSWORD" "$(command -v pg_dump)" -h 127.0.0.1 -p ${DB_PORT} -U "\$DB_USER" -d "${DB_NAME}" -Fc |
  openssl enc -aes-256-cbc -salt -pbkdf2 -iter 200000 \
    -pass file:<(security find-generic-password -w -s com.smartstock.database -a backup-encryption-key) \
    -out "\$PARTIAL"
mv "\$PARTIAL" "\$TARGET"
trap - EXIT
chmod 600 "\$TARGET"
find "\$BACKUP_DIR" -type f -name 'smartstock-*.dump.enc' -mtime +30 -delete
EOF
  chmod 700 "$backup_script"
  cat > "$plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>com.smartstock.backup</string>
  <key>ProgramArguments</key><array><string>${backup_script}</string></array>
  <key>RunAtLoad</key><true/>
  <key>StartInterval</key><integer>21600</integer>
  <key>StandardOutPath</key><string>${HOME}/.smartstock/backup.log</string>
  <key>StandardErrorPath</key><string>${HOME}/.smartstock/backup.err.log</string>
</dict>
</plist>
EOF
  launchctl bootout "gui/$(id -u)" "$plist" >/dev/null 2>&1 || true
  launchctl bootstrap "gui/$(id -u)" "$plist"
  launchctl kickstart -k "gui/$(id -u)/com.smartstock.backup" || true
}

backup_existing_files
if [[ "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" == "SERVER" ]]; then
  load_or_create_credentials
  install_dependencies
  build_app
  start_postgres
  reset_database_if_requested
  init_database
  restrict_postgres_to_server
  write_credentials_note
else
  install_client_dependencies
  build_app
  write_client_config
fi
write_launchers
install_sync_launch_agent
install_backup_launch_agent

log "SmartStock installation complete"
printf 'Install mode: %s\n' "$MODE"
printf 'Existing config/credential backups use suffix: %s\n' "$BACKUP_SUFFIX"
printf 'Config saved to: %s\n' "$CONFIG_PATH"
printf 'Client launcher: %s\n' "${APP_DIR}/target/run-smartstock-client.command"
if [[ "$(printf '%s' "$MODE" | tr '[:lower:]-' '[:upper:]_')" == "SERVER" ]]; then
  printf 'Credentials saved to: %s\n' "$CREDENTIALS_PATH"
  printf 'Server DB user: %s\n' "$DB_USER"
  printf 'Server launcher: %s\n' "${APP_DIR}/target/run-smartstock-server.command"
  printf 'Sync service launcher: %s\n' "${HOME}/.smartstock/sync-service/run-smartstock-sync-service.command"
  printf 'Encrypted backups: %s\n' "${PROFILE_DIR}/backups"
fi
