# Git credentials

Git credentials are part of the user and study configuration JSON. See
[User and study configuration](configuration.md) for forms, API payloads,
inheritance, permissions and archive behavior.

## Encryption

`GitCredentialsEncryption` uses Java's built-in cryptographic APIs, without a
new dependency. It derives a 256-bit AES key once per instance from
`play.http.secret.key`, using PBKDF2-HMAC-SHA256 with 210,000 iterations and
the fixed purpose-specific salt `jatos-git-credentials-v1`. The salt separates
this encryption key from other uses of the application secret. It is not a
per-user password salt: the input is the existing random application secret.

AES-GCM uses a fresh random 12-byte nonce and a 128-bit authentication tag for
each encryption. The stored field has this format:

```text
v1:<Base64 nonce>:<Base64 ciphertext followed by authentication tag>
```

The format version, owner identity, normalized origin, and Git username are
authenticated as additional data. Copying an encrypted value to another owner
or changing its destination or username causes decryption to fail. The service
encrypts the newly supplied secret when changing these fields.

Keep the JATOS secret stable, random, and backed up separately from the database.
The implementation requires at least 32 UTF-8 bytes and rejects the default
`changeme` value. Length alone does not establish randomness. Changing or losing
the secret makes existing Git credentials unreadable; users must enter them
again. Unknown versions, malformed values, and failed authentication produce a
generic re-entry error without including the stored value or cryptographic
provider details.

Stored configuration and encrypted secrets remain excluded from normal entity
serialization. APIs explicitly return redacted configuration, and archives include
only portable nonsecret settings.


## Generated deployment secret

The Linux/macOS and Windows loaders save their generated fallback secret in
`conf/generated-secret` and reuse it on subsequent starts. Both generate 64
ASCII characters. Explicit `JATOS_SECRET`, `jatos.secret`, or
`play.http.secret.key` settings retain their existing precedence over this
fallback. Both loaders always prepare the fallback file. Explicit configuration
still overrides its value, but an invalid or inaccessible fallback file prevents
startup even when an explicit secret is configured.

The Unix loader restricts the file to mode 600; the Windows loader restricts
access to the current Windows account. These restrictions are reapplied when
loading an existing fallback file. Concurrent creation
does not overwrite an already published secret. Invalid or unreadable saved
files cause startup to fail instead of generating a replacement.

Keep this file when moving or backing up an installation, and persist it on a
volume when running in a container. The Unix updater leaves it in place and
rejects update packages containing `conf/generated-secret`. Release packages
must never contain an installation's generated secret.

An installation previously relying on a new fallback at each startup receives
a new persistent secret on its first start with these loaders. This cannot
recover credentials encrypted under an earlier, unsaved secret.

User settings validation failures return HTTP 400 with `error.code` set to
`VALIDATION_ERROR` and an `error.fields` object mapping field names to arrays of
messages, e.g. `name` or `config.git.credentials.secret`. My settings displays these
messages below the corresponding inputs. General errors retain `error.message`.
