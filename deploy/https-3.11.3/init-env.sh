  #!/bin/sh
  set -euC
  umask 077
  cd "$(dirname "$0")"
  secret=$(openssl rand -hex 48)
  db=$(openssl rand -hex 32)
  root=$(openssl rand -hex 32)
  cat > .env <<VARS
  JATOS_SECRET=$secret
  SETUP_ALLOW=127.0.0.1
  DB_PASSWORD=$db
  DB_ROOT_PASSWORD=$root
  VARS
