# User and study configuration

JATOS stores explicit overrides as JSON text in `User.configuration` and
`Study.configuration`. The supported overrides are Git credentials, plus study-only anonymous access.
Git timeout and commit identity are configurable only globally. The existing global keys in
`jatos.conf` remain unchanged.

## Inheritance

Anonymous access is study-only and defaults to false. Checking it skips all
credentials; leaving it unchecked uses the normal credential fallback. Users cannot
configure anonymous access. Stored configuration rejects null, unknown keys and invalid types;
the partial-update APIs accept null for the removal operations described below.
Timeout and identity overrides are rejected by both user and study schemas,
including API requests and archive imports. Study-only `connections` contains
`gitUrl`, `gitRef` and `localFolderPath`. These locations do not inherit from users
or global configuration. Folder paths are checked against the allowed roots.

The user layer always means the study owner, including operations initiated by
another member. Transferring ownership changes inherited settings. Git operations
capture their effective settings at the start; changes affect subsequent operations.
When global `jatos.studyConnections.git.identity.useUserDetails` is true, the acting user's nonblank profile name
and email replace the global identity values for that commit. Missing profile
fields use the global values.

My settings provides user credentials. Study Connections provides repository settings,
credentials and the anonymous-access checkbox. Only the owner or an enabled superuser
may change study configuration. Users may change only their own config.

## API

PATCH `/jatos/api/v1/users/:id` accepts profile fields and a `git` object:

```json
{
  "name": "Jane Researcher",
  "git": {
    "credentials": {"origin": "https://github.com", "username": "jane", "secret": "new-token"}
  }
}
```

PATCH `/jatos/api/v1/studies/:id/connections` accepts grouped connection settings:

```json
{
  "git": {
    "url": "https://github.com/jane/my-study.git",
    "ref": "main",
    "anonymous": false,
    "credentials": {"username": "jane", "secret": "new-token"}
  },
  "localFolder": {"path": "/srv/studies/my-study"}
}
```

These are partial updates, including within nested objects. Omitted fields remain
unchanged; `{}` makes no changes. Set `git.credentials` to null to remove credentials,
`git.ref` to null to use the default branch, or a study's `git` / `localFolder` to null
to disconnect that connection. A user's `git: null` clears their Git settings.
The old connection PUT format and user `config` wrapper are not supported.

Study credential origins are derived from the repository URL and must not be supplied
in connection patches. Users specify the origin because they have no repository URL.
An omitted or empty secret retains the stored secret only for an unchanged username
and origin. New credentials or changes to either require a new nonempty secret.
Changing a study URL to another origin therefore requires replacing or removing its
credentials in the same request. Never submit encrypted values.

Both connection groups can be updated in one request. Validation and saving are atomic:
an invalid folder or Git setting leaves all settings unchanged. Saving does not fetch,
import, or export study content. A Git change preserves the local folder and vice versa.

Own-user responses contain redacted `git`; connection responses contain redacted `git`
and `localFolder`. Both include `effectiveConfig`, which reports ordinary values and
sources; `global` includes application defaults. Neither plaintext nor ciphertext secrets
are returned. User Git settings are only readable/writable by that user. Study connection
settings require the owner or an enabled superuser.

Credentials resolve as a whole: study credentials, matching owner credentials,
matching global credentials, then anonymous access. A failed authentication or decryption
never falls back. Study `git.anonymous: true` bypasses all credentials. Removing credentials
restores fallback; it does not force anonymous access.

The study-properties endpoint accepts ordinary study properties only. It neither
accepts nor returns configuration. Use the connection GET/PATCH endpoints for settings.

Study creation uses the same grouped settings under `connection`, selecting exactly one
source. Git creation requires `url`; folder creation requires `path`. Neither connection
may be null during creation. For example, POST `/jatos/api/v1/studies`:

```json
{"connection":{"git":{"url":"https://github.com/jane/my-study.git","ref":"main"}}}
```

```json
{"connection":{"localFolder":{"path":"/srv/studies/my-study"}}}
```

Optional Git credentials use `credentials: {"username": "jane", "secret": "new-token"}`;
the origin is derived from the URL. No `config`, `type`, or `disconnect` wrapper is needed.
Study API groups map into `configuration.connections.git` and
`configuration.connections.localFolder`. Git URL, ref, anonymous access, and credentials
are stored together in the Git connection. User credentials remain at
`configuration.git.credentials` as reusable defaults. Both scopes reference the shared
`git-credentials.schema.yaml` for credential validation.

The Study Connections modal shows the saved connection's credential source below
Anonymous access. The connection response includes `credentialSource`; the message
is loaded when opening the modal and does not change while editing. No stored
secrets are decrypted and authentication is not tested.

## Storage and archives

Configuration uses a text column on H2, MariaDB and MySQL. Application validation
uses separate bundled user/study schemas written in YAML; only the study schema allows anonymous access.
These retain JSON Schema semantics; database storage and API payloads remain JSON.
`configuration.common.ConfigurationService` evaluates the limited schema vocabulary used by these files;
it is not a general JSON Schema engine. Adding a setting requires schema changes
and explicit application support for resolution and use.

Encrypted credentials are embedded in the configuration JSON; there is no separate
credential or connection table. A stored study configuration has this structure:

```json
{
  "connections": {
    "git": {
      "url": "https://github.com/jane/my-study.git",
      "ref": "main",
      "anonymous": false,
      "credentials": {
        "origin": "https://github.com",
        "username": "jane",
        "encryptedSecret": "<encrypted payload>"
      }
    },
    "localFolder": {"path": "/srv/studies/my-study"}
  }
}
```

Disconnecting Git removes its whole object, including credentials and anonymous access,
while preserving the local-folder connection. User credentials remain at `git.credentials`.

`StudyConnectionsAccessor` wraps configuration JSON, not a Study. Its setters change only
the supplied document; services explicitly write validated changes back to the entity.
Creation and updates persist grouped settings through the same connection service.
`StudyConnectionsProperties` defines typed Git, credential, and local-folder update fields
and their field validation. Creation requirements and validation of merged connection
settings belong to `StudyConnectionsService`. `StrictJson` binds the DTO using its strict mapper; the connection service explicitly validates the DTO afterward. string fields use `StrictStringDeserializer`. Jackson setters track supplied fields to preserve partial-update semantics, including
explicit nulls. Separate response DTOs expose credential metadata without secrets;
resolved configuration and installation policy are computed when building the response.
`UserGitCredentialsAccessor` likewise wraps a configuration document. `GitCredentials`
contains only username, origin, and encrypted secret; the services supply the user or
study encryption context explicitly when encrypting and decrypting.
`GitCredentials` is an immutable record; credential changes create a replacement
record and write it back to the owning user or study. AES-GCM binds each secret to its user or study, HTTPS origin and
username. The existing application secret must remain stable. See
[Git credential encryption](git-credentials.md).

Archive filtering and validation live in `ConfigurationService`. Thin Jackson adapters
on `Study` map the `config` property; the import setter delegates validation to
`ConfigurationService` before storing the value.

All currently supported overrides are installation-local, so exports and clones
exclude Git configuration and connection locations. Imports reject credential/access-mode
and connection fields, preserve existing local credentials/access mode and locations, and replace portable
overrides when the archive contains `config`. Older archives without `config`
leave existing overrides unchanged. Participant initialization receives none of
this configuration.

The development-only evolution 27 defines the new storage directly. There is no
migration of data from the earlier credential-table prototype; use a fresh
development database when switching to this schema.
