# HTTPS

Point the A record for your domain to the server's public IPv4 address. Only publish AAAA if IPv6 also reaches this
server. Allow inbound TCP 443 through the firewall and any NAT. TLS must reach Nginx directly. There is no HTTP
redirect.

Nginx obtains and renews certificates using TLS-ALPN-01. Starting this stack accepts
the [Let's Encrypt subscriber agreement](https://letsencrypt.org/repository/). No DNS API token or Certbot container is
needed.

## First start

Copy this directory to the server and run these commands inside it. The published jatos/jatos:3.11.3 image requires no
local build. Use a fresh database or a compatible backup. Do not downgrade a newer database.

```sh
sh init-env.sh
```

Set SETUP_ALLOW in .env to the public IP of the computer you will use for setup, as seen by Nginx. The initial loopback
value blocks remote access. Keep the restriction until you have changed the default password. If you already generated
.env with an earlier version of this example, preserve the secrets, add SETUP_ALLOW and remove the unused
JATOS_ADMIN_PASSWORD.

```sh
docker compose config --quiet
docker compose up -d
docker compose ps
docker compose logs --tail=80 nginx jatos
```

Allow time for certificate issuance and application startup. From the allowed IP,
open https://your-domain/ and sign in with admin / admin on a fresh installation. Change the password
immediately and verify the new login. JATOS 3.11.3 does not read JATOS_ADMIN_PASSWORD.

For public study access, set SETUP_ALLOW=all in .env and run
`docker compose up -d nginx`. This restriction applies to all routes, including participant links. TLS-ALPN certificate
validation is unaffected.

## Operation

Keep .env private and back it up securely. Preserve JATOS_SECRET across upgrades. MariaDB initializes passwords only on
an empty data volume. Editing .env alone does not rotate existing database credentials. Back up the database and JATOS
data together with study writes paused. Preserve the certificates volume too. Use docker compose down without -v to
retain data.

The 3584 MiB JATOS and 3 GiB MariaDB limits leave 1.5 GiB on an 8 GiB host. Reserve host memory for Nginx, Docker and
Ubuntu. Monitor docker stats under realistic study loads. Keep JVM heap and InnoDB buffer pool below their container
limits. Nginx allows requests up to 1 GiB. JATOS has its own upload limits.

MariaDB allows 200 connections, while JATOS uses a pool of 25. Binary logging is disabled, so backups cannot use binlog
replay for point-in-time recovery.
