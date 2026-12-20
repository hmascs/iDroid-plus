# In-app log MCP

Version 1302 and later starts a read-only MCP server from `MainActivity`
on `127.0.0.1:8765/mcp`.  The server lives inside the APK and reads the
current guest logs directly; it does not require a log ZIP export.

## Tools

- `list_logs` — list the allowlisted logs, size, mtime and path.
- `read_log(entry, grep?, tail_lines?, max_chars?)` — read one log, with
  optional Java-regex filtering and a line/character bound.

The entry list follows `LogShare.GUEST_LOGS`.  ADI, APNs, accounts,
signature requests, credentials, and the GSA body are not exposed.
The server never writes files, runs commands, controls the screen, or
injects text.

The listener is loopback-only.  It shuts down when the iDroid activity is
destroyed; if the Android process is killed, reopen iDroid.

## DSH client

The DSH profile bundle `@local/idroid-log-mcp` uses the Streamable HTTP
transport at `http://127.0.0.1:8765/mcp`.  It is a client only; the MCP
server is in this APK.
